package dev.apkbox.bridge;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.RemoteException;
import android.util.Log;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Services with android:isolatedProcess run in a process of their own, which capdroid starts (sides.py) when the app
 * connects to one, and which ends when nobody is connected. It is a second apksim with the same code and no data of the
 * app's. What it may ask Android is next to nothing, so it matters little that apksim's system services are separate in
 * every process. That is also why only these services are apart: any other process of an app shares its notifications,
 * alarms, receivers and pending intents with the app, and apksim has no way to do that. Those stay in the app's process.
 */
final class Side {
    private static final int RETRIES = 4;
    /** The process's name if this is a side process, else null. */
    static final String NAME = System.getenv("APKBOX_SIDE");
    private static final ExecutorService work = Executors.newCachedThreadPool(run -> {
        Thread thread = new Thread(run, "apkbox-side");
        thread.setDaemon(true);
        return thread;
    });

    // The app

    /** A process with one isolated service. The app may be connected to it more than once. */
    private static final class Process {
        final String name;
        final Map<IBinder, Client> clients = new IdentityHashMap<>();
        Link link;
        int crashes;
        Process(String name) { this.name = name; }
    }

    private static final class Client {
        final IBinder token = new Binder();
        final Method method;    // the call as the app made it
        final Object real;
        final Object[] args;
        boolean inside;         // no process could be started, so the service is in the app's
        Client(Method method, Object real, Object[] args) { this.method = method; this.real = real; this.args = args; }
        Object connection() { return args[4]; }
        Intent intent() { return (Intent) args[2]; }
    }

    private static final Map<String, Process> processes = new HashMap<>();

    /** Takes the call if the intent means an isolated service of this app. The connection hears about it later, as on Android. */
    static boolean bind(Method method, Object real, Object[] args) {
        Intent intent = (Intent) args[2];
        if (NAME != null || Bridge.bus == null || (((Long) args[5]).intValue() & android.content.Context.BIND_AUTO_CREATE) == 0) return false;
        String target = intent.getComponent() != null ? intent.getComponent().getPackageName() : intent.getPackage();
        if (target != null && !target.equals(Hidden.self())) return false;
        ResolveInfo found = Hidden.app() == null ? null : Hidden.app().getPackageManager().resolveService(intent, 0);
        ServiceInfo info = found == null ? null : found.serviceInfo;
        if (info == null || !info.packageName.equals(Hidden.self()) || (info.flags & ServiceInfo.FLAG_ISOLATED_PROCESS) == 0) return false;
        String name = info.processName + ":" + info.name + (method.getName().equals("bindServiceInstance") && args[6] != null ? ":" + args[6] : "");
        Object[] own = args.clone();
        own[2] = new Intent(intent).setComponent(new ComponentName(info.packageName, info.name));
        Client client = new Client(method, real, own);
        synchronized (processes) {
            Process it = processes.computeIfAbsent(name, Process::new);
            it.clients.put(((IInterface) args[4]).asBinder(), client);
            work.execute(() -> connect(it, client));
        }
        return true;
    }

    private static void connect(Process it, Client client) {
        Link link = reach(it);
        if (link == null) {
            Bridge.log("no process for " + it.name + ", so it runs in the app's", null);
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
                else Hooks.tell(link, Desk.UNBIND, client.token); // the app disconnected while this was on its way
                return null;
            });
        } catch (RemoteException | RuntimeException e) {
            Bridge.log("could not connect to " + it.name, e); // if the process ended, ended() tries again
        }
    }

    /** The link to the process, which is started if need be. */
    private static Link reach(Process it) {
        synchronized (it) { // one start for all that wait
            if (it.link != null && it.link.alive()) return it.link;
            JSONObject answer;
            try {
                answer = Phone.ask(new JSONObject().put("side", it.name));
            } catch (JSONException e) {
                throw new AssertionError(e);
            }
            if (answer == null) return null;
            Link link = Bridge.bus.side(answer.optInt("number"), it.name);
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
        Link to = link;
        IBinder token = client.token;
        if (client.inside) Hidden.invoke(method, real, args);
        else if (to != null) work.execute(() -> Hooks.tell(to, Desk.UNBIND, token));
        return true;
    }

    /** A process ended. The app's connections have heard so; Android then starts the service again, later each time. */
    static void ended(Link link) {
        synchronized (processes) {
            for (Process it : processes.values()) {
                if (it.link != link) continue;
                it.link = null;
                int wait = 1000 << 2 * it.crashes++;
                Client[] clients = it.clients.values().toArray(new Client[0]);
                Log.w("apkbox-bridge", it.name + " ended" + (it.crashes > RETRIES ? "" : ", again in " + wait + " ms"));
                work.execute(() -> {
                    if (it.crashes > RETRIES) {
                        for (Client each : clients) Hooks.connected(each.connection(), each.intent().getComponent(), null, true);
                        return;
                    }
                    android.os.SystemClock.sleep(wait);
                    for (Client each : clients) {
                        synchronized (processes) { if (!it.clients.containsValue(each)) continue; }
                        connect(it, each);
                    }
                });
                return;
            }
        }
    }

    // The side process

    static void start(String folder) throws Exception {
        Bridge.bus = new Bus(folder);
        Bridge.instance = System.getenv("APKBOX_SIDE_INSTANCE");
        manager("android.app.ActivityManager", "IActivityManagerSingleton", "android.app.IActivityManager");
        manager("android.app.ActivityTaskManager", "IActivityTaskManagerSingleton", "android.app.IActivityTaskManager");
        android.os.Handler main = (android.os.Handler) Hidden.get(Hidden.thread, "mH", Hidden.process());
        Hidden.set(android.os.Handler.class, "mCallback", main, (android.os.Handler.Callback) message -> {
            if (message.obj != null && message.obj.getClass().getSimpleName().equals("AppBindData")) become(message.obj);
            return false;
        });
        Hidden.run(Hidden.type("android.os.SystemProperties"), "set", "capdroid.hold", "");
        for (int i = 0; i < 2000 && !ready; i++) Thread.sleep(1);
        if (!ready) { // sides.py tries again
            Log.e("apkbox-bridge", "too late to set up " + NAME);
            Runtime.getRuntime().halt(75);
        }
        while (Hidden.self() == null) Thread.sleep(1);
        Desk.app();
        Bridge.bus.join(Integer.parseInt(System.getenv("APKBOX_SIDE_NUMBER")));
        Log.i("apkbox-bridge", NAME + " is on the bus as uid " + Bridge.bus.uid());
        Rest.watch();
    }

    private static void manager(String owner, String field, String type) {
        Class<?> singleton = Hidden.type("android.util.Singleton");
        Object holder = Hidden.get(Hidden.type(owner), field, null), real = Hidden.run(holder, "get");
        Hidden.set(singleton, "mInstance", holder, Hooks.front(type, (method, args) -> {
            String what = method.getName();
            if (forbidden(what, args)) throw new SecurityException("Isolated process not allowed to call " + what);
            return Hidden.invoke(method, real, args);
        }));
    }

    /** What Android refuses such a process (enforceNotIsolatedCaller). The desk still connects to the service itself. */
    private static boolean forbidden(String what, Object[] args) {
        if (what.startsWith("bindService")) return !NAME.contains(":" + (((Intent) args[2]).getComponent() == null ? "?" : ((Intent) args[2]).getComponent().getClassName()));
        if (what.equals("getContentProvider")) return !"settings".equals(args[2]);
        return what.startsWith("startActivit") || what.startsWith("startService") || what.startsWith("stopService") || what.startsWith("broadcastIntent");
    }

    private static volatile boolean ready;

    /** Just before the app's code: the process gets its own name and uid, for which Process.isIsolated() is true, and no content providers. */
    private static void become(Object bound) {
        int uid = Integer.parseInt(System.getenv("APKBOX_SIDE_NUMBER"));
        Hidden.run(Hidden.type("com.droidsim.ProcessIdentity"), "set", uid, uid);
        Hidden.set(bound.getClass(), "processName", bound, NAME);
        Hidden.set(bound.getClass(), "providers", bound, Collections.emptyList());
        ready = true;
    }
}
