package org.capdroid.test.ime;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.util.Log;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.SurroundingText;
import java.io.File;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** A connection-only editor, like an editor embedded in a browser renderer. */
public final class ConnectionInput extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Editable value = Editable.Factory.getInstance().newEditable("");
    private final HandlerThread renderer = new HandlerThread("editor input thread");
    private Handler rendererHandler;
    private View editor;
    private boolean started;
    private Object originalSession;
    private int originalImeHeight;
    private boolean remainedVisible = true;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        renderer.start();
        rendererHandler = new Handler(renderer.getLooper());
        editor = new Editor(this);
        editor.setFocusableInTouchMode(true);
        setContentView(editor);
        editor.requestFocus();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && !started) {
            started = true;
            main.postDelayed(() -> {
                editor.getWindowInsetsController().show(WindowInsets.Type.ime());
                waitForIme(SystemClock.uptimeMillis() + 8000);
            }, 300);
        }
    }

    private final class Editor extends View {
        Editor(Context context) { super(context); }
        @Override public boolean onCheckIsTextEditor() { return true; }
        @Override public InputConnection onCreateInputConnection(EditorInfo info) {
            info.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS;
            info.initialSelStart = info.initialSelEnd = value.length();
            return new BaseInputConnection(this, true) {
                @Override public Editable getEditable() { return value; }
                @Override public Handler getHandler() { return rendererHandler; }
                // Real browser editors fetch their state from the UI thread.
                @Override public SurroundingText getSurroundingText(int before, int after, int flags) {
                    CountDownLatch ready = new CountDownLatch(1);
                    SurroundingText[] snapshot = new SurroundingText[1];
                    main.post(() -> {
                        snapshot[0] = new SurroundingText(value.toString(), value.length(), value.length(), 0);
                        ready.countDown();
                    });
                    try { ready.await(2, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    return snapshot[0];
                }
                @Override public boolean commitText(CharSequence text, int cursor) {
                    main.post(() -> value.append(text));
                    return true;
                }
            };
        }
        // This editor has no direct key handler. Its real text entry API is InputConnection.
    }

    private void waitForIme(long deadline) {
        WindowInsets insets = editor.getRootWindowInsets();
        if (insets != null && insets.isVisible(WindowInsets.Type.ime())) {
            main.postDelayed(this::focusReport, 400);
        } else if (SystemClock.uptimeMillis() < deadline) main.postDelayed(() -> waitForIme(deadline), 100);
        else fail(new IllegalStateException("keyboard not visible"));
    }

    private Object inputMethods() throws Exception {
        Class<?> cls = Class.forName("capdroid.engine.InputMethods", true, ClassLoader.getSystemClassLoader());
        var get = cls.getDeclaredMethod("get"); get.setAccessible(true);
        return get.invoke(null);
    }

    private Object field(String name) throws Exception {
        Object service = inputMethods();
        var field = service.getClass().getDeclaredField(name); field.setAccessible(true);
        return field.get(service);
    }

    private int height() {
        WindowInsets insets = editor.getRootWindowInsets();
        return insets == null || !insets.isVisible(WindowInsets.Type.ime()) ? 0 : insets.getInsets(WindowInsets.Type.ime()).bottom;
    }

    private void focusReport() {
        try {
            originalSession = field("session");
            originalImeHeight = height();
            // Android sends this focus-only report with deliberately null
            // EditorInfo and connection; it must not finish the served editor.
            Class<?> invoker = Class.forName("android.view.inputmethod.IInputMethodManagerGlobalInvoker");
            for (var call : invoker.getDeclaredMethods()) {
                if (!call.getName().equals("startInputOrWindowGainedFocus")) continue;
                call.setAccessible(true);
                call.invoke(null, 2, field("client"), editor.getWindowToken(), 0, 0, 0,
                        null, null, null, null, getApplicationInfo().targetSdkVersion, 0, null, true);
                break;
            }
            main.postDelayed(() -> {
                try {
                    boolean preserved = originalSession != null && originalSession == field("session")
                            && height() == originalImeHeight && originalImeHeight > 0;
                    Log.i("CONNECTIONTEST", (preserved ? "pass " : "FAIL ") + "focus-only report preserves keyboard and editor");
                    restart(0);
                } catch (Exception e) { fail(e); }
            }, 500);
        } catch (Exception e) { fail(e); }
    }

    private void restart(int round) {
        if (round == 4) {
            try {
                boolean stable = remainedVisible && originalSession == field("session") && height() == originalImeHeight;
                Log.i("CONNECTIONTEST", (stable ? "pass " : "FAIL ") + "editor restarts preserve IME session and geometry");
                type();
            } catch (Exception e) { fail(e); }
            return;
        }
        getSystemService(InputMethodManager.class).restartInput(editor);
        editor.getWindowInsetsController().show(WindowInsets.Type.ime());
        for (int delay = 60; delay <= 240; delay += 60) {
            main.postDelayed(() -> remainedVisible &= height() == originalImeHeight, delay);
        }
        main.postDelayed(() -> restart(round + 1), 300);
    }

    private void type() {
        try {
            ClassLoader loader = ClassLoader.getSystemClassLoader();
            Class<?> inputMethods = Class.forName("capdroid.engine.InputMethods", true, loader);
            var get = inputMethods.getDeclaredMethod("get"); get.setAccessible(true);
            var field = inputMethods.getDeclaredField("connection"); field.setAccessible(true);
            Object connection = field.get(get.invoke(null));
            Class<?> header = Class.forName("com.android.internal.inputmethod.InputConnectionCommandHeader");
            Class<?> future = Class.forName("com.android.internal.infra.AndroidFuture");
            Object result = future.getConstructor().newInstance();
            Class<?> remote = Class.forName("com.android.internal.inputmethod.IRemoteInputConnection");
            remote.getMethod("getSurroundingText", header, int.class, int.class, int.class, future)
                    .invoke(connection, header.getConstructor(int.class).newInstance(0), 32, 32, 0, result);
            // The IME must be able to ask for text on main without waiting for
            // an editor whose answer itself needs main. A null result is the
            // framework's explicit 'unavailable' value, not a fake text value.
            boolean noCircularWait = ((CompletableFuture<?>) result).isDone();
            Log.i("CONNECTIONTEST", (noCircularWait ? "pass " : "FAIL ") + "threaded input query does not block UI");
            Class<?> control = Class.forName("capdroid.engine.Control", true, ClassLoader.getSystemClassLoader());
            var constructor = control.getDeclaredConstructor(File.class); constructor.setAccessible(true);
            Object instance = constructor.newInstance(new File(getCacheDir(), "unused"));
            var type = control.getDeclaredMethod("type", String.class); type.setAccessible(true);
            type.invoke(instance, "capdroid-test");
            main.postDelayed(() -> {
                Log.i("CONNECTIONTEST", ("capdroid-test".contentEquals(value) ? "pass " : "FAIL ") + "host text delivered through input connection");
                finish();
            }, 1000);
        } catch (Throwable t) { fail(t); }
    }

    private void fail(Throwable t) {
        Log.e("CONNECTIONTEST", "FAIL fixture", t);
        finish();
    }

    @Override protected void onDestroy() {
        renderer.quitSafely();
        super.onDestroy();
    }
}
