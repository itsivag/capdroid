package dev.apkbox.faults;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/** Null pointers, stack overflows and scripts, before and after WebView and an app's own library take their part of memory faults. */
public class Main extends Activity {
    private static final String SCRIPT = "<script>function f(i){return i%7+1} let s=0; for(let i=0;i<3e4;i++)s+=f(i); document.title='sum '+s</script>";
    private int pages;

    private static String nothing(int k) { return k < 0 ? "a" : null; }
    private static int deep(int n) { return deep(n + 1) + 1; }

    private static void say(String what, boolean ok) { Log.i("FAULTS", (ok ? "ok    " : "FAIL  ") + what); }

    private static void check(String when) {
        int n = 0, all = 20000; // enough of them that it is compiled
        for (int k = 0; k < all; k++) try { nothing(k).length(); } catch (NullPointerException e) { n++; }
        say("null pointers " + when, n == all);
        boolean over = false;
        try { deep(0); } catch (StackOverflowError e) { over = true; }
        say("stack overflow " + when, over);
        boolean[] other = new boolean[1];
        // No overflow there: apksim gives the damaged stack to the next thread, and WebView's scripts would hang.
        Thread thread = new Thread(() -> {
            try { nothing(1).length(); } catch (NullPointerException e) { other[0] = true; }
        });
        thread.start();
        try { thread.join(); } catch (InterruptedException e) { }
        say("a null pointer on another thread " + when, other[0]);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        check("at the start");
        WebView view = new WebView(this);
        view.getSettings().setJavaScriptEnabled(true);
        setContentView(view);
        view.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView it, String url) {
                pages++;
                if (pages > 3) return;
                say("a script, page " + pages + ": " + it.getTitle(), it.getTitle().startsWith("sum 119995"));
                check("after page " + pages);
                if (pages == 1) {
                    System.loadLibrary("late");
                    check("after another library");
                }
                if (pages == 3) Log.i("FAULTS", "end");
                else view.loadDataWithBaseURL("http://a.invalid/" + pages, SCRIPT, "text/html", null, null);
            }
        });
        view.loadDataWithBaseURL("http://a.invalid/", SCRIPT, "text/html", null, null);
    }
}
