package dev.apkbox.bridge;

import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ComponentInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Serves the other apps: starts and connects to this app's services for them, and answers questions about this app. */
final class Desk extends Binder {
    static final int BIND = 1, UNBIND = 2, START = 3, BROADCAST = 4, PROVIDER = 5, PACKAGE_MANAGER = 6, STOP = 7, MAY_BIND = 8,
            ACTIVITY = 9, SEND = 10, SENDER = 11, GRANT = 12, MAY_OPEN = 13, RECEIVERS = 14, DELIVER = 15, NEWS = 16, SEND_RESULT = 17, CREDENTIAL_QUERY = 18, CREDENTIAL_SELECT = 19, ACCOUNT_LIST = 20, ACCOUNT_PLAY_TOKEN = 21, DOCUMENTS = 40;

    private static final class Bound { ServiceConnection connection; Link link; }
    private final Map<IBinder, Bound> bound = new IdentityHashMap<>();
    private final Map<IBinder, Provider> providers = new IdentityHashMap<>();

    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
        Link caller = Link.current.get();
        if (caller == null) return false;
        Apps.met(caller.peer);
        long identity = Binder.clearCallingIdentity(); // what follows is this app's own doing
        try {
            switch (code) {
                case BIND: {
                    IBinder token = data.readStrongBinder();
                    int how = data.readInt();
                    bind(caller, token, Intent.CREATOR.createFromParcel(data), how, reply);
                    return true;
                }
                case MAY_BIND: {    // as Android answers: 1, 0 for no such service, -1 if it is not allowed
                    int may;
                    try {
                        may = service(Intent.CREATOR.createFromParcel(data), caller) == null ? 0 : 1;
                    } catch (SecurityException e) {
                        Log.w("apkbox-bridge", e.getMessage());
                        may = -1;
                    }
                    reply.writeNoException();
                    reply.writeInt(may);
                    return true;
                }
                case UNBIND: unbind(data.readStrongBinder()); return true;
                case START: {
                    boolean foreground = data.readInt() == 1;
                    Intent intent = Intent.CREATOR.createFromParcel(data);
                    Grants.taken(intent);
                    ServiceInfo service = service(intent, caller);
                    if (service == null) throw new IllegalArgumentException("no service for " + intent);
                    intent.setComponent(new ComponentName(service.packageName, service.name));
                    if (foreground) app().startForegroundService(intent);
                    else app().startService(intent);
                    reply.writeNoException();
                    return true;
                }
                case STOP: {
                    Intent intent = Intent.CREATOR.createFromParcel(data);
                    boolean stopped = service(intent, caller) != null && app().stopService(intent);
                    reply.writeNoException();
                    reply.writeInt(stopped ? 1 : 0);
                    return true;
                }
                case PROVIDER: provider(caller, data.readString(), reply); return true;
                case BROADCAST: app(); Broadcasts.receive(caller, data); reply.writeNoException(); return true;
                case RECEIVERS: reply.writeNoException(); Broadcasts.receivers(caller, data, reply); return true;
                case DELIVER: app(); reply.writeNoException(); Broadcasts.deliver(caller, data, reply); return true;
                case ACTIVITY: app(); Activities.open(caller, data); reply.writeNoException(); return true;
                case SEND: reply.writeNoException(); reply.writeInt(Pending.send(data)); return true;
                case SEND_RESULT: reply.writeNoException(); reply.writeInt(Pending.sendResult(caller, data)); return true;
                case CREDENTIAL_QUERY: Credentials.query(caller, data, reply); return true;
                case CREDENTIAL_SELECT: reply.writeNoException(); reply.writeInt(Credentials.select(caller, data)); return true;
                case ACCOUNT_LIST: Accounts.list(caller, data, reply); return true;
                case ACCOUNT_PLAY_TOKEN: Accounts.playToken(caller, data, reply); return true;
                case SENDER: reply.writeNoException(); Pending.info(data.readStrongBinder(), reply); return true;
                case GRANT: Grants.change(caller, data); reply.writeNoException(); return true;
                case MAY_OPEN: {
                    Uri uri = Uri.CREATOR.createFromParcel(data);
                    reply.writeNoException();
                    reply.writeInt(Grants.may(data.readString(), uri, data.readInt()) ? 1 : 0);
                    return true;
                }
                case DOCUMENTS: Picker.answer(data, reply); return true;
                case NEWS: Hooks.news(data.createTypedArray(Uri.CREATOR)); reply.writeNoException(); return true;
                case PACKAGE_MANAGER: packageManager(data, reply); return true;
                default: return HomeScreen.desk(code, caller, data, reply);
            }
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    /** The app, once its own start-up code has run. */
    static Application app() {
        for (int i = 0; i < 1000; i++) {
            Application app = Hidden.app();
            if (app != null) return app;
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                break;
            }
        }
        throw new IllegalStateException("the app did not start");
    }

    /** A companion or side of this app is the app itself, even when the link was opened under the process name. */
    private static boolean sameApp(Link caller) {
        String self = Hidden.self();
        return self != null && (self.equals(caller.peer) || self.equals(Bridge.bus.appOf(caller.uid)));
    }

    /** Only what the app offers to others, and only to those that have the permission it asks for. */
    private static void check(ComponentInfo info, String permission, Link caller) {
        if (sameApp(caller)) return; // another process of this app
        if (!info.exported) throw new SecurityException(info.name + " is not exported by " + info.packageName);
        if (permission != null && !holds(caller, permission)) {
            throw new SecurityException(caller.peer + " needs " + permission + " to use " + info.name);
        }
    }

    /** Whether the other app has a permission. Its own system knows, unless this app is the one that defines it. */
    static boolean holds(Link app, String permission) {
        PackageInfo theirs = (PackageInfo) Hooks.remotePackageInfo(app, PackageManager.GET_PERMISSIONS | PackageManager.GET_SIGNING_CERTIFICATES);
        if (theirs == null || theirs.requestedPermissions == null) return false;
        int at = Arrays.asList(theirs.requestedPermissions).indexOf(permission);
        if (at < 0) return false;
        if ((theirs.requestedPermissionsFlags[at] & PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0) return true;
        PermissionInfo info = Apps.definition(permission);
        return info != null && !info.packageName.equals("android") && Apps.holds(app.peer, permission);
    }

    private static ServiceInfo service(Intent intent, Link caller) {
        ResolveInfo found = app().getPackageManager().resolveService(intent, 0);
        if (found == null) return null;
        check(found.serviceInfo, found.serviceInfo.permission, caller);
        return found.serviceInfo;
    }

    private void bind(Link caller, IBinder token, Intent intent, int flags, Parcel reply) {
        ServiceInfo service = service(intent, caller);
        if (service == null) throw new IllegalArgumentException("no service for " + intent);
        ComponentName name = new ComponentName(service.packageName, service.name);
        CompletableFuture<IBinder> answer = new CompletableFuture<>();
        Bound it = new Bound();
        it.link = caller;
        it.connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName n, IBinder binder) { answer.complete(binder); }
            @Override public void onServiceDisconnected(ComponentName n) {}
            @Override public void onNullBinding(ComponentName n) { answer.complete(null); }
        };
        if (!app().bindService(intent.setComponent(name), flags | Context.BIND_AUTO_CREATE, Runnable::run, it.connection)) {
            throw new IllegalStateException("could not start " + name);
        }
        synchronized (bound) {
            bound.put(token, it);
        }
        IBinder binder;
        try {
            binder = answer.get(20, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(name + " did not answer");
        }
        reply.writeNoException();
        reply.writeTypedObject(name, 0);
        reply.writeStrongBinder(binder);
    }

    private void unbind(IBinder token) {
        Bound it;
        synchronized (bound) {
            it = bound.remove(token);
        }
        if (it != null) app().unbindService(it.connection);
    }

    /** The other app is gone, so nobody will disconnect for it. */
    void ended(Link link) {
        Map<IBinder, Bound> left = new HashMap<>();
        synchronized (bound) {
            for (Map.Entry<IBinder, Bound> each : bound.entrySet()) if (each.getValue().link == link) left.put(each.getKey(), each.getValue());
            left.keySet().forEach(bound::remove);
        }
        for (Bound it : left.values()) app().unbindService(it.connection);
    }

    private void provider(Link caller, String authority, Parcel reply) {
        ProviderInfo info = app().getPackageManager().resolveContentProvider(authority, 0);
        IBinder real = null;
        if (info != null && info.packageName.equals(Hidden.self())) {
            if (!Grants.reaches(caller.peer, info)) {
                throw new SecurityException("Permission Denial: opening provider " + info.name + " from " + caller.peer + " (uid=" + caller.uid + ") that " + (info.exported ? "requires a permission" : "is not exported from UID " + Bridge.bus.uid()));
            }
            real = Hidden.provider(app().getContentResolver(), authority);
        }
        reply.writeNoException();
        if (real == null) {
            reply.writeStrongBinder(null);
            return;
        }
        synchronized (providers) {
            reply.writeStrongBinder(providers.computeIfAbsent(real, Provider::new));
        }
    }

    /** Ask this app's own package manager. Others may only ask it, not tell it to change something. */
    private static void packageManager(Parcel data, Parcel reply) {
        String name = data.readString();
        if (!name.matches("(get|query|resolve).*")) throw new SecurityException("other apps may not call " + name);
        Object[] args = data.readArray(Desk.class.getClassLoader());
        for (Method method : Hidden.type("android.content.pm.IPackageManager").getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == args.length) {
                Object result = Hidden.invoke(method, Hooks.packages, args);
                reply.writeNoException();
                reply.writeValue(result);
                return;
            }
        }
        throw new IllegalArgumentException("no " + name);
    }
}
