package dev.apkbox.home;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The sheet that asks whether to install or remove an app, and shows how that goes. capdroid does the work and says in the
 * catalog what to show; this sends back what the user chose. Over an open app it lies on a picture of that app.
 */
final class Install extends FrameLayout {
  /** What the catalog says, with what the APKs say about themselves. */
  static final class State {
    long id;
    boolean removes, over;      // over: it lies over an open app
    String state, file, asker;  // asker: the name of the app that asks, or empty
    int now;
    Bitmap backdrop;
    final List<Item> items = new ArrayList<>();

    boolean asks() { return state.equals("asked"); }
    boolean ended() { return state.equals("done") || state.equals("failed"); }
    boolean stays() { return !asks() && !ended() && !state.equals("reading"); }
    List<Item> wrong() {
      List<Item> out = new ArrayList<>();
      for (Item each : items) if (!each.problem.isEmpty()) out.add(each);
      return out;
    }
  }

  static final class Item {
    String name, version = "", old, problem, about = "";
    long oldCode, code;
    Bitmap icon;    // or null
    boolean installed;
  }

  /** Runs on the worker: it reads the APKs. */
  static State read(JSONObject o, String asker, java.util.function.Function<String, App.Info> infos, Context context) throws JSONException {
    State s = new State();
    s.id = o.getLong("id");
    s.removes = o.getString("kind").equals("uninstall");
    s.state = o.getString("state");
    s.file = o.optString("file");
    s.asker = asker;
    s.now = o.optInt("now");
    JSONArray apps = o.getJSONArray("apps");
    for (int i = 0; i < apps.length(); i++) {
      JSONObject a = apps.getJSONObject(i);
      Item item = new Item();
      item.old = a.optString("old");
      item.oldCode = a.optLong("oldCode");
      item.problem = a.optString("problem");
      item.name = a.optString("file").isEmpty() ? a.optString("package") : a.optString("file");
      String apk = a.optString("apk");
      App.Info info = apk.isEmpty() ? null : infos.apply(apk);
      if (info != null && info.label != null) {
        item.name = info.label;
        item.icon = info.icon;
        if (!s.removes) about(item, apk, a.optString("package"), context);
      }
      s.items.add(item);
    }
    return s;
  }

  private static void about(Item item, String apk, String name, Context context) {
    PackageManager pm = context.getPackageManager();
    PackageInfo p = pm.getPackageArchiveInfo(apk, PackageManager.GET_PERMISSIONS);
    if (p == null) return;
    item.code = p.getLongVersionCode();
    item.version = p.versionName == null ? String.valueOf(p.getLongVersionCode()) : p.versionName;
    Set<String> asks = new LinkedHashSet<>();
    int others = 0;
    for (String each : p.requestedPermissions == null ? new String[0] : p.requestedPermissions) {
      try {
        PermissionInfo permission = pm.getPermissionInfo(each, 0);
        CharSequence label = permission.getProtection() == PermissionInfo.PROTECTION_DANGEROUS ? permission.loadLabel(pm) : null;
        if (label != null && !label.toString().equals(each)) asks.add(Character.toUpperCase(label.charAt(0)) + label.toString().substring(1));
        else others++;
      } catch (PackageManager.NameNotFoundException e) { others++; }
    }
    long size = 0;
    File[] parts = new File(apk).getParentFile().listFiles((in, file) -> file.endsWith(".apk"));
    for (File part : parts == null ? new File[0] : parts) size += part.length();
    StringBuilder text = new StringBuilder();
    if (asks.isEmpty()) text.append("Has no permissions that Android asks you about.");
    else text.append("Can ask you for permission to:\n\u2022 ").append(TextUtils.join("\n\u2022 ", asks));
    if (others > 0) text.append(asks.isEmpty() ? "\n" : "\n\n").append(others == 1 ? "1 other permission is" : others + " other permissions are").append(" given without asking.");
    ApplicationInfo app = p.applicationInfo;
    text.append("\n\n").append(name).append("\n").append(android.text.format.Formatter.formatShortFileSize(context, size));
    if (app != null && (app.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) text.append(", debug build");
    item.about = text.toString();
  }

  private final Look look;
  private final Launcher launcher;
  private final View scrim;
  private final LinearLayout card, content;
  private final Spring spring = new Spring(this::to);
  private Insets bars = Insets.NONE;
  private float at;             // 0 closed, 1 open
  private State state;          // null once it has closed
  private boolean leaving;      // on its way down
  private boolean details;
  private final Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG);
  private Bitmap backdrop;

  Install(Context context, Launcher launcher, Look look) {
    super(context);
    this.look = look;
    this.launcher = launcher;
    setWillNotDraw(false);
    setVisibility(GONE);
    scrim = new View(context);
    scrim.setBackgroundColor(0xFF000000);
    addView(scrim, new LayoutParams(-1, -1));
    card = new LinearLayout(context) {
      @Override public boolean onTouchEvent(MotionEvent e) { return true; } // a tap on it is not one beside it
    };
    card.setOrientation(LinearLayout.VERTICAL);
    card.setElevation(look.dp(6));
    View handle = new View(context);
    handle.setBackground(look.round(Look.alpha(look.onVariant, 0.4f), 2));
    LinearLayout.LayoutParams h = new LinearLayout.LayoutParams(look.dp(32), look.dp(4));
    h.gravity = Gravity.CENTER_HORIZONTAL;
    h.topMargin = look.dp(12);
    h.bottomMargin = look.dp(8);
    card.addView(handle, h);
    content = new LinearLayout(context);
    content.setOrientation(LinearLayout.VERTICAL);
    card.addView(content, new LinearLayout.LayoutParams(-1, -2));
    addView(card, new LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
  }

  boolean isOpen() { return getVisibility() == VISIBLE; }

  private Desktop desk; // or null
  private static final int CORNER = 28;

  void arrange(int width, int height, Insets bars, Desktop desk) {
    this.bars = bars;
    this.desk = desk;
    LayoutParams p = (LayoutParams) card.getLayoutParams();
    int room = width - bars.left - bars.right;
    boolean wide = room > look.dp(560);     // a card of its own, where a phone has a sheet from edge to edge
    p.width = wide ? look.dp(480) : room;
    p.bottomMargin = wide ? bars.bottom + look.dp(24) : 0;
    p.gravity = (desk != null ? Gravity.CENTER_VERTICAL : Gravity.BOTTOM) | Gravity.CENTER_HORIZONTAL;
    GradientDrawable paper = look.round(look.night ? look.container : look.surface, 28);
    float r = look.dp(28), below = wide ? r : 0;
    paper.setCornerRadii(new float[] {r, r, r, r, below, below, below, below});
    card.setBackground(paper);
    card.setPadding(look.dp(24), 0, look.dp(24), look.dp(20) + (wide ? 0 : bars.bottom));
    limit = Math.round((height - bars.top - bars.bottom) * 0.4f);
    if (state != null) fill();
    to(at);
  }

  private int limit = 1000;     // the most that details may take; more of them scrolls

  // --- what capdroid says

  /** null: it is over. `calm`: the views were made anew, so it is just there. */
  void show(State now, boolean calm) {
    if (now == null) { leave(); return; }
    boolean first = state == null || leaving;
    if (first || state.id != now.id) details = false;
    state = now;
    leaving = false;
    if (now.over && now.backdrop != null) backdrop = now.backdrop;
    fill();
    removeCallbacks(forget);
    if (!first) { if (at < 1 && !spring.isRunning() && !dragging) rise(); return; }
    setVisibility(VISIBLE);
    to(calm ? 1 : 0);
    if (calm) return;
    long id = now.id;
    launcher.afterFrame(() -> {
      launcher.request("INSTALL_READY", String.valueOf(id), "-");
      if (state != null && !leaving) rise();
    });
  }

  private void rise() {
    if (desk != null) { desk.show(place(), look.dp(CORNER), true, () -> to(1)); return; }
    spring.start(at, 1, 0, null);
  }

  private android.graphics.Rect place() { return new android.graphics.Rect(card.getLeft(), card.getTop(), card.getRight(), card.getBottom()); }

  private final Runnable forget = () -> { backdrop = null; setVisibility(GONE); };

  private void leave() {
    if (state == null || leaving) return;
    leaving = true;
    String id = String.valueOf(state.id);
    Runnable then = () -> {
      state = null;
      leaving = false;
      launcher.request("INSTALL_CLOSED", id, "-");
      if (backdrop == null) forget.run(); else postDelayed(forget, 500); // the window is switching back to the app
    };
    if (desk != null) desk.hide(() -> { to(0); then.run(); }); else spring.start(at, 0, 0, then);
  }

  private void to(float p) {
    at = p;
    scrim.setAlpha(desk != null ? 0 : 0.42f * Math.min(1, p));
    int h = card.getHeight() > 0 ? card.getHeight() : 4000;
    card.setTranslationY((1 - p) * (h + ((LayoutParams) card.getLayoutParams()).bottomMargin));
    card.setVisibility(p > 0 ? VISIBLE : INVISIBLE);
  }

  @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
    super.onLayout(changed, l, t, r, b);
    to(at);
    if (desk != null && at == 1 && !leaving) desk.tell(place(), look.dp(CORNER), true);
  }

  @Override protected void onDraw(Canvas c) {
    if (backdrop == null) return;
    float scale = Math.min(getWidth() / (float) backdrop.getWidth(), getHeight() / (float) backdrop.getHeight());
    float x = (getWidth() - backdrop.getWidth() * scale) / 2, y = (getHeight() - backdrop.getHeight() * scale) / 2;
    if (x > 2 || y > 2) c.drawColor(0xFF121316);   // the app has another shape
    else x = y = 0;
    c.drawBitmap(backdrop, null, new RectF(x, y, getWidth() - x, getHeight() - y), smooth);
  }

  // --- what the user does

  private void say(String what) { if (state != null && !leaving) launcher.request("INSTALL_" + what, String.valueOf(state.id), "-"); }

  /** No, or enough of it. While it works there is nothing to take back. */
  boolean back() {
    if (state == null || state.stays()) return false;
    say(state.ended() ? "CLOSE" : "CANCEL");
    return true;
  }

  private float downX, downY, startAt;
  private boolean dragging;
  private VelocityTracker speed;

  @Override public boolean onInterceptTouchEvent(MotionEvent e) {
    if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { downX = e.getX(); downY = e.getY(); return false; }
    float dy = e.getY() - downY;
    if (e.getActionMasked() != MotionEvent.ACTION_MOVE || dy <= look.dp(10) || dy < Math.abs(e.getX() - downX) || downY < card.getTop()) return false;
    if (scroll != null && scroll.getScrollY() > 0 && downY > card.getTop() + content.getTop() + scroll.getTop()) return false;
    grab();
    return true;
  }

  private void grab() {
    dragging = true;
    spring.stop();
    startAt = at;
    speed = VelocityTracker.obtain();
  }

  @Override public boolean onTouchEvent(MotionEvent e) {
    if (!isOpen()) return false;
    if (e.getActionMasked() == MotionEvent.ACTION_UP && !dragging) {
      if (downY < card.getTop() || downX < card.getLeft() || downX > card.getRight()) back();
      return true;
    }
    if (!dragging) {
      if (e.getActionMasked() == MotionEvent.ACTION_MOVE && downY >= card.getTop() && e.getY() - downY > look.dp(10)) grab();
      return true;
    }
    speed.addMovement(e);
    float range = Math.max(1, card.getHeight());
    float pull = (e.getY() - downY) / range;
    if (state != null && state.stays()) pull *= 0.15f;  // it gives a little, but stays
    if (e.getActionMasked() == MotionEvent.ACTION_MOVE) { to(Math.min(1, startAt - pull)); return true; }
    if (e.getActionMasked() != MotionEvent.ACTION_UP && e.getActionMasked() != MotionEvent.ACTION_CANCEL) return true;
    speed.computeCurrentVelocity(1000);
    float v = speed.getYVelocity();
    speed.recycle();
    dragging = false;
    boolean away = e.getActionMasked() == MotionEvent.ACTION_UP && (v > look.dp(400) || at < 0.7f && v > -look.dp(200));
    if (!away || !back()) rise();   // or else it goes once apkbox has heard
    return true;
  }

  // --- what is on it

  private ScrollView scroll;

  private void fill() {
    content.removeAllViews();
    scroll = null;
    State s = state;
    Item one = s.items.size() == 1 ? s.items.get(0) : null;
    boolean done = s.state.equals("done"), failed = s.state.equals("failed");
    List<Item> wrong = s.wrong();

    LinearLayout top = new LinearLayout(getContext());
    top.setGravity(Gravity.CENTER_VERTICAL);
    Bitmap icon = one != null ? one.icon : s.stays() && s.now < s.items.size() ? s.items.get(s.now).icon : null;
    ImageView picture = new ImageView(getContext());
    if (icon != null) picture.setImageBitmap(icon);
    else {
      picture.setImageDrawable(new Glyph(failed ? Glyph.ALERT : done ? Glyph.CHECK : Glyph.APPS, look.onSecondary, look.dp(26)));
      picture.setScaleType(ImageView.ScaleType.CENTER);
      picture.setBackground(look.round(look.secondary, 26));
    }
    top.addView(picture, new LinearLayout.LayoutParams(look.dp(52), look.dp(52)));
    LinearLayout names = new LinearLayout(getContext());
    names.setOrientation(LinearLayout.VERTICAL);
    names.setPadding(look.dp(16), 0, 0, 0);
    TextView title = text(20, look.onSurface, Look.MEDIUM, one != null ? one.name : s.items.isEmpty() ? s.file.isEmpty() ? "Files" : s.file : s.items.size() + " apps");
    title.setMaxLines(2);
    title.setEllipsize(TextUtils.TruncateAt.END);
    names.addView(title);
    String line = one == null ? s.stays() && s.now < s.items.size() ? s.items.get(s.now).name + " (" + (s.now + 1) + " of " + s.items.size() + ")" : ""
        : one.version.isEmpty() ? "" : "Version " + change(one, done || failed);
    if (!line.isEmpty()) {
      TextView version = text(14, look.onVariant, Look.REGULAR, line);
      version.setMaxLines(1);
      version.setEllipsize(TextUtils.TruncateAt.MIDDLE);
      names.addView(version);
    }
    top.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
    add(top, 12);

    boolean update = one != null && !one.old.isEmpty();
    String says;
    if (failed && one != null) says = one.problem;
    else if (failed) {
      int good = s.items.size() - wrong.size();
      StringBuilder all = new StringBuilder(good == 0 ? "" : good == 1 ? "1 app was installed. " : good + " apps were installed. ");
      all.append(wrong.size() == 1 ? "1 was not:" : wrong.size() + " were not:");
      for (Item each : wrong) all.append("\n\n").append(each.name).append(": ").append(each.problem);
      says = all.toString();
    } else if (done) says = s.removes ? "Uninstalled" : one == null ? "All installed" : update ? "Updated" : "Installed";
    else if (s.asks()) {
      says = s.removes ? "Uninstall this app? Its data and saved files are deleted too."
          : one == null ? "Install these apps?" : update ? "Update this app? Its data stays." : "Install this app?";
      if (!s.asker.isEmpty()) says = s.asker + (s.removes ? " asks to remove this app. Its data and saved files are deleted too." : update ? " asks to update this app. Its data stays." : " asks to install this app.");
      if (!wrong.isEmpty()) for (Item each : wrong) says += "\n\n" + each.name + ": " + each.problem;
    } else says = s.removes ? "Uninstalling\u2026" : s.state.equals("reading") ? "Reading the file\u2026" : update ? "Updating\u2026" : "Installing\u2026";
    TextView words = text(16, failed ? look.onSurface : look.onVariant, Look.REGULAR, says);
    words.setLineSpacing(look.dp(3), 1);
    boolean about = s.asks() && one != null && !one.about.isEmpty();
    if (failed && one == null) scrolling(words, 18); else add(words, 18);

    if (!s.asks() && !s.ended()) { add(new Bar(getContext()), 20); space(56); return; }
    if (about) {
      TextView more = text(14, look.primary, Look.MEDIUM, details ? "Hide details" : "Details");
      more.setPadding(0, look.dp(12), look.dp(24), look.dp(12));
      more.setOnClickListener(v -> { details = !details; fill(); });
      more.setFocusable(true);
      content.addView(more, new LinearLayout.LayoutParams(-2, -2));
      if (details) scrolling(text(14, look.onVariant, Look.REGULAR, one.about), 0);
    }
    LinearLayout buttons = new LinearLayout(getContext());
    buttons.setGravity(Gravity.END);
    if (s.asks()) {
      buttons.addView(button("Cancel", false, () -> say("CANCEL")));
      buttons.addView(button(s.removes ? "Uninstall" : update ? "Update" : "Install", true, () -> say("OK")));
    } else if (done && !s.removes && one != null) {
      buttons.addView(button("Done", false, () -> say("CLOSE")));
      buttons.addView(button("Open", true, () -> say("OPEN")));
    } else buttons.addView(button(done ? "Done" : "Close", true, () -> say("CLOSE")));
    add(buttons, about ? 8 : 24);
  }

  private static String change(Item app, boolean ended) {
    if (app.old.isEmpty() || ended && app.old.equals(app.version)) return app.version;
    if (!app.old.equals(app.version)) return app.old + " \u2192 " + app.version;
    return app.oldCode == app.code ? app.version + ", already installed" : app.version + " (" + app.oldCode + " \u2192 " + app.code + ")";
  }

  private TextView text(float size, int colour, android.graphics.Typeface face, String says) {
    TextView t = look.text(getContext(), size, colour, face);
    t.setText(says);
    return t;
  }

  private void add(View view, float above) {
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
    p.topMargin = look.dp(above);
    content.addView(view, p);
  }

  private void space(float height) { content.addView(new View(getContext()), new LinearLayout.LayoutParams(1, look.dp(height))); }

  private void scrolling(View view, float above) {
    scroll = new ScrollView(getContext()) {
      @Override protected void onMeasure(int width, int height) { super.onMeasure(width, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST)); }
    };
    scroll.setVerticalFadingEdgeEnabled(true);
    scroll.addView(view);
    add(scroll, above);
  }

  private TextView button(String label, boolean main, Runnable action) {
    TextView b = text(15, main ? look.onPrimary : look.primary, Look.MEDIUM, label);
    b.setGravity(Gravity.CENTER);
    b.setPadding(look.dp(24), 0, look.dp(24), 0);
    b.setBackground(launcher.pressable(main ? look.round(look.primary, 22) : null, 22));
    b.setFocusable(true);
    b.setOnClickListener(v -> { if (launcher.isTap()) action.run(); });
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, look.dp(44));
    p.leftMargin = look.dp(8);
    b.setLayoutParams(p);
    return b;
  }

  /** Goes on without saying how far: apksim does not tell. */
  private final class Bar extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final long start = android.os.SystemClock.uptimeMillis();
    Bar(Context context) { super(context); }
    @Override protected void onMeasure(int width, int height) { setMeasuredDimension(MeasureSpec.getSize(width), look.dp(4)); }
    @Override protected void onDraw(Canvas c) {
      float w = getWidth(), h = getHeight(), t = (android.os.SystemClock.uptimeMillis() - start) % 1500 / 1500f;
      paint.setColor(look.secondary);
      c.drawRoundRect(0, 0, w, h, h / 2, h / 2, paint);
      float from = Math.max(0, 1.6f * t - 0.6f), to = Math.min(1, 1.6f * t);
      paint.setColor(look.primary);
      c.drawRoundRect(w * from * from, 0, w * (float) Math.sqrt(to), h, h / 2, h / 2, paint);
      postInvalidateOnAnimation();
    }
  }
}
