package guest;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;

public class Setup extends Activity {
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        int id = getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0);
        Main.say("setup " + id);
        setResult(RESULT_CANCELED);
        Button done = new Button(this);
        done.setText("Done");
        done.setOnClickListener(v -> {
            getSharedPreferences("lines", 0).edit().putString("" + id, "Line").commit();
            new Lines().onUpdate(this, AppWidgetManager.getInstance(this), new int[] {id});
            setResult(RESULT_OK, new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id));
            finish();
        });
        android.widget.FrameLayout all = new android.widget.FrameLayout(this);
        all.addView(done, new android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER));
        setContentView(all);
    }
}
