package capdroid.engine;

import android.app.ActivityManager;
import android.app.IApplicationThread;
import android.app.IServiceConnection;
import android.app.Notification;
import android.app.ServiceStartArgs;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ParceledListSlice;
import android.content.pm.ServiceInfo;
import android.content.res.CompatibilityInfo;
import android.os.Binder;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The app's services that run. CapDroid's bridge uses it by these names. */
class ActiveServices {
    static class ServiceRecord {
        final Binder token = new Binder();
        final ComponentName name;
        final ServiceInfo info;
        final Map<Intent.FilterComparison, Bound> bound = new LinkedHashMap<>();
        final long since = SystemClock.elapsedRealtime();
        boolean started, foreground;
        int starts, foregroundId, foregroundType;

        ServiceRecord(ServiceInfo info) {
            this.info = info;
            name = info.getComponentName();
        }

        int clients() {
            return bound.values().stream().mapToInt(b -> b.connections.size()).sum();
        }
    }

    /** One intent that a service is bound with, and who holds it. */
    static class Bound {
        final Binder token = new Binder();
        final Intent intent;
        final Map<IBinder, IServiceConnection> connections = new LinkedHashMap<>();
        IBinder binder;
        boolean asked, answered, again;

        Bound(Intent intent) {
            this.intent = intent;
        }
    }

    private static final ActiveServices one = new ActiveServices();
    final Map<ComponentName, ServiceRecord> mServices = new LinkedHashMap<>();

    static ActiveServices get() {
        return one;
    }

    private static IApplicationThread thread() {
        return AppProcess.current().mThread;
    }

    private static int state() {
        return ActivityManager.PROCESS_STATE_TOP;
    }

    private static ServiceInfo find(Intent intent, String type) {
        for (InstalledPackages.Match m : InstalledPackages.current().find("service", intent, type, 0)) {
            if (m.app().name().equals(AppRunner.app) || InputMethods.PACKAGE.equals(m.app().name()) && InputMethods.SERVICE.equals(m.info().name)) {
                return (ServiceInfo) m.info();
            }
        }
        return null;
    }

    private ServiceRecord running(ServiceInfo info) throws RemoteException {
        ServiceRecord r = mServices.get(info.getComponentName());
        if (r == null) {
            r = new ServiceRecord(info);
            mServices.put(r.name, r);
            thread().scheduleCreateService(r.token, info, CompatibilityInfo.DEFAULT_COMPATIBILITY_INFO, state());
        }
        return r;
    }

    synchronized ComponentName start(Intent intent, String type) throws RemoteException {
        ServiceInfo info = find(intent, type);
        if (info == null) {
            return null;
        }
        ServiceRecord r = running(info);
        r.started = true;
        thread().scheduleServiceArgs(r.token, new ParceledListSlice<>(new ArrayList<>(List.of(new ServiceStartArgs(false, ++r.starts, 0, new Intent(intent))))));
        return r.name;
    }

    private void check(ServiceRecord r) throws RemoteException {
        if (!r.started && r.clients() == 0 && mServices.remove(r.name) != null) {
            if (r.foreground) {
                calm(r, true);
            }
            thread().scheduleStopService(r.token);
        }
    }

    synchronized int stop(Intent intent, String type) throws RemoteException {
        ServiceInfo info = find(intent, type);
        ServiceRecord r = info == null ? null : mServices.get(info.getComponentName());
        if (r == null) {
            return 0;
        }
        r.started = false;
        check(r);
        return 1;
    }

    synchronized boolean stopSelf(ComponentName name, IBinder token, int start) throws RemoteException {
        ServiceRecord r = mServices.get(name);
        if (r == null || r.token != token || start >= 0 && start != r.starts) {
            return false;
        }
        r.started = false;
        check(r);
        return true;
    }

    synchronized void foreground(ComponentName name, IBinder token, int id, Notification notification, int flags, int type) {
        ServiceRecord r = mServices.get(name);
        if (r == null || r.token != token) {
            return;
        }
        if (id == 0) {
            if (r.foreground) {
                calm(r, (flags & android.app.Service.STOP_FOREGROUND_REMOVE) != 0);
            }
            return;
        }
        r.foreground = true;
        r.foregroundId = id;
        r.foregroundType = type == ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST ? r.info.getForegroundServiceType() : type;
        notification.flags |= Notification.FLAG_FOREGROUND_SERVICE | Notification.FLAG_NO_CLEAR | Notification.FLAG_ONGOING_EVENT;
        Notifications.get().post(null, id, notification);
    }

    synchronized int foregroundType(ComponentName name) {
        ServiceRecord r = mServices.get(name);
        return r == null || !r.foreground ? 0 : r.foregroundType;
    }

    private void calm(ServiceRecord r, boolean remove) {
        r.foreground = false;
        Notifications.get().leave(r.foregroundId, remove);
    }

    synchronized int bind(Intent intent, String type, IServiceConnection connection, long flags) throws RemoteException {
        ServiceInfo info = find(intent, type);
        if (info == null) {
            return 0;
        }
        ServiceRecord r = mServices.get(info.getComponentName());
        if (r == null) {
            if ((flags & Context.BIND_AUTO_CREATE) == 0) {
                return 1;
            }
            r = running(info);
        }
        Bound b = r.bound.computeIfAbsent(new Intent.FilterComparison(intent), k -> new Bound(new Intent(intent)));
        boolean first = b.connections.isEmpty();
        b.connections.put(connection.asBinder(), connection);
        if (b.answered) {
            connection.connected(r.name, b.binder, null, false);
            if (first && b.again) {
                thread().scheduleBindService(r.token, b.token, b.intent, true, state(), 0);
            }
        } else if (!b.asked) {
            b.asked = true;
            thread().scheduleBindService(r.token, b.token, b.intent, false, state(), 0);
        }
        return 1;
    }

    synchronized void publish(IBinder token, IBinder bound, IBinder binder) throws RemoteException {
        for (ServiceRecord r : mServices.values()) {
            for (Bound b : r.bound.values()) {
                if (r.token == token && b.token == bound && !b.answered) {
                    b.answered = true;
                    b.binder = binder;
                    for (IServiceConnection c : List.copyOf(b.connections.values())) {
                        c.connected(r.name, binder, null, false);
                    }
                }
            }
        }
    }

    synchronized boolean unbind(IServiceConnection connection) throws RemoteException {
        boolean found = false;
        for (ServiceRecord r : List.copyOf(mServices.values())) {
            for (Bound b : r.bound.values()) {
                if (b.connections.remove(connection.asBinder()) != null) {
                    found = true;
                    if (b.connections.isEmpty() && b.answered) {
                        thread().scheduleUnbindService(r.token, b.token, b.intent);
                    }
                }
            }
            check(r);
        }
        return found;
    }

    /** The service has heard that nobody holds it any more, and says whether it wants to hear when that changes. */
    synchronized void unbound(IBinder token, IBinder bound, boolean again) {
        for (ServiceRecord r : mServices.values()) {
            for (Bound b : r.bound.values()) {
                if (r.token == token && b.token == bound) {
                    b.again = again;
                }
            }
        }
    }

    synchronized IBinder peek(Intent intent, String type) {
        ServiceInfo info = find(intent, type);
        ServiceRecord r = info == null ? null : mServices.get(info.getComponentName());
        Bound b = r == null ? null : r.bound.get(new Intent.FilterComparison(intent));
        return b == null ? null : b.binder;
    }

    synchronized List<ActivityManager.RunningServiceInfo> getServices(int most) {
        List<ActivityManager.RunningServiceInfo> all = new ArrayList<>();
        for (ServiceRecord r : mServices.values()) {
            if (all.size() == most) {
                break;
            }
            ActivityManager.RunningServiceInfo i = new ActivityManager.RunningServiceInfo();
            i.service = r.name;
            i.pid = Process.myPid();
            i.uid = Process.myUid();
            i.process = r.info.processName;
            i.foreground = r.foreground;
            i.started = r.started;
            i.clientCount = r.clients();
            i.activeSince = i.lastActivityTime = r.since;
            all.add(i);
        }
        return all;
    }
}
