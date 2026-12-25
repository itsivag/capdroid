package dev.apkbox.bridge;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.PatternMatcher;
import android.os.Process;
import android.util.Base64;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * NsdManager within the phone: its apps register, find and resolve each other's services, as devices do in a local network. Nothing
 * of it leaves the Mac or comes in. Every process keeps its services in a file of its own, next to one that stays locked while it lives.
 */
final class Nearby {
    private static final int INTERNAL_ERROR = 0, BAD_PARAMETERS = 6;    // NsdManager.FAILURE_…
    private static final String LABEL = "_[a-zA-Z0-9-_]{0,61}[a-zA-Z0-9]";
    private static final Pattern type = Pattern.compile("^\\.?(?:(" + LABEL + ")\\.(?:_sub\\.)?)?(" + LABEL + "\\._(?:tcp|udp))\\.?(?:local\\.?)?((?:," + LABEL + ")*)$");
    private static final String me = Process.myPid() + ".json";

    private static final ScheduledExecutorService work = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "apkbox-nearby");
        thread.setDaemon(true);
        return thread;
    });
    private static File folder;                 // null: this app is alone
    private static RandomAccessFile alive;      // its lock ends with the process, whatever ends that
    private static final Map<Object, NsdServiceInfo> own = new LinkedHashMap<>();   // this app's services
    private static final List<Watch> watches = new ArrayList<>();
    private static boolean polling;

    static void install(File bus) {
        folder = bus == null ? null : new File(bus, "nearby");
        Hooks.service(Context.NSD_SERVICE, "android.net.nsd.INsdManager", (method, args) -> method.getName().equals("connect") ? connect(method, args[0]) : null);
    }

    private static Object connect(Method method, Object client) {
        IBinder binder = new Binder();
        return Hooks.front(method.getReturnType().getName(), (call, args) -> {
            if (call.getName().equals("asBinder")) return binder;
            work.execute(() -> {        // as from another process: the answers come later
                try {
                    handle(client, call.getName(), args);
                } catch (IOException | RuntimeException | AssertionError e) {
                    Bridge.log("NsdManager: " + call.getName(), e);
                }
            });
            return null;
        });
    }

    private static final class Watch {
        Object client;
        int id;
        String type, subtype, name;     // a name: this one service, else all of the type
        String kind;                    // what to call: "find", "resolve" or "follow"
        Object request;
        Map<String, byte[]> seen = new LinkedHashMap<>();
    }

    private static List<Object> key(Object client, int id) { return Arrays.asList(client, id); }

    private static void handle(Object client, String call, Object[] args) throws IOException {
        int id = args == null || args.length == 0 || !(args[0] instanceof Integer) ? 0 : (Integer) args[0];
        switch (call) {
            case "registerService": {
                NsdServiceInfo wanted = (NsdServiceInfo) Hidden.run(args[1], "getServiceInfo");
                Matcher parts = type.matcher("" + wanted.getServiceType());
                if (wanted.getServiceName() == null || wanted.getServiceName().isEmpty() || !parts.matches() || parts.group(1) != null) {
                    Hidden.run(client, "onRegisterServiceFailed", id, INTERNAL_ERROR);
                    return;
                }
                NsdServiceInfo info = copy(bytes(wanted));
                info.setServiceType(parts.group(2));
                Set<String> subtypes = new HashSet<>(subtypes(wanted));
                for (String each : parts.group(3).split(",")) if (!each.isEmpty()) subtypes.add(each);
                Hidden.run(info, "setSubtypes", subtypes);
                if (info.getHostAddresses().isEmpty()) info.setHostAddresses(Collections.singletonList(InetAddress.getByAddress(new byte[] {127, 0, 0, 1})));
                register(key(client, id), info);
                NsdServiceInfo done = new NsdServiceInfo(); // Android tells only the name, which may be another one
                done.setServiceName(info.getServiceName());
                Hidden.run(client, "onRegisterServiceSucceeded", id, done);
                look(true);
                return;
            }
            case "unregisterService":
                if (own.remove(key(client, id)) != null) write();
                Hidden.run(client, "onUnregisterServiceSucceeded", id);
                look(true);
                return;
            case "discoverServices": {
                Object request = args[1];
                Matcher parts = type.matcher("" + Hidden.run(request, "getServiceType"));
                if (!parts.matches() || parts.group(3).indexOf(',', 1) > 0) {   // one subtype at a time
                    Hidden.run(client, "onDiscoverServicesFailed", id, INTERNAL_ERROR);
                    return;
                }
                String subtype = (String) Hidden.run(request, "getSubtype");
                if (subtype == null) subtype = parts.group(1) != null ? parts.group(1) : parts.group(3).isEmpty() ? null : parts.group(3).substring(1);
                Hidden.run(client, "onDiscoverServicesStarted", id, request);
                add(client, id, "find", parts.group(2), subtype, null, request);
                return;
            }
            case "stopDiscovery":
                remove(client, id);
                Hidden.run(client, "onStopDiscoverySucceeded", id);
                return;
            case "resolveService":
            case "registerServiceInfoCallback":
            case "registerServiceInfoCallbackWithRequest": {
                boolean resolve = call.equals("resolveService");
                if (!(args[1] instanceof NsdServiceInfo)) { // follows whatever a request finds
                    Matcher parts = type.matcher("" + Hidden.run(args[1], "getServiceType"));
                    if (!parts.matches()) Hidden.run(client, "onServiceInfoCallbackRegistrationFailed", id, BAD_PARAMETERS);
                    else {
                        Hidden.run(client, "onServiceInfoCallbackRegistered", id);
                        add(client, id, "follow", parts.group(2), (String) Hidden.run(args[1], "getSubtype"), null, args[1]);
                    }
                    return;
                }
                NsdServiceInfo info = (NsdServiceInfo) args[1];
                Matcher parts = type.matcher("" + info.getServiceType());
                if (info.getServiceName() == null || !parts.matches()) {
                    Hidden.run(client, resolve ? "onResolveServiceFailed" : "onServiceInfoCallbackRegistrationFailed", id, resolve ? INTERNAL_ERROR : BAD_PARAMETERS);
                    return;
                }
                if (!resolve) Hidden.run(client, "onServiceInfoCallbackRegistered", id);
                add(client, id, resolve ? "resolve" : "follow", parts.group(2), null, info.getServiceName(), null);
                return;
            }
            case "stopResolution":
                remove(client, id);
                Hidden.run(client, "onStopResolutionSucceeded", id);
                return;
            case "unregisterServiceInfoCallback":
                remove(client, id);
                Hidden.run(client, "onServiceInfoCallbackUnregistered", id);
                return;
            case "checkPermissionForService":   // these are all in the phone, so no app needs one
                for (Object each : args) if (each instanceof android.os.ResultReceiver) ((android.os.ResultReceiver) each).send(0, null);
                return;
            default:    // startDaemon, and offloading to the Wi-Fi chip
        }
    }

    // This app's services

    @SuppressWarnings("unchecked") private static Set<String> subtypes(NsdServiceInfo of) { return (Set<String>) Hidden.run(of, "getSubtypes"); }

    private static void register(Object key, NsdServiceInfo info) throws IOException {
        NsdServiceInfo before = own.remove(key);        // an update of it
        if (folder == null) {
            name(info, before);
            own.put(key, info);
            return;
        }
        folder.mkdirs();
        try (RandomAccessFile file = new RandomAccessFile(new File(folder, "lock"), "rw"); FileLock one = file.getChannel().lock()) { // two apps may want the same name now
            name(info, before);
            own.put(key, info);
            write();
        }
    }

    /** As Android, the second one of a name is "Name (2)". */
    private static void name(NsdServiceInfo info, NsdServiceInfo before) {
        Set<String> taken = new HashSet<>();
        for (NsdServiceInfo each : all()) if (each.getServiceType().equalsIgnoreCase(info.getServiceType())) taken.add(each.getServiceName().toLowerCase(java.util.Locale.ROOT));
        if (before != null) taken.remove(before.getServiceName().toLowerCase(java.util.Locale.ROOT));
        String first = info.getServiceName(), name = first;
        for (int i = 2; taken.contains(name.toLowerCase(java.util.Locale.ROOT)); i++) name = first + " (" + i + ")";
        info.setServiceName(name);
    }

    private static void write() throws IOException {
        if (folder == null) return;
        if (alive == null) {
            File file = new File(folder, Process.myPid() + ".alive");
            alive = new RandomAccessFile(file, "rw");
            alive.getChannel().lock();
        }
        StringBuilder all = new StringBuilder();
        for (NsdServiceInfo each : own.values()) all.append(Base64.encodeToString(bytes(each), Base64.NO_WRAP)).append('\n');
        Notes.replace(new File(folder, me), all.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] bytes(NsdServiceInfo of) {
        Parcel all = Parcel.obtain();
        try {
            of.writeToParcel(all, 0);
            return all.marshall();
        } finally {
            all.recycle();
        }
    }

    private static NsdServiceInfo copy(byte[] of) {
        Parcel all = Parcel.obtain();
        try {
            all.unmarshall(of, 0, of.length);
            all.setDataPosition(0);
            return NsdServiceInfo.CREATOR.createFromParcel(all);
        } finally {
            all.recycle();
        }
    }

    // Everybody's

    private static List<NsdServiceInfo> all() {
        List<NsdServiceInfo> all = new ArrayList<>(own.values());
        File[] files = folder == null ? null : folder.listFiles((in, name) -> name.endsWith(".json") && !name.equals(me));
        if (files == null) return all;
        Arrays.sort(files);
        for (File file : files) {
            File lock = new File(folder, file.getName().replace(".json", ".alive"));
            if (!lives(lock)) {
                file.delete();
                lock.delete();
                continue;
            }
            for (String line : Bus.read(file).split("\n")) if (!line.isEmpty()) all.add(copy(Base64.decode(line, 0)));
        }
        return all;
    }

    private static boolean lives(File lock) {
        try (RandomAccessFile file = new RandomAccessFile(lock, "rw"); FileLock mine = file.getChannel().tryLock()) {
            return mine == null;
        } catch (IOException e) {
            return false;
        }
    }

    private static void add(Object client, int id, String kind, String type, String subtype, String name, Object request) {
        Watch it = new Watch();
        it.client = client;
        it.id = id;
        it.kind = kind;
        it.type = type;
        it.subtype = subtype;
        it.name = name;
        it.request = request;
        watches.add(it);
        look(true);
    }

    private static void remove(Object client, int id) { watches.removeIf(it -> it.client == client && it.id == id); }

    /** Tells who waits what is new. While somebody does, this happens a few times a second. */
    private static void look(boolean once) {
        try {
            if (!watches.isEmpty()) {
                List<NsdServiceInfo> all = all();
                for (Watch each : new ArrayList<>(watches)) tell(each, all);
            }
        } catch (RuntimeException | AssertionError e) {
            Bridge.log("NsdManager cannot look for services", e);
        }
        if (once && polling || watches.isEmpty()) {
            if (!once) polling = false;
            return;
        }
        polling = true;
        work.schedule(() -> look(false), 400, TimeUnit.MILLISECONDS);
    }

    private static void tell(Watch it, List<NsdServiceInfo> all) {
        Map<String, byte[]> now = new LinkedHashMap<>();
        for (NsdServiceInfo each : all) if (wants(it, each)) now.put(each.getServiceName(), bytes(each));
        for (Map.Entry<String, byte[]> each : now.entrySet()) {
            byte[] before = it.seen.get(each.getKey());
            if (it.kind.equals("find") ? before != null : Arrays.equals(before, each.getValue())) continue;
            NsdServiceInfo info = copy(each.getValue());
            info.setNetwork(Hidden.app().getSystemService(ConnectivityManager.class).getActiveNetwork());
            switch (it.kind) {
                case "find":
                    Hidden.run(it.client, "onServiceFound", it.id, found(info));
                    break;
                case "resolve":
                    info.setServiceType("." + info.getServiceType());  // so says Android
                    watches.remove(it);
                    Hidden.run(it.client, "onResolveServiceSucceeded", it.id, info);
                    return;
                default:
                    Hidden.run(it.client, "onServiceUpdated", it.id, info);
            }
        }
        for (Map.Entry<String, byte[]> each : it.seen.entrySet()) {
            if (now.containsKey(each.getKey())) continue;
            if (it.kind.equals("find")) Hidden.run(it.client, "onServiceLost", it.id, found(copy(each.getValue())));
            else Hidden.run(it.client, "onServiceUpdatedLost", it.id, copy(each.getValue()));
        }
        it.seen = now;
    }

    /** What one knows before resolving it. */
    private static NsdServiceInfo found(NsdServiceInfo of) {
        NsdServiceInfo it = new NsdServiceInfo();
        it.setServiceName(of.getServiceName());
        it.setServiceType(of.getServiceType() + ".");
        it.setNetwork(of.getNetwork());
        Hidden.run(it, "setSubtypes", subtypes(of));
        return it;
    }

    private static boolean wants(Watch it, NsdServiceInfo of) {
        if (!it.type.equalsIgnoreCase(of.getServiceType()) || it.name != null && !it.name.equalsIgnoreCase(of.getServiceName())) return false;
        if (it.subtype != null && subtypes(of).stream().noneMatch(it.subtype::equalsIgnoreCase)) return false;
        if (it.request == null) return true;
        try {
            PatternMatcher name = (PatternMatcher) Hidden.run(it.request, "getServiceNameFilter");
            if (name != null && !name.match(of.getServiceName())) return false;
            for (Map.Entry<?, ?> each : ((Map<?, ?>) Hidden.run(it.request, "getAttributeFilters")).entrySet()) {
                byte[] value = of.getAttributes().get(each.getKey());
                if (value == null || !((PatternMatcher) Objects.requireNonNull(each.getValue())).match(new String(value, StandardCharsets.UTF_8))) return false;
            }
        } catch (AssertionError e) {
            // since Android 17
        }
        return true;
    }
}
