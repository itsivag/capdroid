package dev.apkbox.demo;
import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.widget.*;
public class MainActivity extends Activity {
  int n = 0;
  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setPadding(48, 300, 48, 48);
    TextView t = new TextView(this); t.setText("Count: 0"); t.setTextSize(28);
    Button add = new Button(this); add.setText("Add one"); add.setAllCaps(false);
    add.setOnClickListener(v -> { n++; t.setText("Count: " + n); Log.i("ApkboxDemo", "count=" + n); });
    Button crash = new Button(this); crash.setText("Crash now"); crash.setAllCaps(false);
    crash.setOnClickListener(v -> { throw new IllegalStateException("demo crash"); });
    l.addView(t); l.addView(add); l.addView(crash); setContentView(l);
    Log.i("ApkboxDemo", "created");
    if (getIntent().getBooleanExtra("crash", false)) throw new IllegalStateException("crash on start");
  }
}
