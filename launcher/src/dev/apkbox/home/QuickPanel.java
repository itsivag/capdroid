package dev.apkbox.home;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** Tiles and the volume. Moves between one row of tiles and the full panel, or a list of screen sizes. */
final class QuickPanel extends ViewGroup {
  private final Launcher launcher;
  private final Look look;
  private final Quick quick;
  private final Memory memory;
  private final List<Tile> tiles = new ArrayList<>();
  private Tile dark, size;
  private final Volume volume;
  private final LinearLayout list, sizes;
  private final ScrollView sizesScroll;
  private String made = "", listed = "";
  private float at, listAt; // 0 to 1
  private ValueAnimator listMoves;
  private int most = Integer.MAX_VALUE;

  QuickPanel(Context context, Launcher launcher, Look look, Quick quick, Memory memory) {
    super(context);
    this.launcher = launcher;
    this.look = look;
    this.quick = quick;
    this.memory = memory;
    listAt = memory.sizes ? 1 : 0;
    volume = new Volume(context);
    addView(volume);

    list = new LinearLayout(context);
    list.setOrientation(LinearLayout.VERTICAL);
    list.setBackground(look.round(look.container, 24));
    TextView title = look.text(context, 15, look.onSurface, Look.MEDIUM);
    title.setText("Choose a screen size");
    title.setGravity(Gravity.CENTER_VERTICAL);
    title.setPadding(look.dp(14), 0, look.dp(16), 0);
    title.setCompoundDrawablesRelativeWithIntrinsicBounds(new Glyph(Glyph.BACK, look.onVariant, look.dp(22)), null, null, null);
    title.setCompoundDrawablePadding(look.dp(12));
    title.setBackground(launcher.pressable(null, 24));
    title.setOnClickListener(v -> showSizes(false));
    list.addView(title, new LinearLayout.LayoutParams(-1, look.dp(48)));
    sizes = new LinearLayout(context);
    sizes.setOrientation(LinearLayout.VERTICAL);
    sizes.setPadding(0, 0, 0, look.dp(8));
    sizesScroll = new ScrollView(context);
    sizesScroll.setVerticalScrollBarEnabled(false);
    sizesScroll.setFocusable(false);
    sizesScroll.addView(sizes);
    list.addView(sizesScroll, new LinearLayout.LayoutParams(-1, -2));
    addView(list);
    bind();
  }

  /** Show what the settings are now. */
  void bind() {
    boolean hasSizes = quick.hasSizes();
    String wanted = quick.dark.exists() + " " + quick.rotate + " " + hasSizes + " " + quick.volume.exists();
    if (!wanted.equals(made)) {
      made = wanted;
      for (Tile t : tiles) removeView(t);
      tiles.clear();
      dark = size = null;
      if (quick.dark.exists()) tiles.add(dark = new Tile(Glyph.MOON, "Dark theme", this::toggleDark));
      if (quick.rotate) tiles.add(new Tile(Glyph.TURN, "Rotate", () -> launcher.request("ROTATE", "now", "-")));
      if (hasSizes) tiles.add(size = new Tile(Glyph.SCREENS, "Screen size", () -> showSizes(true)));
      for (Tile t : tiles) addView(t);
      if (!hasSizes) { memory.sizes = false; listAt = 0; }
      requestLayout();
    }
    if (dark != null) dark.set(quick.dark.value() == 1, quick.dark.value() == 1 ? "On" : "Off");
    int chosen = quick.size.value();
    if (size != null) size.set(false, chosen < quick.sizes.size() ? quick.sizes.get(chosen) : "");
    String rows = chosen + " " + quick.sizes;
    if (hasSizes && !rows.equals(listed)) {
      listed = rows;
      sizes.removeAllViews();
      for (int i = 0; i < quick.sizes.size(); i++) sizes.addView(row(i, i == chosen), new LinearLayout.LayoutParams(-1, look.dp(48)));
    }
    volume.show();
  }

  private void toggleDark() {
    int now = 1 - quick.dark.value();
    quick.dark.want(now);
    launcher.request("SET_DARK", now == 1 ? "on" : "off", "-");
    launcher.quickChanged();
  }

  private View row(int i, boolean chosen) {
    TextView row = look.text(getContext(), 15, chosen ? look.primary : look.onSurface, chosen ? Look.MEDIUM : Look.REGULAR);
    row.setText(quick.sizes.get(i));
    row.setSingleLine();
    row.setEllipsize(TextUtils.TruncateAt.END);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(look.dp(48), 0, look.dp(18), 0);
    row.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, chosen ? new Glyph(Glyph.CHECK, look.primary, look.dp(20)) : null, null);
    row.setBackground(launcher.pressable(null, 12));
    row.setStateDescription(chosen ? "Selected" : null);
    row.setOnClickListener(v -> {
      showSizes(false);
      if (i == quick.size.value()) return;
      quick.size.want(i);
      launcher.request("SET_SIZE", String.valueOf(i), "-");
      launcher.quickChanged();
    });
    return row;
  }

  void showSizes(boolean show) {
    if (memory.sizes == show) return;
    memory.sizes = show;
    if (listMoves != null) listMoves.cancel();
    listMoves = ValueAnimator.ofFloat(listAt, show ? 1 : 0).setDuration(260);
    listMoves.setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0, 0, 1));
    listMoves.addUpdateListener(a -> { listAt = (float) a.getAnimatedValue(); requestLayout(); });
    listMoves.start();
  }

  /** Without an animation, when the tray has closed. */
  void reset() {
    if (listMoves != null) listMoves.cancel();
    memory.sizes = false;
    listAt = 0;
    requestLayout();
  }

  /** From one row (0) to the full panel (1). */
  void to(float p) { if (at != p) { at = p; requestLayout(); } }
  void setMost(int height) { most = height; }

  /** Whether the list of sizes itself would scroll that way (-1 up, 1 down) for a finger here, in this view. */
  boolean scrollsAt(float y, int direction) { return memory.sizes && y > look.dp(48) && y < getHeight() && sizesScroll.canScrollVertically(direction); }

  /** Whether the full panel shows anything that the row does not. */
  boolean hasMore() { return quick.volume.exists() || tiles.size() > 2; }

  /** How much the full panel is higher than the row. */
  int growth(int width) { return Math.round(fullHeight() - rowHeight()); }

  private float rowHeight() { return tiles.isEmpty() ? 0 : look.dp(56); }
  private float volumeHeight() { return quick.volume.exists() ? look.dp(48) : 0; }
  private float fullHeight() {
    int rows = (tiles.size() + 1) / 2;
    float v = volumeHeight();
    return v + (v > 0 && rows > 0 ? look.dp(12) : 0) + rows * look.dp(62) + Math.max(0, rows - 1) * look.dp(8);
  }

  private static float mix(float a, float b, float t) { return a + (b - a) * t; }
  private static float clamp(float f) { return Math.max(0, Math.min(1, f)); }

  private RectF place(int i, float width) {
    float gap = look.dp(8), n = tiles.size(), w = (width - (n - 1) * gap) / n, half = (width - gap) / 2;
    boolean alone = i == n - 1 && i % 2 == 0;
    float top = volumeHeight() > 0 ? volumeHeight() + look.dp(12) : 0, y = top + i / 2 * (look.dp(62) + gap);
    RectF small = new RectF(i * (w + gap), 0, i * (w + gap) + w, look.dp(56)), large = new RectF(i % 2 * (half + gap), y, alone ? width : i % 2 * (half + gap) + half, y + look.dp(62));
    return new RectF(mix(small.left, large.left, at), mix(small.top, large.top, at), mix(small.right, large.right, at), mix(small.bottom, large.bottom, at));
  }

  private static void measure(View v, float w, float h) {
    v.measure(MeasureSpec.makeMeasureSpec(Math.round(w), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(Math.round(h), MeasureSpec.EXACTLY));
  }
  private static void fade(View v, float alpha) { v.setAlpha(alpha); v.setVisibility(alpha > 0 ? VISIBLE : INVISIBLE); }

  @Override protected void onMeasure(int widthSpec, int heightSpec) {
    int w = MeasureSpec.getSize(widthSpec);
    for (int i = 0; i < tiles.size(); i++) {
      RectF r = place(i, w);
      measure(tiles.get(i), r.width(), r.height());
      fade(tiles.get(i), 1 - clamp(listAt * 2));
    }
    measure(volume, w, look.dp(48));
    fade(volume, quick.volume.exists() ? clamp((at - 0.35f) / 0.5f) * (1 - clamp(listAt * 2)) : 0);
    list.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(most, MeasureSpec.AT_MOST));
    fade(list, clamp(listAt * 2 - 1));
    setMeasuredDimension(w, Math.round(mix(mix(rowHeight(), fullHeight(), at), list.getMeasuredHeight(), listAt)));
  }

  @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
    for (int i = 0; i < tiles.size(); i++) {
      RectF at = place(i, r - l);
      Tile v = tiles.get(i);
      v.layout(Math.round(at.left), Math.round(at.top), Math.round(at.left) + v.getMeasuredWidth(), Math.round(at.top) + v.getMeasuredHeight());
    }
    volume.layout(0, 0, volume.getMeasuredWidth(), volume.getMeasuredHeight());
    list.layout(0, 0, list.getMeasuredWidth(), list.getMeasuredHeight());
  }

  private final class Tile extends LinearLayout {
    private final ImageView icon;
    private final TextView name, state;
    private final String glyph;
    private Boolean on;

    Tile(String glyph, String label, Runnable action) {
      super(QuickPanel.this.getContext());
      this.glyph = glyph;
      setGravity(Gravity.CENTER_VERTICAL);
      setPadding(look.dp(12), 0, look.dp(6), 0);
      icon = new ImageView(getContext());
      addView(icon);
      LinearLayout words = new LinearLayout(getContext());
      words.setOrientation(VERTICAL);
      name = look.text(getContext(), 13, 0, Look.MEDIUM);
      state = look.text(getContext(), 12, 0, Look.REGULAR);
      for (TextView t : new TextView[] {name, state}) { t.setSingleLine(); t.setEllipsize(TextUtils.TruncateAt.END); words.addView(t); }
      name.setText(label);
      LayoutParams at = new LayoutParams(0, -2, 1);
      at.leftMargin = look.dp(8);
      addView(words, at);
      setFocusable(true);
      setOnClickListener(v -> action.run());
      set(false, "");
    }

    void set(boolean on, String now) {
      if (!now.contentEquals(state.getText())) state.setText(now);
      state.setVisibility(now.isEmpty() ? GONE : VISIBLE);
      if (this.on != null && this.on == on) return;
      this.on = on;
      int text = on ? look.onPrimary : look.onSurface;
      name.setTextColor(text);
      state.setTextColor(on ? Look.alpha(text, 0.85f) : look.onVariant);
      icon.setImageDrawable(new Glyph(glyph, text, look.dp(20)));
      setBackground(launcher.pressable(look.round(on ? look.primary : look.container, on ? 18 : 28), on ? 18 : 28));
    }
  }

  /** A thick slider with the speaker inside its left end. */
  private final class Volume extends FrameLayout {
    private static final int LEFT = 46, RIGHT = 18; // dp at the ends: the filled part always covers the speaker
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private final ImageView speaker;
    private int shown = -1;
    private long sentAt;
    private float downX;
    private boolean unsent;
    private final Runnable send = this::send;

    Volume(Context context) {
      super(context);
      setWillNotDraw(false);
      setContentDescription("Volume");
      speaker = new ImageView(context);
      speaker.setPadding(look.dp(13), look.dp(13), look.dp(13), look.dp(13));
      speaker.setOnClickListener(v -> {
        int now = quick.volume.value();
        if (now > 0) quick.loud = now;
        choose(now > 0 ? 0 : Math.max(1, quick.loud));
        send();
      });
      addView(speaker, new LayoutParams(look.dp(48), look.dp(48)));
    }

    void show() {
      int now = quick.volume.value();
      if (now == shown || now < 0) return;
      shown = now;
      speaker.setImageDrawable(new Glyph(now == 0 ? Glyph.MUTED : Glyph.SPEAKER, now == 0 ? look.onVariant : look.onPrimary, look.dp(22)));
      speaker.setContentDescription(now == 0 ? "Unmute" : "Mute");
      setStateDescription(now + "%");
      invalidate();
    }

    private void choose(int value) {
      if (value == quick.volume.value()) return;
      unsent = true;
      quick.volume.want(value);
      show();
      launcher.quickChanged();
    }

    /** At most ten times a second; the last value always gets there. */
    private void send() {
      removeCallbacks(send);
      long now = android.os.SystemClock.uptimeMillis();
      if (now - sentAt < 100) { postDelayed(send, 100 - (now - sentAt)); return; }
      if (!unsent) return;
      unsent = false;
      sentAt = now;
      launcher.request("SET_VOLUME", String.valueOf(shown), "-");
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
      if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
        downX = e.getX();
        getParent().requestDisallowInterceptTouchEvent(true);
      }
      return e.getActionMasked() == MotionEvent.ACTION_MOVE && Math.abs(e.getX() - downX) > ViewConfiguration.get(getContext()).getScaledTouchSlop();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
      int action = e.getActionMasked();
      if (action == MotionEvent.ACTION_CANCEL) return true;
      int value = Math.round(100 * clamp((e.getX() - look.dp(LEFT)) / (getWidth() - look.dp(LEFT + RIGHT))));
      choose(value);
      if (value > 0) quick.loud = value;
      send();
      return true;
    }

    @Override protected void onDraw(Canvas c) {
      float w = getWidth(), h = getHeight(), x = look.dp(LEFT) + (w - look.dp(LEFT + RIGHT)) * Math.max(0, shown) / 100f;
      float gap = look.dp(5), bar = look.dp(2), top = look.dp(4);
      paint.setColor(look.secondary);
      box.set(x + bar + gap, top, w, h - top);
      if (shown == 0) box.left = 0;
      if (box.width() > 0) round(c, box, shown == 0 ? look.dp(20) : look.dp(5), look.dp(20));
      if (shown <= 0) return;
      paint.setColor(look.primary);
      box.set(0, top, x - bar - gap, h - top);
      round(c, box, look.dp(20), look.dp(5));
      box.set(x - bar, 0, x + bar, h);
      c.drawRoundRect(box, bar, bar, paint);
    }

    private final android.graphics.Path path = new android.graphics.Path();
    private void round(Canvas c, RectF r, float left, float right) {
      path.rewind();
      path.addRoundRect(r, new float[] {left, left, right, right, right, right, left, left}, android.graphics.Path.Direction.CW);
      c.drawPath(path, paint);
    }
  }
}
