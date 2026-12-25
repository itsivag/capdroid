package dev.apkbox.bridge;

import android.os.Handler;
import android.os.Message;
import android.system.ErrnoException;
import android.system.Os;
import android.webkit.WebView;
import java.io.File;

/**
 * Certificates of authorities that the user added to the phone.
 *
 * Android has two lists: the built-in one, which every app trusts, and the user's, which an app trusts only if its
 * network security configuration says so. The user's is in the folder APKBOX_CERTS. The phone's browser trusts both, as
 * Chrome does on Android, whatever its configuration says: for it, APKBOX_ALL_CERTS is a folder to put them together in.
 * It also gets the phone's own authority, from the folder APKBOX_OWN_CERT, and connects through the relay on this port of the Mac,
 * which signs with it what the network has re-signed (relay.py).
 */
final class Certs {
    private Certs() {}

    private static final String PAGE = "http://relay.apkbox.invalid/";  // no such name can exist, so only the relay answers
    private static final int EXECUTE_TRANSACTION = 159;                 // ActivityThread.H
    private static volatile android.net.ProxyInfo proxy;
    private static java.util.List<Message> held;    // what the main thread has to do for activities, once the browser may start
    private static WebView warming;
    private static boolean ready;

    private static final String CONFIG = "android.security.net.config.";

    /** Before the app's code runs, as Android remembers what it has read. */
    static void install() throws ErrnoException {
        String added = System.getenv("APKBOX_CERTS"), all = System.getenv("APKBOX_ALL_CERTS");
        if (added != null) use("UserCertificateSource", new File(added));
        if (all == null) return;
        Object source = Hidden.run(Hidden.type(CONFIG + "SystemCertificateSource"), "getInstance");
        File together = new File(all);
        together.mkdirs();
        for (File old : list(together)) old.delete();
        for (File from : new File[] {(File) Hidden.get(Hidden.type(CONFIG + "DirectoryCertificateSource"), "mDir", source), added == null ? null : new File(added),
                System.getenv("APKBOX_OWN_CERT") == null ? null : new File(System.getenv("APKBOX_OWN_CERT"))}) {
            for (File file : list(from)) {
                // HASH.NUMBER. Android looks for number 0, 1, 2… and stops at the first gap.
                String hash = file.getName().split("\\.")[0];
                int number = 0;
                while (new File(together, hash + "." + number).exists()) number++;
                Os.symlink(file.getPath(), new File(together, hash + "." + number).getPath());
            }
        }
        use("SystemCertificateSource", together);
        String relay = System.getenv("APKBOX_RELAY");
        if (relay == null) return;
        // Android asks for the network's proxy when the app starts, and tells WebView and Java. It may have asked already.
        proxy = android.net.ProxyInfo.buildDirectProxy("127.0.0.1", Integer.parseInt(relay), java.util.Arrays.asList("localhost", "127.0.0.1"));
        Hooks.service("connectivity", "android.net.IConnectivityManager", (method, args) -> method.getName().equals("getProxyForNetwork") ? proxy : null);
        Hidden.call(android.net.Proxy.class, "setHttpProxyConfiguration", null, new Class<?>[] {android.net.ProxyInfo.class}, proxy);
    }

    /**
     * WebView uses the proxy only a moment after it has started, and loads its first pages without. So the first activity waits until
     * a page has arrived that the relay itself answers, or for three seconds. Called before the activity is sent to the main thread.
     */
    static void beforeFirstActivity() {
        if (proxy == null || held != null) return;
        held = new java.util.ArrayList<>();
        Handler activities = (Handler) Hidden.get(Hidden.thread, "mH", Hidden.process());
        Hidden.set(Handler.class, "mCallback", activities, (Handler.Callback) message -> {
            if (ready || message.what != EXECUTE_TRANSACTION) return false;
            held.add(Message.obtain(message));
            return true;
        });
        Handler main = new Handler(android.os.Looper.getMainLooper());
        main.post(() -> {
            try {
                WebView view = new WebView(Hidden.app());
                view.setWebViewClient(new android.webkit.WebViewClient() {
                    @Override public void onPageFinished(WebView view, String url) {
                        if (ready) return;
                        if ("apkbox".equals(view.getTitle())) go(activities);
                        else main.postDelayed(() -> { if (!ready) view.loadUrl(PAGE); }, 20);
                    }
                });
                warming = view;
                view.loadUrl(PAGE);
            } catch (RuntimeException | LinkageError e) {
                Bridge.log("WebView does not start", e);
                go(activities);
            }
        });
        main.postDelayed(() -> go(activities), 3000);
    }

    private static void go(Handler activities) {
        if (ready) return;
        ready = true;
        for (int i = held.size() - 1; i >= 0; i--) activities.sendMessageAtFrontOfQueue(held.get(i));
        held.clear();
        WebView done = warming;
        warming = null;
        if (done != null) activities.post(done::destroy);
    }

    private static void use(String name, File folder) {
        Object source = Hidden.run(Hidden.type(CONFIG + name), "getInstance");
        Hidden.set(Hidden.type(CONFIG + "DirectoryCertificateSource"), "mDir", source, folder);
    }

    private static File[] list(File folder) {
        File[] files = folder == null ? null : folder.listFiles();
        if (files == null) return new File[0];
        java.util.Arrays.sort(files);
        return files;
    }
}
