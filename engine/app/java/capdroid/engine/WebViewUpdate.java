package capdroid.engine;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.webkit.IWebViewUpdateService;
import android.webkit.WebViewFactory;
import android.webkit.WebViewProviderInfo;
import android.webkit.WebViewProviderResponse;

/** The system's WebView provider: the public AOSP package installed beside the apps. */
class WebViewUpdate {
    static final String PACKAGE = "com.android.webview";
    static final long INFO = PackageManager.GET_SIGNATURES | PackageManager.GET_META_DATA | PackageManager.GET_SHARED_LIBRARY_FILES;
    final Service service = new Service(IWebViewUpdateService.class)
            .on("waitForAndGetProvider", a -> answer())
            .on("getCurrentWebViewPackage", a -> current())
            .on("getCurrentWebViewPackageName", a -> current() == null ? null : PACKAGE)
            .on("getValidWebViewPackages", a -> providers())
            .on("getAllWebViewPackages", a -> providers())
            .on("getDefaultWebViewPackage", a -> {
                WebViewProviderInfo[] all = providers();
                return all.length == 0 ? null : all[0];
            })
            .on("changeProviderAndSetting", a -> current() == null ? null : PACKAGE)
            .on("notifyRelroCreationCompleted", a -> null);

    private static PackageInfo current() {
        return InstalledPackages.current().info(PACKAGE, INFO);
    }

    private static WebViewProviderResponse answer() {
        PackageInfo info = current();
        if (info == null || WebViewFactory.getWebViewLibrary(info.applicationInfo) == null) {
            return new WebViewProviderResponse(null, WebViewFactory.LIBLOAD_FAILED_LISTING_WEBVIEW_PACKAGES);
        }
        return new WebViewProviderResponse(info, WebViewFactory.LIBLOAD_SUCCESS);
    }

    private static WebViewProviderInfo[] providers() {
        if (current() == null) {
            return new WebViewProviderInfo[0];
        }
        return new WebViewProviderInfo[] {new WebViewProviderInfo(PACKAGE, "Android WebView", true, false, null)};
    }
}
