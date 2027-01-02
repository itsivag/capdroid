package capdroid.engine;

import android.app.ActivityManager;
import android.app.ContentProviderHolder;
import android.app.IActivityManager;
import android.app.IApplicationThread;
import android.app.IServiceConnection;
import android.app.Notification;
import android.content.ComponentName;
import android.content.IIntentReceiver;
import android.content.IIntentSender;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.UserInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.util.Log;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** What Android's activity manager knows of processes and passes on: broadcasts, services, providers, pending intents. */
class Processes {
    interface Binding {
        void bind(IApplicationThread thread, long start) throws Exception;
    }

    private final Map<String, ContentProviderHolder> providers = new HashMap<>();
    final Service service;

    Processes(Binding binding) {
        InstalledPackages packages = InstalledPackages.current();
        String app = AppRunner.app;
        BroadcastQueue broadcasts = BroadcastQueue.get();
        ActiveServices services = ActiveServices.get();
        PendingIntents pending = PendingIntents.get();
        service = new Service(IActivityManager.class)
                .on("attachApplication", a -> {
                    AppProcess.attach((IApplicationThread) a[0]);
                    binding.bind((IApplicationThread) a[0], (Long) a[1]);
                    return null;
                })
                .on("finishAttachApplication", a -> {
                    AppProcess.current().bound();
                    BroadcastQueue.get().begin();
                    ActivityTasks.get().onProcessBound(AppProcess.current());
                    return null;
                })
                .on("getCurrentUser", a -> new UserInfo(0, "", UserInfo.FLAG_FULL | UserInfo.FLAG_PRIMARY | UserInfo.FLAG_ADMIN))
                .on("getCurrentUserId", a -> 0)
                .on("isUserRunning", a -> true)
                .on("getRunningUserIds", a -> new int[] {0})
                .on("getConfiguration", a -> DeviceConfiguration.global())
                .on("checkPermission", a -> check(packages, (String) a[0], (Integer) a[2]))
                .on("checkPermissionForDevice", a -> check(packages, (String) a[0], (Integer) a[2]))
                .on("checkUriPermission", a -> uri(packages, (Uri) a[0]))
                .on("checkContentUriPermissionFull", a -> uri(packages, (Uri) a[0]))
                .on("checkUriPermissions", a -> ((List<?>) a[0]).stream().mapToInt(u -> uri(packages, (Uri) u)).toArray())
                .on("grantUriPermission", a -> null)
                .on("revokeUriPermission", a -> null)
                .on("registerReceiverWithFeature", a -> broadcasts.register((IIntentReceiver) a[4], (IntentFilter) a[5], (String) a[6], (Integer) a[8]))
                .on("unregisterReceiver", a -> {
                    broadcasts.unregister((IIntentReceiver) a[0]);
                    return null;
                })
                .on("broadcastIntentWithFeature", a -> broadcasts.broadcast((Intent) a[2], (String) a[3], (IIntentReceiver) a[4], (Integer) a[5], (String) a[6], (Bundle) a[7],
                        (Boolean) a[13], (Boolean) a[14], false, (String[]) a[8]))
                .on("unbroadcastIntent", a -> {
                    broadcasts.removeSticky((Intent) a[1]);
                    return null;
                })
                .on("finishReceiver", a -> {
                    broadcasts.finish((Integer) a[1], (String) a[2], (Bundle) a[3], (Boolean) a[4]);
                    return null;
                })
                .on("startService", a -> services.start((Intent) a[1], (String) a[2]))
                .on("stopService", a -> services.stop((Intent) a[1], (String) a[2]))
                .on("stopServiceToken", a -> services.stopSelf((ComponentName) a[0], (IBinder) a[1], (Integer) a[2]))
                .on("setServiceForeground", a -> {
                    services.foreground((ComponentName) a[0], (IBinder) a[1], (Integer) a[2], (Notification) a[3], (Integer) a[4], (Integer) a[5]);
                    return null;
                })
                .on("getForegroundServiceType", a -> services.foregroundType((ComponentName) a[0]))
                .on("bindService", a -> services.bind((Intent) a[2], (String) a[3], (IServiceConnection) a[4], (Long) a[5]))
                .on("bindServiceInstance", a -> services.bind((Intent) a[2], (String) a[3], (IServiceConnection) a[4], (Long) a[5]))
                .on("unbindService", a -> services.unbind((IServiceConnection) a[0]))
                .on("updateServiceGroup", a -> null)
                .on("publishService", a -> {
                    services.publish((IBinder) a[0], (IBinder) a[1], (IBinder) a[2]);
                    return null;
                })
                .on("unbindFinished", a -> {
                    services.unbound((IBinder) a[0], (IBinder) a[1], true);
                    return null;
                })
                .on("serviceDoneExecuting", a -> null)
                .on("peekService", a -> services.peek((Intent) a[0], (String) a[1]))
                .on("getServices", a -> services.getServices((Integer) a[0]))
                .on("getContentProvider", a -> provider((String) a[2]))
                .on("getMimeTypeFilterAsync", a -> {
                    new Thread(() -> type((Uri) a[0], (android.os.RemoteCallback) a[2]), "type of " + a[0]).start();
                    return null;
                })
                .on("publishContentProviders", a -> publish((List<?>) a[1]))
                .on("refContentProvider", a -> true)
                .on("removeContentProvider", a -> null)
                .on("getIntentSenderWithFeature", a -> pending.getIntentSender((Integer) a[0], (String) a[1], (String) a[2], (IBinder) a[3], (String) a[4], (Integer) a[5], (Intent[]) a[6],
                        (String[]) a[7], (Integer) a[8], (Bundle) a[9]))
                .on("sendIntentSender", a -> pending.sendWithFlags((IIntentSender) a[1], (Integer) a[3], (Intent) a[4], (String) a[5], (IIntentReceiver) a[6], null, null, -1, 0, 0, (Bundle) a[8]))
                .on("cancelIntentSender", a -> {
                    pending.cancel((IIntentSender) a[0]);
                    return null;
                })
                .on("registerIntentSenderCancelListenerEx", a -> true)
                .on("unregisterIntentSenderCancelListener", a -> null)
                .on("getInfoForIntentSender", a -> pending.info((IIntentSender) a[0]))
                .on("getRunningAppProcesses", a -> new ArrayList<>(List.of(self(new ActivityManager.RunningAppProcessInfo()))))
                .on("getMyMemoryState", a -> self((ActivityManager.RunningAppProcessInfo) a[0]))
                .on("getUidProcessState", a -> self(new ActivityManager.RunningAppProcessInfo()).processState)
                .on("getMemoryInfo", a -> {
                    ActivityManager.MemoryInfo m = (ActivityManager.MemoryInfo) a[0];
                    m.totalMem = m.advertisedMem = Process.getTotalMemory();
                    m.availMem = Process.getFreeMemory();
                    m.threshold = m.totalMem / 20;
                    return null;
                })
                .on("getProcessMemoryInfo", a -> {
                    android.os.Debug.MemoryInfo[] all = new android.os.Debug.MemoryInfo[((int[]) a[0]).length];
                    for (int i = 0; i < all.length; i++) {
                        all[i] = new android.os.Debug.MemoryInfo();
                    }
                    return all;
                })
                .on("registerUidObserver", a -> null)
                .on("registerProcessObserver", a -> null)
                .on("setRenderThread", a -> null)
                .on("isUserAMonkey", a -> false)
                .on("killBackgroundProcesses", a -> null)
                .on("handleApplicationStrictModeViolation", a -> null)
                .on("handleApplicationWtf", a -> false)
                .on("handleApplicationCrash", a -> {
                    android.app.ApplicationErrorReport.CrashInfo crash = (android.app.ApplicationErrorReport.CrashInfo) a[1];
                    Log.e("AndroidRuntime", "FATAL EXCEPTION\nProcess: " + app + ", PID: " + Process.myPid() + "\n" + crash.stackTrace);
                    Runtime.getRuntime().halt(1);
                    return null;
                });
    }

    private static int check(InstalledPackages packages, String permission, int uid) {
        return uid == Process.SYSTEM_UID || uid == 0 ? PackageManager.PERMISSION_GRANTED : packages.checkUid(uid, permission);
    }

    private static int uri(InstalledPackages packages, Uri uri) {
        ProviderInfo owner = packages.provider(String.valueOf(uri.getAuthority()), 0);
        return owner != null && owner.packageName.equals(AppRunner.app) ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED;
    }

    private static ActivityManager.RunningAppProcessInfo self(ActivityManager.RunningAppProcessInfo info) {
        info.processName = AppRunner.app;
        info.pid = Process.myPid();
        info.uid = Process.myUid();
        info.pkgList = new String[] {AppRunner.app};
        boolean seen = ActivityTasks.get().resumed() != null;
        boolean busy = ActiveServices.get().getServices(100).stream().anyMatch(s -> s.foreground);
        info.importance = seen ? ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND : busy ? ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
                : ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED;
        info.processState = seen ? ActivityManager.PROCESS_STATE_TOP : busy ? ActivityManager.PROCESS_STATE_FOREGROUND_SERVICE : ActivityManager.PROCESS_STATE_CACHED_ACTIVITY;
        return info;
    }

    // ---- providers ---------------------------------------------------------------------------------------------------------------

    /** A provider that the engine itself offers, such as Android's settings. */
    synchronized void offer(String authority, ContentProviderHolder holder) {
        providers.put(authority, holder);
    }

    private synchronized Object publish(List<?> all) {
        for (Object each : all) {
            ContentProviderHolder holder = (ContentProviderHolder) each;
            holder.noReleaseNeeded = true;
            for (String authority : holder.info.authority.split(";")) {
                providers.put(authority, holder);
            }
        }
        return null;
    }

    private static void type(Uri uri, android.os.RemoteCallback to) {
        Bundle answer = new Bundle();
        try (android.content.ContentProviderClient its = AppProcess.context().getContentResolver().acquireUnstableContentProviderClient(uri)) {
            answer.putString("result", its == null ? null : its.getType(uri));
        } catch (android.os.RemoteException | RuntimeException e) {
            android.util.Log.w("ActivityManager", "no type for " + uri, e);
        }
        to.sendResult(answer);
    }

    private Object provider(String authority) {
        synchronized (this) {
            if (providers.containsKey(authority)) {
                return providers.get(authority);
            }
        }
        ProviderInfo info = InstalledPackages.current().provider(authority, 0);
        if (info == null || !info.packageName.equals(AppRunner.app) && !info.packageName.equals(InputMethods.PACKAGE)) {
            return null;
        }
        // The app's own provider that is not up yet: Android lets the process make it itself
        ContentProviderHolder own = new ContentProviderHolder(info);
        own.noReleaseNeeded = true;
        own.mLocal = true;
        return own;
    }
}
