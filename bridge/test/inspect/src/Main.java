package dev.apkbox.inspected;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

/** Views at known places, for check.py. */
public class Main extends Activity {
  /** Looks like a page's own code: the inspector has to show it as text. */
  static final String EVIL = "<img src=x onerror=\"document.title='run'\">";
  static final String WORSE = "</script><script>document.title='run'</script><!--";

  /** One view that draws two parts and describes them itself, as a Compose screen does. */
  static final class Drawn extends View {
    Drawn(Context context) { super(context); }

    @Override protected void onDraw(Canvas canvas) {
      canvas.save();
      canvas.clipRect(0, 0, getWidth() / 2, getHeight());
      canvas.drawColor(0xFF2255CC);
      canvas.restore();
      canvas.clipRect(getWidth() / 2, 0, getWidth(), getHeight());
      canvas.drawColor(0xFF992299);
    }

    @Override public AccessibilityNodeProvider getAccessibilityNodeProvider() {
      return new AccessibilityNodeProvider() {
        @Override public AccessibilityNodeInfo createAccessibilityNodeInfo(int id) {
          if (id == View.NO_ID) {
            AccessibilityNodeInfo host = AccessibilityNodeInfo.obtain(Drawn.this);
            onInitializeAccessibilityNodeInfo(host);
            host.addChild(Drawn.this, 1);
            host.addChild(Drawn.this, 2);
            return host;
          }
          AccessibilityNodeInfo part = AccessibilityNodeInfo.obtain(Drawn.this, id);
          part.setClassName("android.widget.Button");
          part.setText(id == 1 ? "Left part" : "Right part");
          part.setClickable(true);
          part.setEnabled(true);
          part.setVisibleToUser(true);
          int[] at = new int[2];
          getLocationOnScreen(at);
          int left = at[0] + (id - 1) * getWidth() / 2;
          part.setBoundsInScreen(new Rect(left, at[1], left + getWidth() / 2, at[1] + getHeight()));
          return part;
        }
      };
    }
  }

  @Override protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    setContentView(R.layout.main);
    TextView evil = findViewById(R.id.evil);
    evil.setText(EVIL);
    evil.setContentDescription(WORSE);
    evil.setTag(WORSE);
    LinearLayout rows = findViewById(R.id.rows);
    float dp = getResources().getDisplayMetrics().density;
    FrameLayout.LayoutParams place = new FrameLayout.LayoutParams((int) (200 * dp), (int) (60 * dp));
    place.setMargins((int) (16 * dp), (int) (400 * dp), 0, 0);
    Drawn drawn = new Drawn(this);
    drawn.setId(R.id.drawn);
    ((FrameLayout) findViewById(R.id.root)).addView(drawn, place);
    for (int i = 1; i <= 20; i++) {
      TextView row = new TextView(this);
      row.setText("Row " + i);
      rows.addView(row, LinearLayout.LayoutParams.MATCH_PARENT, (int) (32 * dp));
    }
    ScrollView scroll = findViewById(R.id.scroll);
    scroll.post(() -> scroll.scrollTo(0, (int) (80 * dp)));
    findViewById(R.id.dialog).setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("A dialog").setMessage("In a window of its own").setPositiveButton("Close", null).show());
    findViewById(R.id.popup).setOnClickListener(v -> {
      TextView text = new TextView(this);
      text.setText("In a popup");
      text.setPadding(32, 32, 32, 32);
      PopupWindow popup = new PopupWindow(text, (int) (160 * dp), (int) (64 * dp), true);
      popup.setBackgroundDrawable(new ColorDrawable(0xFFFFEE88));
      popup.showAsDropDown(v);
    });
  }
}
