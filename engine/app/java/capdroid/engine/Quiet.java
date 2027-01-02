package capdroid.engine;

import android.content.AttributionSourceState;
import android.content.pm.PackageManager;
import android.permission.IPermissionChecker;
import android.os.Environment;
import android.os.UserHandle;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import java.io.File;
import android.app.AppOpsManager;
import android.app.UiModeManager;
import android.content.pm.UserInfo;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.RemoteException;
import android.os.UserManager;
import com.android.internal.os.IResultReceiver;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Services that Android expects to be there, although this phone has nothing behind them yet. They answer with nothing, and
 * the log names every call that somebody made to them.
 */
class Quiet {
    static void add(Map<String, Service> services) {
        services.putIfAbsent("storagestats", StorageStatistics.service());
        String[][] names = {
            {"permissionmgr", "android.permission.IPermissionManager"}, {"permission", "android.os.IPermissionController"}, {"permission_checker", "android.permission.IPermissionChecker"},
            {"appops", "com.android.internal.app.IAppOpsService"}, {"user", "android.os.IUserManager"}, {"power", "android.os.IPowerManager"},
            {"accessibility", "android.view.accessibility.IAccessibilityManager"}, {"notification", "android.app.INotificationManager"},
            {"alarm", "android.app.IAlarmManager"}, {"jobscheduler", "android.app.job.IJobScheduler"}, {"audio", "android.media.IAudioService"},
            {"clipboard", "android.content.IClipboard"}, {"connectivity", "android.net.IConnectivityManager"}, {"wifi", "android.net.wifi.IWifiManager"},
            {"phone", "com.android.internal.telephony.ITelephony"}, {"netstats", "android.net.INetworkStatsService"}, {"protolog_configuration", "com.android.internal.protolog.IProtoLogConfigurationService"}, {"netpolicy", "android.net.INetworkPolicyManager"},
            {"uimode", "android.app.IUiModeManager"}, {"vibrator_manager", "android.os.IVibratorManagerService"}, {"mount", "android.os.storage.IStorageManager"},
            {"location", "android.location.ILocationManager"}, {"account", "android.accounts.IAccountManager"}, {"autofill", "android.view.autofill.IAutoFillManager"},
            {"media_session", "android.media.session.ISessionManager"}, {"media_router", "android.media.IMediaRouterService"}, {"shortcut", "android.content.pm.IShortcutService"},
            {"device_policy", "android.app.admin.IDevicePolicyManager"}, {"device_identifiers", "android.os.IDeviceIdentifiersPolicyService"},
            {"content", "android.content.IContentService"}, {"content_capture", "android.view.contentcapture.IContentCaptureManager"},
            {"textservices", "com.android.internal.textservice.ITextServicesManager"},
            {"platform_compat", "com.android.internal.compat.IPlatformCompat"}, {"thermalservice", "android.os.IThermalService"},
            {"batteryproperties", "android.os.IBatteryPropertiesRegistrar"}, {"batterystats", "com.android.internal.app.IBatteryStats"},
            {"launcherapps", "android.content.pm.ILauncherApps"}, {"locale", "android.app.ILocaleManager"}, {"statusbar", "com.android.internal.statusbar.IStatusBarService"},
            {"game", "android.app.IGameManagerService"}, {"trust", "android.app.trust.ITrustManager"}, {"dropbox", "com.android.internal.os.IDropBoxManagerService"},
            {"fingerprint", "android.hardware.fingerprint.IFingerprintService"}, {"wallpaper", "android.app.IWallpaperManager"}, {"country_detector", "android.location.ICountryDetector"},
            {"companiondevice", "android.companion.ICompanionDeviceManager"}, {"virtualdevice", "android.companion.virtual.IVirtualDeviceManager"},
            {"auth", "android.hardware.biometrics.IAuthService"}, {"deviceidle", "android.os.IDeviceIdleController"}, {"texttospeech", "android.speech.tts.ITextToSpeechManager"},
            {"appwidget", "com.android.internal.appwidget.IAppWidgetService"}, {"uri_grants", "android.app.IUriGrantsManager"}, {"nfc", "android.nfc.INfcAdapter"},
            {"telephony.registry", "com.android.internal.telephony.ITelephonyRegistry"}, {"isub", "com.android.internal.telephony.ISub"}, {"role", "android.app.role.IRoleManager"},
            {"slice", "android.app.slice.ISliceManager"}, {"media.camera", "android.hardware.ICameraService"}, {"bluetooth_manager", "android.bluetooth.IBluetoothManager"},
            {"hardware_properties", "android.os.IHardwarePropertiesManager"}, {"print", "android.print.IPrintManager"}, {"servicediscovery", "android.net.nsd.INsdManager"},
            {"domain_verification", "android.content.pm.verify.domain.IDomainVerificationManager"},
            {"grammatical_inflection", "android.app.IGrammaticalInflectionManager"}, {"crossprofileapps", "android.content.pm.ICrossProfileApps"},
            {"usb", "android.hardware.usb.IUsbManager"}, {"time_detector", "android.app.timedetector.ITimeDetectorService"}, {"performance_hint", "android.os.IHintManager"},
            {"textclassification", "android.service.textclassifier.ITextClassifierService"}, {"translation", "android.view.translation.ITranslationManager"},
            {"credential", "android.credentials.ICredentialManager"}, {"search", "android.app.ISearchManager"}, {"tare", "android.app.tare.IEconomyManager"}, {"usagestats", "android.app.usage.IUsageStatsManager"},
        };
        for (String[] one : names) {
            if (!services.containsKey(one[0])) {
                try {
                    services.put(one[0], new Service(Class.forName(one[1])));
                } catch (ClassNotFoundException e) {
                    android.util.Log.i("capdroid", "this phone has no " + one[0]);
                }
            }
        }
        user(services.get("user"));
        // Build.getSerial() asks this service. A missing answer is null, and callers such as microG then crash.
        String serial = android.os.SystemProperties.get("ro.serialno", android.os.Build.UNKNOWN);
        services.get("device_identifiers").on("getSerial", a -> serial).on("getSerialForPackage", a -> serial);
        // TrafficStats reads this config and crashes when the service answers with nothing.
        android.net.netstats.TrafficStatsRateLimitCacheConfig traffic = new android.net.netstats.TrafficStatsRateLimitCacheConfig.Builder()
                .setIsCacheEnabled(false).setExpiryDurationMs(0).setMaxEntries(0).build();
        services.get("netstats").on("getRateLimitCacheConfig", a -> traffic);
        services.get("uimode").on("getCurrentModeType", a -> Configuration.UI_MODE_TYPE_NORMAL)
                .on("getNightMode", a -> DeviceConfiguration.night ? UiModeManager.MODE_NIGHT_YES : UiModeManager.MODE_NIGHT_NO);
        for (String name : new String[] {"checkOperation", "checkOperationRaw", "checkOperationForDevice", "checkOperationRawForDevice"}) {
            services.get("appops").on(name, a -> mode((Integer) a[0]));
        }
        InstalledPackages packages = InstalledPackages.current();
        services.get("permissionmgr").on("getPermissionInfo", a -> PermissionDefs.info((String) a[0]))
                .on("checkPermission", a -> packages.check((String) a[0], (String) a[1])).on("checkUidPermission", a -> packages.checkUid((Integer) a[0], (String) a[1]));
        services.get("permission_checker").on("checkPermission", a -> {
            AttributionSourceState who = (AttributionSourceState) a[1];
            return packages.checkUid(who.uid, (String) a[0]) == PackageManager.PERMISSION_GRANTED ? IPermissionChecker.PERMISSION_GRANTED : IPermissionChecker.PERMISSION_HARD_DENIED;
        });
        services.get("appwidget").on("getMaxBitmapMemory", a -> 6 * DeviceConfiguration.width * DeviceConfiguration.height);     // as Android: 1.5 screens
        services.get("locale").on("setApplicationLocales", a -> {
            languages = (android.os.LocaleList) a[2];
            return null;
        }).on("getApplicationLocales", a -> languages).on("getSystemLocales", a -> DeviceConfiguration.global().getLocales());
        services.get("mount").on("getVolumeList", a -> new StorageVolume[] {storage()});
        services.get("power").on("isInteractive", a -> true).on("isDisplayInteractive", a -> true).on("isWakeLockLevelSupported", a -> true)
                .on("isWakeLockLevelSupportedWithDisplayId", a -> true).on("isIgnoringBatteryOptimizations", a -> false);
        autofill(services.get("autofill"));
        // This phone has no thermal sensors. WebView refuses to start unless a status listener can be registered.
        services.get("thermalservice").on("getCurrentThermalStatus", a -> 0).on("getCurrentThermalStatusForDevice", a -> 0)
                .on("registerThermalStatusListener", a -> true).on("registerThermalStatusListenerForDevice", a -> true)
                .on("unregisterThermalStatusListener", a -> true)
                .on("registerThermalEventListener", a -> true).on("registerThermalEventListenerWithType", a -> true)
                .on("unregisterThermalEventListener", a -> true)
                .on("getCurrentTemperatures", a -> new android.os.Temperature[0])
                .on("getCurrentTemperaturesWithType", a -> new android.os.Temperature[0])
                .on("getCurrentCoolingDevices", a -> new android.os.CoolingDevice[0])
                .on("getCurrentCoolingDevicesWithType", a -> new android.os.CoolingDevice[0]);
    }

    /** This phone has no autofill service. Calls that wait on a result receiver get an empty answer at once. */
    private static void autofill(Service service) {
        if (service == null) {
            return;
        }
        service.on("addClient", a -> answer((IResultReceiver) a[3], 0, null))
                .on("startSession", a -> answer((IResultReceiver) a[10], 0, null))
                .on("getFillEventHistory", a -> answer((IResultReceiver) a[0], 0, null))
                .on("restoreSession", a -> answer((IResultReceiver) a[3], 0, null))
                .on("isServiceSupported", a -> answer((IResultReceiver) a[1], 0, extra(0)))
                .on("isServiceEnabled", a -> answer((IResultReceiver) a[2], 0, extra(0)))
                .on("getUserData", a -> answer((IResultReceiver) a[0], 0, null))
                .on("getUserDataId", a -> answer((IResultReceiver) a[0], 0, null))
                .on("isFieldClassificationEnabled", a -> answer((IResultReceiver) a[0], 0, extra(0)))
                .on("getAutofillServiceComponentName", a -> answer((IResultReceiver) a[0], 0, null))
                .on("getAvailableFieldClassificationAlgorithms", a -> answer((IResultReceiver) a[0], 0, null))
                .on("getDefaultFieldClassificationAlgorithm", a -> answer((IResultReceiver) a[0], 0, null))
                .on("setAugmentedAutofillWhitelist", a -> answer((IResultReceiver) a[2], 0, null));
    }

    private static Object answer(IResultReceiver receiver, int code, Bundle data) throws RemoteException {
        if (receiver != null) {
            receiver.send(code, data);
        }
        return null;
    }

    private static Bundle extra(int value) {
        Bundle data = new Bundle();
        data.putInt("EXTRA", value);
        return data;
    }

    /** The app's own, if it or the user chose some. The bridge keeps them. */
    private static android.os.LocaleList languages = android.os.LocaleList.getEmptyLocaleList();

    /** What the user would have to turn on in the settings, an app has if its manifest asks for it. */
    private static int mode(int op) {
        String permission = AppOpsManager.opToPermission(op);
        boolean asks = permission != null && InstalledPackages.current().get(AppRunner.app).manifest.getRequestedPermissions().contains(permission);
        if (asks && PermissionDefs.info(permission) != null && PermissionDefs.info(permission).getProtection() == android.content.pm.PermissionInfo.PROTECTION_DANGEROUS) {
            return InstalledPackages.current().check(AppRunner.app, permission) == PackageManager.PERMISSION_GRANTED ? AppOpsManager.MODE_ALLOWED : AppOpsManager.MODE_IGNORED;
        }
        return asks ? AppOpsManager.MODE_ALLOWED : AppOpsManager.opToDefaultMode(op);
    }

    private static StorageVolume storage() {
        File at = new File("/storage/emulated/0");
        return new StorageVolume("emulated;0", at, at, "Internal shared storage", true, false, true, false, false, 0, UserHandle.of(0), StorageManager.UUID_DEFAULT, null,
                Environment.MEDIA_MOUNTED);
    }

    /** The phone has one user, who has unlocked it. */
    private static void user(Service service) {
        UserInfo info = new UserInfo(0, "Owner", null, UserInfo.FLAG_ADMIN | UserInfo.FLAG_PRIMARY | UserInfo.FLAG_MAIN | UserInfo.FLAG_FULL | UserInfo.FLAG_SYSTEM | UserInfo.FLAG_INITIALIZED,
                UserManager.USER_TYPE_FULL_SYSTEM);
        for (String yes : new String[] {"isUserUnlocked", "isUserUnlockingOrUnlocked", "isUserRunning", "isUserForeground", "isUserVisible", "isMainUser", "isAdminUser",
                "isForegroundUserAdmin", "isUserNameSet"}) {
            service.on(yes, a -> a == null || a.length == 0 || a[0].equals(0));
        }
        service.on("isSameProfileGroup", a -> a[0].equals(a[1])).on("isUserOfType", a -> a[0].equals(0) && UserManager.USER_TYPE_FULL_SYSTEM.equals(a[1]))
                .on("getMainUserId", a -> 0).on("getPrimaryUser", a -> new UserInfo(info)).on("getUserInfo", a -> a[0].equals(0) ? new UserInfo(info) : null)
                .on("getUsers", a -> new ArrayList<>(List.of(new UserInfo(info)))).on("getProfiles", a -> new ArrayList<>(List.of(new UserInfo(info))))
                .on("getProfileIds", a -> new int[] {0}).on("getVisibleUsers", a -> new int[] {0}).on("getProfileParentId", a -> a[0]).on("getCredentialOwnerProfile", a -> a[0])
                .on("getUserHandle", a -> a[0].equals(0) ? 0 : -10000).on("getUserSerialNumber", a -> a[0].equals(0) ? 0 : -1).on("getProfileType", a -> "")
                .on("getUserRestrictions", a -> new Bundle()).on("getApplicationRestrictions", a -> new Bundle()).on("getApplicationRestrictionsForUser", a -> new Bundle())
                .on("getUserName", a -> "Owner").on("getUserSwitchability", a -> UserManager.SWITCHABILITY_STATUS_USER_SWITCH_DISALLOWED);
    }
}
