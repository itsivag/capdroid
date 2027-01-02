package org.capdroid.test.ime;
import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.view.WindowInsets;
import android.widget.TextView;
public class NoEditor extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        TextView view = new TextView(this);
        view.setText("No keyboard here");
        setContentView(view);
        view.postDelayed(() -> {
            WindowInsets insets = view.getRootWindowInsets();
            boolean hidden = insets != null && !insets.isVisible(WindowInsets.Type.ime());
            Log.i("IMETEST", (hidden ? "pass " : "FAIL ") + "new non-editor activity has no keyboard");
            Log.i("IMETEST", "done");
            finish();
        }, 2500);
    }
}
