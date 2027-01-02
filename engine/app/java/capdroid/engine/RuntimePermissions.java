package capdroid.engine;

import android.content.pm.PermissionInfo;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** What the user has allowed. CapDroid's bridge decides it for all apps of the phone and says so here. */
class RuntimePermissions {
    static final Object sLock = new Object();
    /** Whether an app may only do what the user allowed. Off for an engine of its own: an app then has what it asks for. */
    static boolean sDenyAll;
    /** 1: the user said no. 2: and does not want to be asked again. */
    static final Map<String, Integer> sDenials = new HashMap<>();
    private static final Set<String> granted = new HashSet<>();

    static boolean isRuntime(String permission) {
        PermissionInfo info = PermissionDefs.info(permission);
        return info != null && info.getProtection() == PermissionInfo.PROTECTION_DANGEROUS;
    }

    /** 0 if the app may, as PackageManager.checkPermission() says it. */
    static int checkPackage(String app, String permission) {
        synchronized (sLock) {
            return granted.contains(app + " " + permission) || !sDenyAll && !sDenials.containsKey(permission) ? 0 : -1;
        }
    }

    /** Whether the bridge said that the app has it. Of those that other apps define only the bridge knows. */
    static boolean given(String app, String permission) {
        synchronized (sLock) {
            return granted.contains(app + " " + permission);
        }
    }

    static void grantRuntimePermission(String app, String permission) {
        synchronized (sLock) {
            granted.add(app + " " + permission);
        }
    }

    static void revokeRuntimePermission(String app, String permission) {
        synchronized (sLock) {
            granted.remove(app + " " + permission);
        }
    }
}
