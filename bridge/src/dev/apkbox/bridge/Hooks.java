package dev.apkbox.bridge;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.ComponentInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Stands in front of apksim's activity manager and package manager in this app, and passes on what is for other apps. */
final class Hooks {
    static Object packages;             // apksim's own package manager
    private static Object activities;   // apksim's own activity manager

    interface Handler { Object handle(Method method, Object[] args) throws Throwable; }

    static Object front(String type, Handler handler) {
        Class<?> face = Hidden.type(type);
        return Proxy.newProxyInstance(Hooks.class.getClassLoader(), new Class<?>[] {face}, (it, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                switch (method.getName()) {
                    case "equals": return it == args[0];
                    case "hashCode": return System.identityHashCode(it);
                    default: return "apkbox bridge for " + type;
                }
            }
            return handler.handle(method, args);
        });
    }

    static void install() {
        Class<?> manager = Hidden.type("android.app.ActivityManager"), singleton = Hidden.type("android.util.Singleton");
        activities = Hidden.call(manager, "getService", null, new Class<?>[0]);
        Hidden.set(singleton, "mInstance", Hidden.get(manager, "IActivityManagerSingleton", null), front("android.app.IActivityManager", Hooks::activity));
        packages = Hidden.call(Hidden.thread, "getPackageManager", null, new Class<?>[0]);
        // Some of Android's checks ask whether the kernel is delivering a Binder call right now. Here it never is.
        Hidden.call(Binder.class, "setIsDirectlyHandlingTransactionOverride", null, new Class<?>[] {boolean.class}, true);
        service("appops", "com.android.internal.app.IAppOpsService", Hooks::appOps);
        content = Hidden.call(Hidden.type("android.content.IContentService$Stub"), "asInterface", null, new Class<?>[] {IBinder.class}, Hidden.call(Hidden.type("android.os.ServiceManager"), "getService", null, new Class<?>[] {String.class}, "content"));
        service("content", "android.content.IContentService", Hooks::content);
        service("uri_grants", "android.app.IUriGrantsManager", Access::keep);
        Hidden.set(android.content.ContentResolver.class, "sContentService", null, null);
        Hidden.set(Hidden.thread, "sPermissionManager", null, service("permissionmgr", "android.permission.IPermissionManager", Hooks::permissions));
        Hidden.set(Hidden.thread, "sPackageManager", null, front("android.content.pm.IPackageManager", Hooks::packageManager));
        // Android remembers these answers until the system says that an app came or went, which here nobody does.
        Hidden.run(PackageManager.class, "disablePackageInfoCache");
        Hidden.run(PackageManager.class, "disableApplicationInfoCache");
        Activities.install();
        Permits.install();
        HomeScreen.install();
    }

    /** Puts ours in front of a system service that apps ask through its Binder object. */
    static Object service(String name, String type, Handler handler) {
        Class<?> services = Hidden.type("android.os.ServiceManager");
        IBinder real = (IBinder) Hidden.call(services, "getService", null, new Class<?>[] {String.class}, name);
        Object own = Hidden.call(Hidden.type(type + "$Stub"), "asInterface", null, new Class<?>[] {IBinder.class}, real);
        Binder ours = new Binder();
        Bars.keep(name, own);
        Object front = front(type, (method, args) -> {
            Object answer = handler.handle(method, args);
            return answer == Bars.DONE ? null : answer != null ? answer : Hidden.invoke(method, own, args);
        });
        ours.attachInterface((IInterface) front, type);
        @SuppressWarnings("unchecked") Map<String, IBinder> cache = (Map<String, IBinder>) Hidden.get(services, "sCache", null);
        cache.put(name, ours);
        return front;
    }

    /** Android asks this service whether a package belongs to a uid, and whether an app may use what it has permission for. */
    private static Object appOps(Method method, Object[] args) {
        if (args != null && args.length > 2 && Permits.off(method, args[0], args[2])) return 2; // MODE_ERRORED
        // The user allows these in Android's settings. As with permissions, an app has what it asks for.
        if (method.getName().startsWith("checkOperation") && args[0] instanceof Integer && Hidden.self().equals(args[2])) {
            for (String each : new String[] {"android.permission.MANAGE_EXTERNAL_STORAGE", "android.permission.MANAGE_MEDIA"}) {
                if (args[0].equals(Hidden.run(android.app.AppOpsManager.class, "permissionToOpCode", each)) && Photos.holds(each)) return 0; // MODE_ALLOWED
            }
        }
        for (int i = 0; args != null && i < args.length; i++) {
            String app = args[i] instanceof Integer ? Bridge.bus.appOf((Integer) args[i]) : "";
            if (app.isEmpty() || app.equals(Hidden.self()) || i + 1 == args.length || !(args[i + 1] instanceof String)) continue;
            boolean same = app.equals(args[i + 1]);
            if (same && i == 1 && method.getReturnType() == int.class && Permits.denies(app, args[0])) return 1; // MODE_IGNORED
            if (method.getName().equals("checkPackage")) return same ? 0 : 2; // MODE_ALLOWED or MODE_ERRORED
            if (!same) return null;
            // apksim knows only this app, so ask as this app. Permissions are checked separately, for the real one.
            args[i] = Process.myUid();
            args[i + 1] = Hidden.self();
            return null;
        }
        return null;
    }

    private static Object content;      // apksim's own service for news about content

    private static boolean everyones(Uri uri) { return Photos.AUTHORITY.equals(uri.getAuthority()) || Documents.AUTHORITY.equals(uri.getAuthority()); }

    /** News about photos and documents is for all apps, as the files are. */
    private static Object content(Method method, Object[] args) {
        if (!Photos.on()) return null;
        if (method.getName().equals("registerContentObserver")) {
            if (Photos.AUTHORITY.equals(((Uri) args[0]).getAuthority())) Photos.watch();
            else if (Documents.on() && Documents.AUTHORITY.equals(((Uri) args[0]).getAuthority())) Documents.watch();
        } else if (method.getName().equals("notifyChange")) {
            Uri[] news = java.util.Arrays.stream((Uri[]) args[0]).filter(Hooks::everyones).toArray(Uri[]::new);
            if (news.length > 0) starting.execute(() -> {
                for (Apps.App app : Apps.others().values()) {
                    Link link = app.name.equals(Hidden.self()) ? null : Bridge.bus.to(app.name);
                    if (link == null) continue;
                    try {
                        ask(link, Desk.NEWS, data -> data.writeTypedArray(news, 0), reply -> null);
                    } catch (RemoteException | RuntimeException e) {
                        Bridge.log("could not tell " + app.name + " about photos", e);
                    }
                }
            });
        }
        return null;
    }

    /** What another app says that changed. */
    static void news(Uri[] what) {
        Uri[] photos = java.util.Arrays.stream(what).filter(Hooks::everyones).toArray(Uri[]::new);
        for (Method each : Hidden.type("android.content.IContentService").getMethods()) {
            if (!each.getName().equals("notifyChange")) continue;
            Object[] args = new Object[each.getParameterCount()];
            Class<?>[] types = each.getParameterTypes();
            for (int i = 0; i < args.length; i++) args[i] = types[i] == int.class ? (Object) 0 : types[i] == boolean.class ? (Object) false : null;
            args[0] = photos;
            args[args.length - 2] = android.os.Build.VERSION.SDK_INT;   // which rules hold for the caller
            args[args.length - 1] = Hidden.self();
            Hidden.invoke(each, content, args);
        }
    }

    /** Whether another app, given by its package, has a permission. */
    private static Object permissions(Method method, Object[] args) {
        Object own = args != null && args.length > 1 ? Permits.answer(method.getName(), args) : null;
        if (own != null || !method.getName().equals("checkPermission")) return own;
        String app = (String) args[0];
        return Apps.get(app) == null ? null : (Object) permission(app, (String) args[1]);
    }

    private static int permission(String app, String permission) {
        Link link = Bridge.bus.to(app); // it knows best what the user allowed it
        return (link != null ? Desk.holds(link, permission) : Apps.holds(app, permission)) ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED;
    }

    // Asking another app

    interface Fill { void in(Parcel data); }
    interface Read<T> { T from(Parcel reply); }

    static <T> T ask(Link link, int what, Fill fill, Read<T> read) throws RemoteException {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            fill.in(data);
            link.desk().transact(what, data, reply, 0);
            reply.readException();
            return read.from(reply);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static Object askPackages(Link link, String method, Object... args) throws RemoteException {
        Object result = ask(link, Desk.PACKAGE_MANAGER, data -> { data.writeString(method); data.writeArray(args); }, reply -> reply.readValue(null));
        // In its own process, every app has the same uid.
        ApplicationInfo app = result instanceof PackageInfo ? ((PackageInfo) result).applicationInfo
                : result instanceof ApplicationInfo ? (ApplicationInfo) result
                : result instanceof ComponentInfo ? ((ComponentInfo) result).applicationInfo
                : result instanceof ResolveInfo && ((ResolveInfo) result).serviceInfo != null ? ((ResolveInfo) result).serviceInfo.applicationInfo : null;
        if (app != null) app.uid = link.uid;
        if (result instanceof PackageInfo && MicroG.wants((PackageInfo) result)) {
            MicroG.sign((PackageInfo) result, (ApplicationInfo) askPackages(link, "getApplicationInfo", link.peer, (long) PackageManager.GET_META_DATA, 0));
        }
        return result;
    }

    static Object remotePackageInfo(Link link, long flags) {
        try {
            return askPackages(link, "getPackageInfo", link.peer, flags, 0);
        } catch (RemoteException e) {
            return null;
        }
    }

    /** This app as apksim knows it, with its real signature. */
    static PackageInfo ownPackageInfo(long flags) {
        return (PackageInfo) Hidden.call(Hidden.type("android.content.pm.IPackageManager"), "getPackageInfo", packages, new Class<?>[] {String.class, long.class, int.class}, Hidden.self(), flags, 0);
    }

    /** The app an intent names, if it is another one that this one may see. */
    static Apps.App target(Intent intent) {
        ComponentName component = intent.getComponent();
        String app = component != null ? component.getPackageName() : intent.getPackage();
        return Apps.sees(app) ? Apps.get(app) : null;
    }

    /** The same if it runs. */
    private static Link running(Object of) {
        String app = of instanceof Intent ? ((Intent) of).getComponent() != null ? ((Intent) of).getComponent().getPackageName() : ((Intent) of).getPackage()
                : of instanceof ComponentName ? ((ComponentName) of).getPackageName() : (String) of;
        return Apps.sees(app) ? Bridge.bus.to(app) : null;
    }

    // The activity manager

    private static final class Connection { final IBinder token = new Binder(); Link link; boolean ended; }
    private static final Map<IBinder, Connection> connections = new IdentityHashMap<>();
    private static final ExecutorService binding = Executors.newCachedThreadPool(Hooks::thread), starting = Executors.newSingleThreadExecutor(Hooks::thread);

    private static Thread thread(Runnable work) {
        Thread thread = new Thread(work, "apkbox-service");
        thread.setDaemon(true);
        return thread;
    }

    private static Object activity(Method method, Object[] args) throws Throwable {
        switch (method.getName()) {
            case "bindService":
            case "bindServiceInstance": {
                Intent intent = (Intent) args[2];
                if (Side.bind(method, activities, args)) return 1;
                if (Elsewhere.bind(method, activities, args)) return 1;
                Apps.App app = target(intent);
                if (app != null && MicroG.sleeps(app.name, args)) return 0;
                if (app != null) return bind(app, new Intent(intent), (String) args[3], args[4], ((Long) args[5]).intValue());
                break;
            }
            case "unbindService": {
                if (Side.unbind(method, activities, args)) return true;
                if (Elsewhere.unbind(method, activities, args)) return true;
                Connection it;
                synchronized (connections) {
                    it = connections.remove(((IInterface) args[0]).asBinder());
                }
                if (it == null) break;
                Link link;
                synchronized (it) {
                    it.ended = true;
                    link = it.link;
                }
                if (link != null) binding.execute(() -> tell(link, Desk.UNBIND, it.token));
                return true;
            }
            case "startService":
                if (target((Intent) args[1]) == null) break;
                if (MicroG.sleeps(target((Intent) args[1]).name, args)) return null;
                return startService((Intent) args[1], (Boolean) args[3]);
            case "stopService": {
                if (target((Intent) args[1]) == null) break;
                Link link = running(args[1]);
                return link == null ? (Object) 0 : ask(link, Desk.STOP, data -> ((Intent) args[1]).writeToParcel(data, 0), Parcel::readInt);
            }
            case "broadcastIntent":     // caller, intent, type, last receiver, code, data, extras, permissions, app op, options, ordered, sticky
                Broadcasts.check((Intent) args[1]);
                if (!Broadcasts.leaves((Intent) args[1])) break;
                Broadcasts.send((Intent) args[1], (String) args[2], args[3], (Integer) args[4], (String) args[5], (Bundle) args[6], (String[]) args[7], (Boolean) args[10], (Boolean) args[11]);
                return 0;
            case "broadcastIntentWithFeature":  // the same, with a feature after the caller, and two lists of exclusions
                Broadcasts.check((Intent) args[2]);
                if (!Broadcasts.leaves((Intent) args[2])) break;
                Broadcasts.send((Intent) args[2], (String) args[3], args[4], (Integer) args[5], (String) args[6], (Bundle) args[7], (String[]) args[8], (Boolean) args[13], (Boolean) args[14]);
                return 0;
            case "sendIntentSender":    // caller, sender, token, code, intent, type, last receiver, permission, options
                return Pending.send(args[1], (Integer) args[3], (Intent) args[4], (String) args[5], args[6], null, null, -1, 0, 0, (Bundle) args[8]);
            case "getInfoForIntentSender":
                if (!Pending.remote(args[0])) break;
                return Pending.info(args[0]);
            case "checkUriPermission":
            case "checkContentUriPermissionFull": {
                Integer may = Grants.check((Uri) args[0], (Integer) args[2], (Integer) args[3]);
                if (may != null) return may;
                break;
            }
            case "checkUriPermissions": {
                List<?> uris = (List<?>) args[0];
                int[] all = new int[uris.size()];
                for (int i = 0; i < all.length; i++) {
                    Integer may = Grants.check((Uri) uris.get(i), (Integer) args[2], (Integer) args[3]);
                    all[i] = may == null ? PackageManager.PERMISSION_DENIED : may;
                }
                return all;
            }
            case "grantUriPermission":  // caller, app, address, mode
                if (Apps.get((String) args[1]) != null) Grants.give((Uri) args[2], (String) args[1], (Integer) args[3]);
                return null;
            case "revokeUriPermission":
                Grants.revoke((Uri) args[2], (String) args[1], (Integer) args[3]);
                return null;
            case "getContentProvider": {
                if (Photos.on() && Photos.AUTHORITY.equals(args[2])) return Photos.holder();
                if (Documents.on() && Documents.AUTHORITY.equals(args[2])) { Access.ready(); return Documents.holder(); }
                Permits.open((String) args[2]);
                Object own = Hidden.invoke(method, activities, args);
                if (own != null) return own;
                Access.ready();
                return provider((String) args[2], args);
            }
            case "checkPermission":
            case "checkPermissionForDevice": {
                String app = Bridge.bus.appOf((Integer) args[2]);
                Permits.ready((String) args[0]);
                if (app.isEmpty() || Apps.get(app) == null) break;
                return permission(app, (String) args[0]);
            }
        }
        return Hidden.invoke(method, activities, args);
    }

    /** The service of another app that an intent means, or null. Throws if this app may not use it. */
    private static ComponentName service(Intent intent, String type) {
        List<ResolveInfo> found = Apps.query(false, Apps.SERVICE, intent, type, Apps.MATCH);
        if (found.isEmpty()) return null;
        ServiceInfo info = found.get(0).serviceInfo;
        Apps.check(Hidden.self(), "using the service in " + intent, info, info.permission);
        return new ComponentName(info.packageName, info.name);
    }

    static ComponentName startService(Intent wanted, boolean foreground) {
        Apps.App app = target(wanted);
        Intent intent = new Intent(wanted);
        ComponentName name = service(intent, null);
        if (name == null) return null;
        Grants.give(intent, app.name);
        starting.execute(() -> {
            try {
                Phone.ask(app, Desk.START, data -> {
                    data.writeInt(foreground ? 1 : 0);
                    intent.writeToParcel(data, 0);
                }, reply -> null);
            } catch (RemoteException | RuntimeException e) {
                Bridge.log("could not start the service in " + intent, e);
            }
        });
        return name;
    }

    private static int bind(Apps.App app, Intent intent, String type, Object dispatcher, int flags) throws RemoteException {
        Link running = Bridge.bus.to(app.name);
        try {
            int may = running != null ? ask(running, Desk.MAY_BIND, data -> intent.writeToParcel(data, 0), Parcel::readInt) : service(intent, type) == null ? 0 : 1;
            if (may != 1) return may;
        } catch (SecurityException e) {
            Bridge.log(e.getMessage(), null);
            return -1;
        }
        Connection it = new Connection();
        synchronized (connections) {
            connections.put(((IInterface) dispatcher).asBinder(), it);
        }
        // As on Android, the app goes on and hears about the service later.
        binding.execute(() -> {
            try {
                Link link = Phone.ask(app, Desk.BIND, data -> {
                    data.writeStrongBinder(it.token);
                    data.writeInt(flags);
                    intent.writeToParcel(data, 0);
                }, reply -> {
                    ComponentName name = reply.readTypedObject(ComponentName.CREATOR);
                    connected(dispatcher, name, reply.readStrongBinder());
                    return Bridge.bus.to(app.name);
                });
                boolean ended;
                synchronized (it) {
                    ended = it.ended;
                    it.link = link;
                }
                if (ended && link != null) tell(link, Desk.UNBIND, it.token); // the app disconnected while this was on its way
            } catch (RemoteException | RuntimeException e) {
                Bridge.log("could not connect to " + intent + " in " + app.name, e);
            }
        });
        return 1;
    }

    static void connected(Object dispatcher, ComponentName name, IBinder binder) { connected(dispatcher, name, binder, false); }

    static void connected(Object dispatcher, ComponentName name, IBinder binder, boolean dead) {
        for (Method method : Hidden.type("android.app.IServiceConnection").getMethods()) {
            if (method.getName().equals("connected")) {
                Object[] args = new Object[method.getParameterCount()]; // name, binder, a session in newer versions, dead
                args[0] = name;
                args[1] = binder;
                args[args.length - 1] = dead;
                Hidden.invoke(method, dispatcher, args);
                return;
            }
        }
    }

    static void tell(Link link, int what, IBinder token) {
        Parcel data = Parcel.obtain();
        try {
            data.writeStrongBinder(token);
            link.desk().transact(what, data, null, 0);
        } catch (RemoteException e) {
            // It is gone, and so is what this was about.
        } finally {
            data.recycle();
        }
    }

    private static Object provider(String authority, Object[] args) throws RemoteException {
        ProviderInfo info = (ProviderInfo) Hidden.run(Apps.view(false), "providerForAuthority", authority, Apps.MATCH);
        return info == null || info.packageName.equals(Hidden.self()) || MicroG.sleeps(info.packageName, args) ? null : Phone.ask(Apps.get(info.packageName), Desk.PROVIDER, data -> data.writeString(authority), reply -> {
            IBinder binder = reply.readStrongBinder();
            return binder == null ? null : Hidden.holder(info, binder);
        });
    }

    // The package manager

    private static Object packageManager(Method method, Object[] args) throws Throwable {
        String name = method.getName();
        switch (name) {
            case "getPackagesForUid": {
                String app = Bridge.bus.appOf((Integer) args[0]);
                if (!app.isEmpty()) return new String[] {app};
                break;
            }
            case "getNameForUid": {
                String app = Bridge.bus.appOf((Integer) args[0]);
                if (!app.isEmpty()) return app;
                break;
            }
            case "getPackageInfo":
            case "getApplicationInfo":
            case "getServiceInfo":
            case "resolveService":
            case "queryIntentServices": {   // it knows best what it has turned on and off itself
                Link link = running(args[0]);
                if (link != null) return askPackages(link, name, args);
                break;
            }
            case "getPackageInstaller": return Installer.service();
            case "canRequestPackageInstalls": return Installer.mayInstall();
            case "hasSystemFeature":
                if (Camera.has((String) args[0]) || Finger.has((String) args[0]) || Pip.has((String) args[0]) || Widgets.has((String) args[0])) return true;
                break;
            case "getSystemAvailableFeatures": return Widgets.addTo(Pip.addTo(Finger.addTo(Camera.addTo(Hidden.invoke(method, packages, args)))));
            case "checkPermission":
                if (Apps.get((String) args[1]) != null) return permission((String) args[1], (String) args[0]);
                break;
        }
        Object others = Packages.answer(name, args);
        if (others != null) return others;
        Object own = Hidden.invoke(method, packages, args);
        if (own instanceof PackageInfo && MicroG.wants((PackageInfo) own)) { // microG checks how it looks to others
            MicroG.sign((PackageInfo) own, Hidden.app() == null ? null : Hidden.app().getPackageManager().getApplicationInfo((String) args[0], PackageManager.GET_META_DATA));
        }
        return own;
    }
}
