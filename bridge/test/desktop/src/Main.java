package dev.apkbox.desk;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;

/** Says in the log what happens to it, and never stops moving. */
public class Main extends Activity {
  static void say(String text) { Log.i("DESK", text); }

  @Override protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    boolean dark = (getResources().getConfiguration().uiMode & 48) == 32;
    int hue = Math.floorMod(getPackageName().hashCode() * 47, 360), back = Color.HSVToColor(new float[] {hue, dark ? 0.6f : 0.25f, dark ? 0.25f : 0.95f});
    getWindow().requestFeature(android.view.Window.FEATURE_NO_TITLE);
    FrameLayout all = new FrameLayout(this);
    View moving = new View(this) {
      final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
      int frames; long since; String rate = "";
      @Override protected void onDraw(Canvas c) {
        c.drawColor(back);
        long now = System.nanoTime();
        frames++;
        if (now - since > 1_000_000_000) { say("frames " + frames); rate = frames + " frames"; frames = 0; since = now; }
        paint.setColor(dark ? Color.WHITE : Color.BLACK);
        paint.setTextSize(44);
        c.drawText(getApplicationInfo().loadLabel(getPackageManager()) + "  " + getWidth() + " × " + getHeight(), 60, 160, paint);
        double t = now / 1e9;
        for (int i = 0; i < 12; i++) {
          paint.setColor(Color.HSVToColor(new float[] {(hue + i * 9) % 360, 0.6f, 0.85f}));
          float x = (float) ((0.5 + 0.42 * Math.sin(t * 0.7 + i * 0.35)) * getWidth()), y = 260 + (getHeight() - 420) * (i + 0.5f) / 12;
          c.drawCircle(x, y, 26, paint);
        }
        invalidate();
      }
      @Override protected void onSizeChanged(int w, int h, int ow, int oh) { say("size " + w + "x" + h); }
    };
    all.addView(moving);
    EditText field = new EditText(this);
    field.setHint("Type here");
    field.addTextChangedListener(new android.text.TextWatcher() {
      public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
      public void onTextChanged(CharSequence s, int a, int b, int c) {}
      public void afterTextChanged(android.text.Editable e) { say("text " + e); act(e.toString()); }
    });
    all.addView(field, new FrameLayout.LayoutParams(-1, 110, Gravity.BOTTOM));
    moving.setOnContextClickListener(v -> { say("context"); return true; });
    moving.setOnClickListener(v -> say("click"));
    moving.setOnTouchListener((v, e) -> { if (e.getActionMasked() != MotionEvent.ACTION_MOVE) say("touch " + e.getActionMasked() + " " + (int) e.getX() + "," + (int) e.getY() + " button " + e.getButtonState()); return false; });
    moving.setOnGenericMotionListener((v, e) -> { say("motion " + e.getActionMasked() + " " + (int) e.getX() + "," + (int) e.getY() + " button " + e.getActionButton()); return false; });
    moving.setOnHoverListener((v, e) -> { say("hover " + e.getActionMasked() + " " + (int) e.getX() + "," + (int) e.getY()); return false; });
    setContentView(all);
    field.requestFocus();
    if (!dark) getWindow().getInsetsController().setSystemBarsAppearance(8, 8); // dark icons in the status bar
    say("create");
  }
  private void act(String word) {
    if (word.equals("pip")) enterPictureInPictureMode(new android.app.PictureInPictureParams.Builder().setAspectRatio(new android.util.Rational(16, 9)).build());
    if (word.equals("note")) {
      android.app.NotificationManager notes = getSystemService(android.app.NotificationManager.class);
      notes.createNotificationChannel(new android.app.NotificationChannel("a", "News", android.app.NotificationManager.IMPORTANCE_LOW));
      for (int i = 1; i <= 2; i++) notes.notify(i, new android.app.Notification.Builder(this, "a").setSmallIcon(android.R.drawable.ic_dialog_email)
          .setContentTitle("Note " + i).setContentText("Something to read").build());
    }
  }
  @Override public void onPictureInPictureModeChanged(boolean small, android.content.res.Configuration now) { say("small " + small); }
  @Override protected void onResume() { super.onResume(); say("resume"); }
  @Override protected void onPause() { super.onPause(); say("pause"); }
  @Override protected void onStop() { super.onStop(); say("stop"); }
  @Override public void onTopResumedActivityChanged(boolean top) { say("top " + top); }
}
