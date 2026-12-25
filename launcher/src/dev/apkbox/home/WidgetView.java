package dev.apkbox.home;

import android.appwidget.AppWidgetHostView;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.os.Bundle;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.RemoteViews;
import java.util.List;

/** Shows what an app has sent for its widget. Whatever is wrong with that, the home screen goes on. */
final class WidgetView extends AppWidgetHostView {
  Runnable onHold;
  private boolean broken, own;
  private float downX, downY;
  private final Runnable hold = () -> { if (onHold != null) onHold.run(); };

  WidgetView(Context context) {
    super(context);
    setOutlineProvider(new ViewOutlineProvider() {
      @Override public void getOutline(View v, Outline o) {
        o.setRoundRect(getPaddingLeft(), getPaddingTop(), getWidth() - getPaddingRight(), getHeight() - getPaddingBottom(), 16 * getResources().getDisplayMetrics().density);
      }
    });
  }

  private void guard(String what, Runnable work) {
    if (broken) return;
    try { work.run(); } catch (RuntimeException | StackOverflowError | OutOfMemoryError e) {
      Log.w(HomeActivity.TAG, "a widget cannot " + what, e);
      broken = true;
      post(() -> { // not while the views are being drawn
        removeAllViews();
        try { addView(getErrorView()); } catch (RuntimeException none) { Log.w(HomeActivity.TAG, "nor say so: " + none); }
        broken = false;
      });
    }
  }

  @Override public void updateAppWidget(RemoteViews views) {
    guard("be shown", () -> super.updateAppWidget(views));
    // Android 12 rounds widgets that do not do it themselves.
    View background = findViewById(android.R.id.background);
    own = background != null && background.getClipToOutline();
    setClipToOutline(!own);
  }

  @Override protected void onMeasure(int w, int h) {
    guard("be measured", () -> super.onMeasure(w, h));
    setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h));
  }
  @Override protected void onLayout(boolean changed, int l, int t, int r, int b) { guard("be laid out", () -> super.onLayout(changed, l, t, r, b)); }
  @Override protected void dispatchDraw(Canvas c) {
    int save = c.save();
    guard("be drawn", () -> super.dispatchDraw(c));
    c.restoreToCount(save);
  }

  @Override public boolean dispatchTouchEvent(MotionEvent e) {
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        downX = e.getX();
        downY = e.getY();
        postDelayed(hold, ViewConfiguration.getLongPressTimeout());
        break;
      case MotionEvent.ACTION_MOVE:
        if (Math.hypot(e.getX() - downX, e.getY() - downY) <= ViewConfiguration.get(getContext()).getScaledTouchSlop()) break; // else fall through
      case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL: removeCallbacks(hold);
    }
    guard("be touched", () -> super.dispatchTouchEvent(e));
    return true;
  }

  @Override protected void onDetachedFromWindow() { removeCallbacks(hold); super.onDetachedFromWindow(); }

  /** Whether a list or the like is at this point, which then takes the scrolling. */
  static boolean scrolls(View at, float x, float y) {
    if (at.canScrollVertically(1) || at.canScrollVertically(-1)) return true;
    if (!(at instanceof ViewGroup)) return false;
    ViewGroup group = (ViewGroup) at;
    for (int i = 0; i < group.getChildCount(); i++) {
      View v = group.getChildAt(i);
      if (v.getVisibility() == VISIBLE && x >= v.getLeft() && x < v.getRight() && y >= v.getTop() && y < v.getBottom() && scrolls(v, x - v.getLeft(), y - v.getTop())) return true;
    }
    return false;
  }

  /** Android's own is hardly legible on some wallpapers. */
  @Override protected View getErrorView() {
    boolean night = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    android.widget.TextView words = new android.widget.TextView(getContext());
    words.setText("Can't show this widget");
    words.setTextSize(13);
    words.setGravity(android.view.Gravity.CENTER);
    words.setTextColor(night ? 0xFFE3E3E3 : 0xFF3C4043);
    words.setBackgroundColor(night ? 0xE02B2C2F : 0xE0F1F3F4);
    return words;
  }

  void sized(int width, int height) {
    float d = getResources().getDisplayMetrics().density;
    guard("take its size", () -> updateAppWidgetSize(new Bundle(), List.of(new android.util.SizeF(width / d, height / d))));
  }
}
