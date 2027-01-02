package parsed;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.ComponentInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcel;
import android.util.Log;
import java.security.MessageDigest;

/** Says what it learns about all installed apps, as digests. The same manifests must always give the same. */
public class Main extends android.app.Activity {
    private static final int[] KINDS = {
        PackageManager.GET_ACTIVITIES, PackageManager.GET_SERVICES, PackageManager.GET_RECEIVERS, PackageManager.GET_PROVIDERS, PackageManager.GET_PERMISSIONS,
        PackageManager.GET_SIGNING_CERTIFICATES, PackageManager.GET_CONFIGURATIONS, PackageManager.GET_META_DATA | PackageManager.GET_SHARED_LIBRARY_FILES,
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        PackageManager packages = getPackageManager();
        try {
            for (PackageInfo app : packages.getInstalledPackages(0)) {
                StringBuilder line = new StringBuilder("app " + app.packageName + " " + app.versionName);
                for (int kind : KINDS) {
                    PackageInfo info = packages.getPackageInfo(app.packageName, kind | PackageManager.GET_META_DATA | PackageManager.MATCH_DISABLED_COMPONENTS);
                    timeless(info.applicationInfo);
                    for (ComponentInfo[] all : new ComponentInfo[][] {info.activities, info.services, info.receivers, info.providers}) {
                        for (ComponentInfo one : all == null ? new ComponentInfo[0] : all) {
                            timeless(one.applicationInfo);
                        }
                    }
                    Parcel parcel = Parcel.obtain();
                    info.writeToParcel(parcel, 0);
                    line.append(' ').append(parcel.dataSize()).append(':').append(digest(parcel.marshall()));
                    parcel.recycle();
                }
                say(line.toString());
            }
            Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("https://example.org/abc"), "text/plain");
            say("view " + packages.queryIntentActivities(view, PackageManager.GET_RESOLVED_FILTER).stream().map(r -> r.activityInfo.name + " " + r.priority + " " + r.filter.countDataTypes()).toList());
            Bundle meta = packages.getApplicationInfo(getPackageName(), PackageManager.GET_META_DATA).metaData;
            say("meta " + meta.getString("word") + " " + meta.getInt("number") + " " + packages.getProperty("dev.capdroid.PROPERTY", getPackageName()).getBoolean());
            say("provider " + packages.resolveContentProvider("dev.capdroid.more", 0).initOrder);
            say("permission " + packages.getPermissionInfo("dev.capdroid.parsed.ASK", 0).getProtection() + " " + packages.getPermissionInfo("android.permission.CAMERA", 0).getProtection());
        } catch (Exception e) {
            say("failed " + e);
        }
        say("end");
    }

    /** When this description was made is in it, too. */
    private static void timeless(ApplicationInfo app) throws ReflectiveOperationException {
        if (app != null) {
            ApplicationInfo.class.getField("createTimestamp").setLong(app, 0);
        }
    }

    private static String digest(byte[] bytes) throws Exception {
        return android.util.Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes), android.util.Base64.NO_WRAP).substring(0, 10);
    }

    private static void say(String what) {
        Log.i("PARSED", what);
    }
}
