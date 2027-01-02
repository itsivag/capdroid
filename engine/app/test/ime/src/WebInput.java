package org.capdroid.test.ime;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.WindowInsets;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.File;
import java.lang.reflect.Method;

/** Exercises the same WebView editor/physical keyboard path used by the real sign-in screen. */
public final class WebInput extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private WebView web;
    private boolean started;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        setContentView(web);
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                if (!started) {
                    started = true;
                    main.postDelayed(WebInput.this::focusField, 1200);
                }
            }
        });
        web.loadDataWithBaseURL("https://fixture.invalid/", "<meta name='viewport' content='width=device-width, initial-scale=1'><input style='position:absolute;left:15px;top:30px;width:85%;height:48px;font-size:20px' type='email' id='editor'>", "text/html", "UTF-8", null);
    }

    private void focusField() {
        try {
            int[] xy = new int[2];
            web.getLocationOnScreen(xy);
            Class<?> dispatcher = Class.forName("capdroid.engine.InputDispatcher");
            Method get = dispatcher.getDeclaredMethod("get"); get.setAccessible(true);
            Object input = get.invoke(null);
            Method pointer = dispatcher.getDeclaredMethod("pointer", int.class, float.class, float.class, float.class, float.class, long.class); pointer.setAccessible(true);
            float x = xy[0] + 120 * getResources().getDisplayMetrics().density;
            float y = xy[1] + 54 * getResources().getDisplayMetrics().density;
            pointer.invoke(input, 0, x, y, 0f, 0f, SystemClock.uptimeMillis());
            pointer.invoke(input, 2, x, y, 0f, 0f, SystemClock.uptimeMillis());
            waitForIme(SystemClock.uptimeMillis() + 12000);
        } catch (Throwable t) { fail(t); }
    }

    private void waitForIme(long deadline) {
        WindowInsets insets = web.getRootWindowInsets();
        if (insets != null && insets.isVisible(WindowInsets.Type.ime())) {
            Log.i("WEBINPUTTEST", "pass keyboard visible");
            main.postDelayed(this::type, 700);
        } else if (SystemClock.uptimeMillis() < deadline) main.postDelayed(() -> waitForIme(deadline), 100);
        else fail(new IllegalStateException("keyboard never appeared"));
    }

    private void type() {
        try {
            Class<?> control = Class.forName("capdroid.engine.Control");
            var constructor = control.getDeclaredConstructor(File.class); constructor.setAccessible(true);
            Object instance = constructor.newInstance(new File(getCacheDir(), "unused"));
            Method type = control.getDeclaredMethod("type", String.class); type.setAccessible(true);
            type.invoke(instance, "capdroid-test");
            main.postDelayed(() -> web.evaluateJavascript("document.getElementById('editor').value", value -> {
                if ("\"capdroid-test\"".equals(value)) Log.i("WEBINPUTTEST", "pass physical text reached WebView");
                else Log.i("WEBINPUTTEST", "FAIL physical text did not reach WebView; result length=" + value.length());
                Log.i("WEBINPUTTEST", "done");
                finish();
            }), 3500);
        } catch (Throwable t) { fail(t); }
    }

    private void fail(Throwable t) {
        Log.e("WEBINPUTTEST", "FAIL fixture", t);
        Log.i("WEBINPUTTEST", "done");
        finish();
    }
}
