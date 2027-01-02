package capdroid.engine;

import android.content.pm.ApplicationInfo;
import com.android.internal.pm.parsing.PackageParser2;
import com.android.internal.pm.parsing.PackageParserException;
import com.android.internal.pm.parsing.pkg.ParsedPackage;
import com.android.internal.pm.pkg.parsing.ParsingPackageUtils;
import java.io.File;
import java.util.Set;

/** Reads APKs with Android's own parser. */
class ApkInstaller {
    private static Set<String> features = Set.of();

    static ParsedPackage parseFull(File code) throws PackageParserException {
        return read(code, features, code.equals(SystemAssets.framework));
    }

    static ParsedPackage read(File code, Set<String> features, boolean system) throws PackageParserException {
        ApkInstaller.features = features;
        try (PackageParser2 parser = new PackageParser2(null, null, new ParsedCache(features), new PackageParser2.Callback() {
            @Override
            public boolean isChangeEnabled(long change, ApplicationInfo app) {
                // Android turns these on only after a target SDK. Always answering yes rejects microG,
                // which still targets 29 and has services with intent filters and no android:exported.
                int after = android.content.pm.parsing.result.ParseInput.DeferredError.getTargetSdkForChange(change);
                return after < 0 || app.targetSdkVersion > after;
            }

            @Override
            public boolean hasFeature(String feature) {
                return features.contains(feature);
            }

            @Override
            public Set<String> getHiddenApiWhitelistedApps() {
                return Set.of();
            }

            @Override
            public Set<String> getInstallConstraintsAllowlist() {
                return Set.of();
            }
        })) {
            int how = ParsingPackageUtils.PARSE_MUST_BE_APK;
            try {
                if (!system) {
                    return parser.parsePackage(code, how | ParsingPackageUtils.PARSE_COLLECT_CERTIFICATES, true);
                }
            } catch (PackageParserException e) {
                android.util.Log.w("capdroid", "cannot read who signed " + code, e);
            }
            return parser.parsePackage(code, how, true);
        }
    }
}
