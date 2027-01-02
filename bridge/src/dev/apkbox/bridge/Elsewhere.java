package dev.apkbox.bridge;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.IInterface;
import android.os.RemoteException;
import android.util.Log;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * On CapDroid's own engine, a service whose android:process is not this process runs in a process of its own.
 * The phone starts that process (sides.py) when the app connects, and the two talk through the bus.
 * Isolated services stay in Side. If no companion can be started, the service runs in this process, as Side does.
 *
 * microG's Google sign-in needs the split: LoginActivity waits for DroidGuard, and DroidGuard waits for a Volley reply
 * delivered on the main thread. In one process that reply never arrives, because the main thread is the one waiting.
 * apksim keeps other named processes in the app, so this routing stays off there.
 */
final class Elsewhere {
    /** The process name if this is such a process, else null. */
    static final String NAME = System.getenv("CAPDROID_PROCESS");
    private static final ExecutorService work = Executors.newCachedThreadPool(run -> {
        Thread thread = new Thread(run, "apkbox-process");
        thread.setDaemon(true);
        return thread;
    });

    private static final class Process {
        final String name;
        final Map<IBinder, Client> clients = new IdentityHashMap<>();
        Link link;
        Process(String name) { this.name = name; }
    }

    private static final class Client {
        final IBinder token = new android.os.Binder();
        final Method method;
        final Object real;
        final Object[] args;
        boolean inside;
        Client(Method method, Object real, Object[] args) { this.method = method; this.real = real; this.args = args; }
        Object connection() { return args[4]; }
        Intent intent() { return (Intent) args[2]; }
    }

    private static final Map<String, Process> processes = new HashMap<>();

    /** Own engine only. apksim has no companion processes for a named android:process. */
    private static boolean own() {
        try {
            Object manager = Hidden.call(Hidden.type("android.os.ServiceManager"), "getService", null, new Class<?>[] {String.class}, "activity");
            return manager != null && manager.getClass().getName().startsWith("capdroid.engine.");
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Takes the call if the intent means a service of this app that belongs in another process. */
    static boolean bind(Method method, Object real, Object[] args) {
        if (!own() || Bridge.bus == null || Hidden.app() == null) return false;
        if ((((Long) args[5]).intValue() & android.content.Context.BIND_AUTO_CREATE) == 0) return false;
        Intent intent = (Intent) args[2];
        String target = intent.getComponent() != null ? intent.getComponent().getPackageName() : intent.getPackage();
        if (target != null && !target.equals(Hidden.self())) return false;
        ResolveInfo found = Hidden.app().getPackageManager().resolveService(intent, 0);
        ServiceInfo info = found == null ? null : found.serviceInfo;
        if (info == null || !info.packageName.equals(Hidden.self()) || (info.flags & ServiceInfo.FLAG_ISOLATED_PROCESS) != 0) return false;
        String here = NAME != null ? NAME : Hidden.app().getApplicationInfo().processName;
        if (info.processName == null || info.processName.equals(here)) return false;
        Object[] own = args.clone();
        own[2] = new Intent(intent).setComponent(new ComponentName(info.packageName, info.name));
        Client client = new Client(method, real, own);
        synchronized (processes) {
            Process it = processes.computeIfAbsent(info.processName, Process::new);
            it.clients.put(((IInterface) args[4]).asBinder(), client);
            work.execute(() -> connect(it, client));
        }
        return true;
    }

    private static void connect(Process it, Client client) {
        Link link = reach(it);
        if (link == null) {
            Bridge.log("no process for " + it.name + ", so it runs in this process", null);
            synchronized (processes) {
                if (!it.clients.containsValue(client)) return;
                client.inside = true;
            }
            Hidden.invoke(client.method, client.real, client.args);
            return;
        }
        try {
            Hooks.ask(link, Desk.BIND, data -> {
                data.writeStrongBinder(client.token);
                data.writeInt(((Long) client.args[5]).intValue());
                client.intent().writeToParcel(data, 0);
            }, reply -> {
                ComponentName name = reply.readTypedObject(ComponentName.CREATOR);
                IBinder binder = reply.readStrongBinder();
                boolean wanted;
                synchronized (processes) { wanted = it.clients.containsValue(client); }
                if (wanted) Hooks.connected(client.connection(), name, binder);
                else Hooks.tell(link, Desk.UNBIND, client.token);
                return null;
            });
        } catch (RemoteException | RuntimeException e) {
            Bridge.log("could not connect to " + it.name, e);
        }
    }

    private static Link reach(Process it) {
        synchronized (it) {
            if (it.link != null && it.link.alive()) return it.link;
            Link link;
            String app = Hidden.self();
            String here = Hidden.app() == null ? null : Hidden.app().getApplicationInfo().processName;
            if (it.name.equals(app) || it.name.equals(here)) {
                // The default process is the app itself, already on the bus under the package name.
                link = Bridge.bus.to(app);
            } else {
                JSONObject answer;
                try {
                    answer = Phone.ask(new JSONObject().put("process", it.name));
                } catch (JSONException e) {
                    throw new AssertionError(e);
                }
                if (answer == null) return null;
                link = Bridge.bus.side(answer.optInt("number"), it.name);
            }
            if (link == null) return null;
            synchronized (processes) { it.link = link; }
            return link;
        }
    }

    static boolean unbind(Method method, Object real, Object[] args) {
        IBinder key = ((IInterface) args[0]).asBinder();
        Client client = null;
        Link link = null;
        synchronized (processes) {
            for (Process it : processes.values()) {
                client = it.clients.remove(key);
                if (client == null) continue;
                link = it.link;
                if (it.clients.isEmpty()) processes.remove(it.name);
                break;
            }
        }
        if (client == null) return false;
        if (client.inside) Hidden.invoke(method, real, args);
        else if (link != null) {
            Link to = link;
            IBinder token = client.token;
            work.execute(() -> Hooks.tell(to, Desk.UNBIND, token));
        }
        return true;
    }

    static void ended(Link link) {
        synchronized (processes) {
            for (Process it : processes.values()) {
                if (it.link != link) continue;
                it.link = null;
                for (Client each : it.clients.values()) Hooks.connected(each.connection(), each.intent().getComponent(), null, true);
                return;
            }
        }
    }

    /** The other process: its own name, the app's data, and the desk that binds its services. */
    static void start(String folder) throws Exception {
        Bridge.bus = new Bus(folder);
        Bridge.instance = System.getenv("APKBOX_PROCESS_INSTANCE");
        android.os.Handler main = (android.os.Handler) Hidden.get(Hidden.thread, "mH", Hidden.process());
        Hidden.set(android.os.Handler.class, "mCallback", main, (android.os.Handler.Callback) message -> {
            if (message.obj != null && message.obj.getClass().getSimpleName().equals("AppBindData")) {
                Hidden.set(message.obj.getClass(), "processName", message.obj, NAME);
                ready = true;
            }
            return false;
        });
        Hidden.run(Hidden.type("android.os.SystemProperties"), "set", "capdroid.hold", "");
        for (int i = 0; i < 2000 && !ready; i++) Thread.sleep(1);
        if (!ready) {
            Log.e("apkbox-bridge", "too late to set up " + NAME);
            Runtime.getRuntime().halt(75);
        }
        while (Hidden.self() == null) Thread.sleep(1);
        Hooks.install();
        Sockets.ready();
        Desk.app();
        Bridge.bus.join(Integer.parseInt(System.getenv("APKBOX_PROCESS_NUMBER")));
        Log.i("apkbox-bridge", NAME + " is on the bus as uid " + Bridge.bus.uid());
    }

    private static volatile boolean ready;
}
