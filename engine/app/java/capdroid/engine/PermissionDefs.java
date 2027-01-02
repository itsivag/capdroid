package capdroid.engine;

import android.content.pm.PermissionInfo;
import com.android.internal.pm.pkg.component.ParsedPermission;
import java.util.HashMap;
import java.util.Map;

/** The permissions there are: Android's own, and those of apps. */
class PermissionDefs {
    record Def(ParsedPermission parsed) {
        PermissionInfo toInfo() {
            PermissionInfo info = new PermissionInfo(parsed.getBackgroundPermission());
            info.name = parsed.getName();
            info.packageName = parsed.getPackageName();
            info.labelRes = parsed.getLabelRes();
            info.nonLocalizedLabel = parsed.getNonLocalizedLabel();
            info.descriptionRes = parsed.getDescriptionRes();
            info.icon = parsed.getIcon();
            info.group = parsed.getGroup();
            info.flags = parsed.getFlags() | PermissionInfo.FLAG_INSTALLED;
            info.protectionLevel = parsed.getProtectionLevel();
            return info;
        }
    }

    private static Map<String, Def> platform;

    static synchronized Map<String, Def> platform() {
        if (platform == null) {
            platform = of(InstalledPackages.current().get("android"));
        }
        return platform;
    }

    private static Map<String, Def> of(InstalledPackages.Pkg app) {
        Map<String, Def> all = new HashMap<>();
        app.manifest.getPermissions().forEach(p -> all.put(p.getName(), new Def(p)));
        return all;
    }

    static PermissionInfo info(String name) {
        Def known = platform().get(name);
        for (InstalledPackages.Pkg app : known != null ? java.util.List.<InstalledPackages.Pkg>of() : InstalledPackages.current().all()) {
            Def its = app.name().equals("android") ? null : of(app).get(name);
            known = its != null ? its : known;
        }
        return known == null ? null : known.toInfo();
    }

    /** Whether an app gets it for asking in its manifest. Unknown ones it never has, as on a phone. */
    static boolean ordinary(String name) {
        PermissionInfo info = info(name);
        return info != null && (info.getProtection() == PermissionInfo.PROTECTION_NORMAL
                || info.getProtection() == PermissionInfo.PROTECTION_SIGNATURE && info.packageName.equals(AppRunner.app));
    }
}
