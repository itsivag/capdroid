package org.capdroid.test.ime;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;

public class Main extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private EditText editor;
    private Button plain;
    private boolean started;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        editor = new EditText(this);
        editor.setHint("Synthetic input");
        plain = new Button(this);
        plain.setText("Non-editor");
        plain.setFocusableInTouchMode(true);
        root.addView(editor);
        root.addView(plain);
        setContentView(root);
        plain.requestFocus();
    }
    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && !started) {
            started = true;
            main.postDelayed(() -> {
                editor.requestFocus();
                main.postDelayed(() -> {
                    editor.getWindowInsetsController().show(WindowInsets.Type.ime());
                    waitFor("keyboard shown", true, () -> {
                        plain.requestFocus();
                        waitFor("keyboard hidden after editor loses focus", false, () -> {
                            editor.requestFocus();
                            editor.getWindowInsetsController().show(WindowInsets.Type.ime());
                            plain.requestFocus();
                            // Give a stale asynchronous bind/session reply time to arrive.
                            main.postDelayed(() -> waitFor("dismissed editor did not reopen keyboard", false, () -> {
                            editor.requestFocus();
                            main.postDelayed(() -> {
                                editor.getWindowInsetsController().show(WindowInsets.Type.ime());
                                waitFor("keyboard reopened", true, () -> startActivity(new Intent(this, NoEditor.class)));
                            }, 300);
                            }), 1500);
                        });
                    });
                }, 500);
            }, 500);
        }
    }
    private void waitFor(String label, boolean expected, Runnable next) {
        long end = SystemClock.uptimeMillis() + 7500;
        main.post(new Runnable() {
            public void run() {
                WindowInsets insets = editor.getRootWindowInsets();
                boolean visible = insets != null && insets.isVisible(WindowInsets.Type.ime());
                if (visible == expected) {
                    Log.i("IMETEST", "pass " + label);
                    next.run();
                } else if (SystemClock.uptimeMillis() < end) main.postDelayed(this, 100);
                else { Log.i("IMETEST", "FAIL " + label); Log.i("IMETEST", "done"); finish(); }
            }
        });
    }
}
