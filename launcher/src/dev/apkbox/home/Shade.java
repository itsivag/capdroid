package dev.apkbox.home;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;

/** The tray: quick settings and notifications. Launcher moves it; this class shows them and handles touches on them. */
final class Shade extends FrameLayout {
  private static final long HOLD = 2000; // how long a dismissed notification stays away if apkbox still lists it
  private static final long SENT = 3000; // how long a sent reply is shown
  private static final int SIDE = 12; // dp beside the cards
  private static final PathInterpolator EASE = new PathInterpolator(0.2f, 0, 0, 1);

  private final Launcher launcher;
  private final Look look;
  private final Quick quick;
  private final Memory memory;
  private final Backing backing;
  private final Content content;
  private final LinearLayout header, cards;
  private final TextView time, date, none, silent, clear;
  private final ImageView more;
  private final QuickPanel panel;
  private final ScrollView scroll;
  private List<App.Note> notes = new ArrayList<>();
  private final Map<String, Row> rows = new HashMap<>(); // on screen, by notification or group
  private float progress;
  private boolean tall;     // the chevron points up
  private int busy;         // animations or touches during which the cards must not be replaced
  private boolean stale;    // they should be replaced afterwards
  private int width, range;

  Shade(Context context, Launcher launcher, Look look, Quick quick, Memory memory) {
    super(context);
    this.launcher = launcher;
    this.look = look;
    this.quick = quick;
    this.memory = memory;
    setVisibility(INVISIBLE);
    setAccessibilityPaneTitle("Notifications");
    setOnClickListener(v -> { if (launcher.isTap()) launcher.closeShade(); });
    backing = new Backing(context);
    addView(backing, new LayoutParams(-1, -1));
    header = new LinearLayout(context);
    header.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout clock = new LinearLayout(context);
    clock.setBaselineAligned(true);
    time = look.text(context, 40, look.onSurface, Look.REGULAR);
    time.setIncludeFontPadding(false);
    date = look.text(context, 16, look.onSurface, Look.MEDIUM);
    date.setPadding(look.dp(12), 0, 0, 0);
    date.setSingleLine();
    clock.addView(time);
    clock.addView(date);
    header.addView(clock, new LinearLayout.LayoutParams(0, -2, 1));
    more = new ImageView(context);
    more.setPadding(look.dp(7), look.dp(7), look.dp(7), look.dp(7));
    more.setBackground(launcher.pressable(look.round(look.container, 17), 17));
    more.setOnClickListener(v -> launcher.settleQuick(memory.quickAt < 0.5f ? 1 : 0, 0));
    header.addView(more, new LinearLayout.LayoutParams(look.dp(34), look.dp(34)));
    panel = new QuickPanel(context, launcher, look, quick, memory);
    panel.setClickable(true); // a touch between the tiles is not one beside the tray
    scroll = new ScrollView(context);
    scroll.setVerticalScrollBarEnabled(false);
    scroll.setFocusable(false);
    scroll.setClipToPadding(false);
    scroll.setVerticalFadingEdgeEnabled(true); // a soft end where the cards are cut off
    scroll.setFadingEdgeLength(look.dp(36));
    // Room beside the cards, so that they are not cut off when swiped sideways.
    scroll.setPadding(look.dp(SIDE), 0, look.dp(SIDE), 0);
    scroll.setClipChildren(false);
    cards = new LinearLayout(context);
    cards.setOrientation(LinearLayout.VERTICAL);
    cards.setClipChildren(false);
    scroll.addView(cards);
    silent = look.text(context, 14, look.onSurface, Look.MEDIUM);
    silent.setText("Silent");
    silent.setPadding(look.dp(16), look.dp(6), 0, look.dp(8));
    clear = look.text(context, 14, look.onSecondary, Look.MEDIUM);
    clear.setText("Clear all");
    clear.setGravity(Gravity.CENTER);
    clear.setPadding(look.dp(20), 0, look.dp(20), 0);
    clear.setBackground(launcher.pressable(look.round(look.secondary, 20), 20));
    clear.setOnClickListener(v -> clearAll());
    LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-2, look.dp(40));
    at.gravity = Gravity.RIGHT;
    at.setMargins(0, look.dp(8), 0, look.dp(16));
    clear.setLayoutParams(at);
    none = look.text(context, 16, look.onVariant, Look.MEDIUM);
    none.setText("No notifications");
    none.setGravity(Gravity.CENTER);
    none.setCompoundDrawablesWithIntrinsicBounds(null, new Glyph(Glyph.BELL, look.onVariant, look.dp(32)), null, null);
    none.setCompoundDrawablePadding(look.dp(12));
    content = new Content(context);
    for (View v : new View[] {header, panel, scroll, none}) content.addView(v);
    addView(content);
    quickChanged();
  }

  static final int CORNER = 28;
  private boolean desk;

  /** On the desktop: a panel above the taskbar, near what opens it. */
  private void beTheDesks(int w, int h, Insets bars) {
    desk = true;
    LayoutParams at = new LayoutParams(look.dp(400), Math.min(look.dp(notes.isEmpty() ? 480 : 660), h - bars.bottom - look.dp(24)), Gravity.BOTTOM | Gravity.RIGHT);
    at.rightMargin = look.dp(12);
    at.bottomMargin = bars.bottom + look.dp(12);
    content.setLayoutParams(at);
    content.setBackground(look.round(look.night ? look.surface : look.high, CORNER));
    content.setClickable(true);
    range = 0;
    memory.quickAt = 1;
    content.divide(at.width);
    quickTo(1);
    refresh();
    to(progress);
  }

  android.graphics.Rect place() {
    LayoutParams at = (LayoutParams) content.getLayoutParams();
    int right = getWidth() - at.rightMargin, bottom = getHeight() - at.bottomMargin;
    return new android.graphics.Rect(right - at.width, bottom - at.height, right, bottom);
  }

  void arrange(int w, int h, Insets bars, boolean desk) {
    if (desk) { beTheDesks(w, h, bars); return; }
    if (this.desk) { content.setBackground(null); content.setClickable(false); memory.quickAt = 0; }
    this.desk = false;
    LayoutParams at = new LayoutParams(w - bars.left - bars.right, h - bars.top - bars.bottom, Gravity.TOP | Gravity.LEFT);
    at.leftMargin = bars.left;
    at.topMargin = bars.top;
    range = Math.round((h - bars.top) * 0.55f);
    content.setLayoutParams(at);
    content.divide(at.width);
    refresh();
    to(progress);
  }

  Drawable pressable(Drawable content, float radius) { return launcher.pressable(content, radius); }

  /** How far a finger moves to open it fully. */
  int range() { return Math.max(1, range); }
  boolean isOpen() { return progress > 0; }

  private boolean inList(float x, float y) {
    x -= content.getLeft();
    y -= content.getTop();
    return scroll.getVisibility() == VISIBLE && x >= scroll.getLeft() && x < scroll.getRight() && y >= scroll.getTop() && y < scroll.getBottom();
  }
  boolean atEnd() { return !scroll.canScrollVertically(1); }
  boolean atTop() { return !scroll.canScrollVertically(-1); }
  /** Whether a drag up from here (in the launcher) moves the tray rather than the list. */
  boolean closesFrom(float x, float y) { return !inList(x, y) || atEnd(); }
  /** Whether a drag down from here opens the full panel rather than scrolling the list. */
  boolean growsFrom(float x, float y) { return !inList(x, y) || atTop(); }
  boolean sizesScroll(float x, float y, int direction) {
    x -= content.getLeft() + panel.getLeft();
    return x >= 0 && x < panel.getWidth() && panel.scrollsAt(y - content.getTop() - panel.getTop(), direction);
  }

  void to(float p) {
    progress = p;
    setVisibility(p > 0 || backing.picture != null ? VISIBLE : INVISIBLE);
    content.setTranslationY(-(1 - p) * range);
    content.setAlpha(Math.min(1, p * 1.5f));
    content.setVisibility(p > 0 ? VISIBLE : INVISIBLE);
    backing.invalidate();
  }

  /** What is behind the tray: a picture of an open app, drawn sharp when the tray is closed, or null for the home screen. */
  void setBackdrop(Bitmap picture) { backing.picture = picture; backing.blurred = null; to(progress); }
  void setBlur(Bitmap blurred) { backing.blurred = blurred; backing.invalidate(); }

  /** Forget what was opened, once the tray has closed. */
  void reset() {
    scroll.scrollTo(0, 0);
    memory.open.clear();
    memory.sent.clear();
    stopReply();
    panel.reset();
    quickTo(desk ? 1 : 0);
    refresh();
  }

  /** Keep what the next set of views needs to look the same. */
  void remember() { memory.scrolled = scroll.getScrollY(); }
  void restore() {
    quickTo(memory.quickAt);
    refresh();
    int to = memory.scrolled;
    scroll.post(() -> scroll.scrollTo(0, to));
    postDelayed(() -> { launcher.notesChanged(); refresh(); }, HOLD + 50); // the views before this one had such plans too
    postDelayed(this::refresh, SENT);
  }

  void tick() {
    Date now = new Date();
    String clock = DateFormat.getTimeFormat(getContext()).format(now);
    if (clock.contentEquals(time.getText())) return;
    time.setText(clock);
    date.setText(DateFormat.format(DateFormat.getBestDateTimePattern(getResources().getConfiguration().getLocales().get(0), "EEEMMMd"), now));
    refresh(); // "5m" becomes "6m"
  }

  // --- quick settings

  /** Whether there is a full panel to pull down. Beside the notifications it is always full. */
  boolean canGrow() { return panel.hasMore() && !content.wide; }
  float quickAt() { return canGrow() ? memory.quickAt : 0; }
  int growth() { return Math.max(look.dp(120), panel.growth(width)); }

  void quickTo(float p) {
    memory.quickAt = p;
    panel.to(content.wide ? 1 : canGrow() ? p : 0);
    boolean now = p > 0.5f;
    if (now != tall || more.getDrawable() == null) {
      tall = now;
      more.setImageDrawable(new Glyph(now ? Glyph.UP : Glyph.DOWN, look.onVariant, look.dp(20)));
      more.setContentDescription(now ? "Hide quick settings" : "Show quick settings");
    }
  }

  void quickChanged() {
    panel.bind();
    panel.setVisibility(quick.isEmpty() ? GONE : VISIBLE);
    quickTo(memory.quickAt);
    content.divide(content.getLayoutParams() == null ? 0 : content.getLayoutParams().width);
  }

  /** Go back one step inside the tray, if there is one. */
  boolean back() {
    if (memory.replyTo != null) { stopReply(); refresh(); return true; }
    if (memory.sizes) { panel.showSizes(false); return true; }
    if (quickAt() > 0 && !desk) { launcher.settleQuick(0, 0); return true; }
    return false;
  }

  /** Lays out clock, quick settings and notifications: below each other, or side by side where there is room. */
  private final class Content extends ViewGroup {
    boolean wide;
    private int left, cardsLeft, column;

    Content(Context context) { super(context); }

    /** Work out the columns for this width. */
    void divide(int w) {
      if (w <= 0) return;
      boolean had = wide;
      int before = width;
      wide = !quick.isEmpty() && w / look.density >= 600;
      if (wide) {
        int all = Math.min(w - look.dp(48), look.dp(900)), gap = look.dp(24);
        column = Math.max(look.dp(280), Math.min(look.dp(380), Math.round(all * 0.42f)));
        width = Math.min(all - column - gap, look.dp(480));
        left = (w - column - gap - width) / 2;
        cardsLeft = left + column + gap;
      } else {
        width = column = Math.min(w - look.dp(2 * SIDE), look.dp(480));
        left = cardsLeft = (w - width) / 2;
      }
      more.setVisibility(canGrow() && !desk ? VISIBLE : GONE);
      if (wide != had) { quickTo(memory.quickAt); requestLayout(); }
      if (width != before) refresh();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
      int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
      header.measure(exactly(column - look.dp(wide ? 12 : 18)), MeasureSpec.UNSPECIFIED);
      int y = headerTop() + header.getMeasuredHeight() + look.dp(wide && h < look.dp(400) ? 10 : 16);
      if (panel.getVisibility() != GONE) {
        panel.setMost(h - y - look.dp(8));
        panel.measure(exactly(column), MeasureSpec.UNSPECIFIED);
        if (!wide) y += panel.getMeasuredHeight() + look.dp(14);
      }
      if (wide) y = headerTop();
      scroll.setTag(y);
      scroll.measure(exactly(width + look.dp(2 * SIDE)), MeasureSpec.makeMeasureSpec(Math.max(0, h - y), MeasureSpec.AT_MOST));
      none.measure(exactly(width), MeasureSpec.UNSPECIFIED);
      setMeasuredDimension(w, h);
    }

    private int headerTop() { return look.dp(14); }
    private int exactly(int size) { return MeasureSpec.makeMeasureSpec(Math.max(0, size), MeasureSpec.EXACTLY); }
    private void at(View v, int x, int y) { v.layout(x, y, x + v.getMeasuredWidth(), y + v.getMeasuredHeight()); }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
      at(header, left + look.dp(12), headerTop());
      at(panel, left, headerTop() + header.getMeasuredHeight() + look.dp(wide && b - t < look.dp(400) ? 10 : 16));
      int y = scroll.getTag() == null ? 0 : (int) scroll.getTag();
      at(scroll, cardsLeft - look.dp(SIDE), y);
      at(none, cardsLeft, y + Math.min(look.dp(quick.isEmpty() ? 88 : 56), Math.max(0, (b - t - y - none.getMeasuredHeight()) / 2)));
    }
  }

  // --- notifications

  void bind(List<App.Note> notes) { this.notes = notes; refresh(); }

  private void refresh() { if (busy > 0) stale = true; else rebuild(); }
  private void hold() { busy++; }
  private void release() { if (--busy == 0 && stale) rebuild(); }

  /** Bring the cards up to date. Those that stay are kept, with all that the user is doing to them. */
  private void rebuild() {
    stale = false;
    if (width == 0) return;
    long now = SystemClock.uptimeMillis();
    memory.dismissed.values().removeIf(at -> now - at >= HOLD);
    if (progress == 0) memory.open.clear();
    boolean clearable = false, replyLeft = false;
    List<Map<App, List<App.Note>>> sections = List.of(new LinkedHashMap<>(), new LinkedHashMap<>());
    for (App.Note n : notes) {
      if (memory.dismissed.containsKey(n.id)) continue;
      clearable |= !n.ongoing;
      replyLeft |= n.id.equals(memory.replyTo) && memory.replyWith < n.actions.length && n.actions[memory.replyWith].reply;
      sections.get(n.silent ? 1 : 0).computeIfAbsent(n.app, k -> new ArrayList<>()).add(n);
    }
    if (!replyLeft) stopReply();
    List<View> wanted = new ArrayList<>();
    Set<String> used = new HashSet<>();
    for (int s = 0; s < 2; s++) {
      if (s == 1 && !sections.get(1).isEmpty()) wanted.add(silent);
      for (Map.Entry<App, List<App.Note>> e : sections.get(s).entrySet()) addGroup(e.getKey(), e.getValue(), s == 1, wanted, used);
    }
    boolean any = !wanted.isEmpty();
    if (clearable) wanted.add(clear);
    rows.keySet().retainAll(used);
    arrange(wanted);
    none.setVisibility(any ? GONE : VISIBLE);
    scroll.setVisibility(any ? VISIBLE : INVISIBLE);
  }

  /** Make these the children, in this order, without detaching the one that is being typed in. */
  private void arrange(List<View> wanted) {
    for (int i = cards.getChildCount() - 1; i >= 0; i--) if (!wanted.contains(cards.getChildAt(i))) cards.removeViewAt(i);
    for (int i = 0; i < wanted.size(); i++) {
      View v = wanted.get(i);
      if (cards.getChildAt(i) == v) continue;
      if (v.getParent() != null && v.hasFocus()) {
        while (cards.getChildAt(i) != v) cards.removeViewAt(i); // they come back below it
        continue;
      }
      if (v.getParent() != null) cards.removeView(v);
      cards.addView(v, i);
    }
  }

  private void addGroup(App app, List<App.Note> group, boolean silent, List<View> wanted, Set<String> used) {
    if (group.size() == 1) {
      App.Note n = group.get(0);
      if (wanted.isEmpty()) memory.open.putIfAbsent(n.id, true); // the first one starts open
      wanted.add(row(n.id, group, 8, used, card -> card.note(n, true, isOpen(n.id), 24, 24, width)));
      return;
    }
    String key = app.id + (silent ? " silent" : " group");
    boolean open = isOpen(key);
    wanted.add(row(key, group, open ? 2 : 8, used, card -> card.group(group, key, open, 24, open ? 6 : 24)));
    if (open) for (App.Note n : group) {
      boolean last = n == group.get(group.size() - 1);
      wanted.add(row(n.id, List.of(n), last ? 8 : 2, used, card -> card.note(n, false, isOpen(n.id), 6, last ? 24 : 6, width)));
    }
  }

  private Row row(String key, List<App.Note> of, int gap, Set<String> used, java.util.function.Consumer<NoteCard> update) {
    used.add(key);
    Row row = rows.get(key);
    if (row == null || row.gone) rows.put(key, row = new Row(getContext(), new NoteCard(getContext(), this, look)));
    row.of = of;
    row.fixed = of.stream().anyMatch(n -> n.ongoing);
    LinearLayout.LayoutParams at = (LinearLayout.LayoutParams) row.getLayoutParams();
    if (at.bottomMargin != look.dp(gap)) { at.bottomMargin = look.dp(gap); row.requestLayout(); }
    update.accept(row.card);
    return row;
  }

  private boolean isOpen(String key) { return memory.open.getOrDefault(key, false); }

  void setOpen(String key, boolean open) {
    memory.open.put(key, open);
    if (!open && key.equals(memory.replyTo)) stopReply();
    refresh();
    Row row = rows.get(key);
    if (row != null) { row.card.setAlpha(0.6f); row.card.animate().alpha(1).setDuration(180).start(); }
  }

  void openNote(App.Note n) { launcher.openNote(n); }

  void act(App.Note n, int index) {
    if (index >= n.actions.length) return;
    App.Action a = n.actions[index];
    if (!a.reply) { launcher.act(n, index, a.screen); return; }
    memory.replyTo = n.id;
    memory.replyWith = index;
    memory.draft = "";
    refresh();
  }

  boolean isReplying(App.Note n) { return n.id.equals(memory.replyTo); }
  String replyHint(App.Note n) { return n.actions[memory.replyWith].title; }
  String draft() { return memory.draft; }
  void draft(String text) { memory.draft = text; }

  private void stopReply() {
    if (memory.replyTo == null) return;
    memory.replyTo = null;
    memory.draft = "";
    launcher.stopTyping();
  }

  void sendReply(App.Note n) {
    String text = memory.draft.trim();
    if (text.isEmpty() || !isReplying(n)) return;
    launcher.request("NOTE_REPLY", n.id, memory.replyWith + " " + JSONObject.quote(text));
    String[] answer = {text, n.words()};
    memory.sent.put(n.id, answer);
    postDelayed(() -> { if (memory.sent.remove(n.id, answer)) refresh(); }, SENT);
    stopReply();
    refresh();
  }

  /** The reply that was just sent to this notification, until it changes. */
  String answer(App.Note n) {
    String[] sent = memory.sent.get(n.id);
    if (sent != null && !sent[1].equals(n.words())) { memory.sent.remove(n.id); sent = null; }
    return sent == null ? "" : sent[0];
  }

  private void dismissed(List<App.Note> gone) {
    for (App.Note n : gone) memory.dismissed.put(n.id, SystemClock.uptimeMillis());
    launcher.notesChanged();
    postDelayed(() -> { launcher.notesChanged(); refresh(); }, HOLD + 50); // back again if apkbox kept it
  }

  /** Dismissed a moment ago, so not to be shown anywhere. */
  boolean isDismissed(App.Note n) {
    Long at = memory.dismissed.get(n.id);
    return at != null && SystemClock.uptimeMillis() - at < HOLD;
  }

  private void clearAll() {
    launcher.request("NOTE_CLEAR", "all", "-");
    List<App.Note> gone = new ArrayList<>();
    int delay = 0;
    boolean left = false;
    for (int i = 0; i < cards.getChildCount(); i++) {
      if (!(cards.getChildAt(i) instanceof Row)) continue;
      Row row = (Row) cards.getChildAt(i);
      row.of.stream().filter(n -> !n.ongoing).forEach(gone::add);
      if (row.fixed) { left = true; continue; }
      row.leave(1, delay);
      delay += 35;
    }
    dismissed(gone);
    stale = true;
    if (!left) postDelayed(launcher::closeShade, delay + 160);
  }

  /** A card that can be swiped away sideways. */
  private final class Row extends FrameLayout {
    List<App.Note> of;
    boolean fixed, gone;
    final NoteCard card;
    private float downX, downY;
    private boolean swiping;
    private VelocityTracker speed;

    Row(Context context, NoteCard card) {
      super(context);
      this.card = card;
      setClipChildren(false);
      setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
      addView(card, new LayoutParams(-1, -2));
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
      if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { downX = e.getRawX(); downY = e.getRawY(); }
      if (e.getActionMasked() == MotionEvent.ACTION_MOVE && !swiping) {
        float dx = Math.abs(e.getRawX() - downX), dy = Math.abs(e.getRawY() - downY);
        if (dx > ViewConfiguration.get(getContext()).getScaledTouchSlop() && dx > dy) {
          swiping = true;
          speed = VelocityTracker.obtain();
          hold();
          requestDisallowInterceptTouchEvent(true);
        }
      }
      return swiping;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
      if (!swiping) return false;
      float x = e.getRawX() - downX;
      speed.addMovement(e);
      switch (e.getActionMasked()) {
        case MotionEvent.ACTION_MOVE:
          card.setTranslationX(fixed ? x * 0.2f : x);
          card.setAlpha(fixed ? 1 : 1 - Math.min(0.8f, Math.abs(x) / getWidth()));
          break;
        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_CANCEL:
          speed.computeCurrentVelocity(1000);
          float v = speed.getXVelocity();
          speed.recycle();
          swiping = false;
          boolean away = !fixed && e.getActionMasked() == MotionEvent.ACTION_UP
              && (Math.abs(x) > getWidth() * 0.4f || Math.abs(v) > look.dp(500) && v * x > 0);
          if (away) {
            for (App.Note n : of) launcher.request("NOTE_DISMISS", n.id, "-");
            leave(x > 0 ? 1 : -1, 0);
            dismissed(of);
            stale = true;
          } else card.animate().translationX(0).alpha(1).setDuration(250).setInterpolator(EASE).start();
          release();
          break;
      }
      return true;
    }

    /** Slide out, then let the cards below move up. */
    void leave(int side, int delay) {
      gone = true;
      hold();
      card.animate().translationX(side * getWidth() * 1.1f).alpha(0).setStartDelay(delay).setDuration(180).withEndAction(() -> {
        ViewGroup.MarginLayoutParams at = (ViewGroup.MarginLayoutParams) getLayoutParams();
        int height = getHeight(), gap = at.bottomMargin;
        ValueAnimator shrink = ValueAnimator.ofFloat(1, 0).setDuration(170);
        shrink.setInterpolator(EASE);
        shrink.addUpdateListener(a -> {
          float f = (float) a.getAnimatedValue();
          at.height = Math.round(height * f);
          at.bottomMargin = Math.round(gap * f);
          requestLayout();
        });
        shrink.addListener(new android.animation.AnimatorListenerAdapter() {
          @Override public void onAnimationEnd(android.animation.Animator a) { release(); }
        });
        shrink.start();
      }).start();
    }
  }

  /** Behind the cards: the backdrop if there is one, its blurred copy fading in, and a tint. */
  private final class Backing extends View {
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF all = new RectF();
    Bitmap picture, blurred;

    Backing(Context context) { super(context); }

    @Override protected void onDraw(Canvas c) {
      if (desk) return;
      all.set(0, 0, getWidth(), getHeight());
      paint.setAlpha(255);
      if (picture != null) {
        float scale = Math.min(getWidth() / (float) picture.getWidth(), getHeight() / (float) picture.getHeight());
        float x = (getWidth() - picture.getWidth() * scale) / 2, y = (getHeight() - picture.getHeight() * scale) / 2;
        if (x > 2 || y > 2) { // the app has another shape, as after a change of the screen size
          if (blurred != null) c.drawBitmap(blurred, null, all, paint); else c.drawColor(0xFF121316);
          all.inset(x, y);
        }
        c.drawBitmap(picture, null, all, paint);
        all.set(0, 0, getWidth(), getHeight());
      }
      float p = Math.max(0, Math.min(1, progress));
      if (p == 0) return;
      if (blurred != null) {
        paint.setAlpha(Math.round(255 * Math.min(1, p * 1.4f)));
        c.drawBitmap(blurred, null, all, paint);
      }
      c.drawColor(Look.alpha(look.night ? look.surface : look.high, (look.night ? 0.66f : 0.62f) * p));
    }
  }
}
