package dev.apkbox.home;

import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** The whole screen. Holds the page, the drawer and the tray, and turns gestures into their movement. */
final class Launcher extends FrameLayout {
  private static final int NONE = 0, DRAWER = 1, SHADE = 2, DRAG = 3, QUICK = 4;

  final Look look;
  private final HomeActivity activity;
  private final Places places;
  private final Page page;
  private final Drawer drawer;
  private final Shade shade;
  final Install install;
  private final Popup popup;
  final Widgets widgets;
  private final View scrim, typer;
  private final Taskbar taskbar;
  private final Desktop desktop;
  private boolean desk;     // the screen is a desktop's
  private final View status; // a tap there opens the tray; the window draws the clock and the small icons
  private final Splash splash;
  private final LinearLayout notice;
  private final TextView noticeText, removeZone;
  private Bitmap wallpaper;
  private Insets bars = Insets.NONE;
  private int width, height; // what the children were arranged for
  private List<App> apps = new ArrayList<>();
  private List<App.Note> notes = new ArrayList<>();

  private float drawerAt, shadeAt; // 0 closed, 1 open
  private final Spring drawerSpring = new Spring(this::drawerTo), shadeSpring = new Spring(this::shadeTo),
      quickSpring = new Spring(this::quickTo);
  private long over;        // the number of the "shade" request the tray is open for, or 0
  private boolean leaving;  // a notification was tapped; its app is about to appear
  private boolean tray;     // apkbox was told that the tray is open
  private boolean closing;  // the tray is on its way up
  private boolean bound;    // the apps were shown at least once

  Launcher(HomeActivity activity, Look look, Places places, Quick quick, Memory memory) {
    super(activity);
    this.activity = activity;
    this.look = look;
    this.places = places;
    setWillNotDraw(false);
    slop = ViewConfiguration.get(activity).getScaledTouchSlop();

    typer = new Typer(activity);
    addView(typer, new LayoutParams(1, 1));
    page = new Page(activity, this, look, places);
    page.setOnLongClickListener(v -> { wallpaperMenu(); return true; });
    page.setOnContextClickListener(v -> { wallpaperMenu(); return true; });
    addView(page, new LayoutParams(-1, -1));

    notice = new LinearLayout(activity);
    notice.setGravity(Gravity.CENTER_VERTICAL);
    notice.setPadding(look.dp(18), look.dp(10), look.dp(6), look.dp(10));
    notice.setBackground(look.round(look.error, 26));
    ImageView alert = new ImageView(activity);
    alert.setImageDrawable(new Glyph(Glyph.ALERT, look.onError, look.dp(24)));
    notice.addView(alert);
    noticeText = look.text(activity, 14, look.onError, Look.REGULAR);
    noticeText.setPadding(look.dp(14), look.dp(4), look.dp(4), look.dp(4));
    noticeText.setMaxLines(5);
    noticeText.setEllipsize(TextUtils.TruncateAt.END);
    noticeText.setOnClickListener(v -> noticeText.setMaxLines(noticeText.getMaxLines() == 5 ? 16 : 5));
    notice.addView(noticeText, new LinearLayout.LayoutParams(0, -2, 1));
    ImageView close = new ImageView(activity);
    close.setImageDrawable(new Glyph(Glyph.CLOSE, look.onError, look.dp(20)));
    close.setPadding(look.dp(12), look.dp(12), look.dp(12), look.dp(12));
    close.setContentDescription("Dismiss");
    close.setOnClickListener(v -> activity.dismissMessage());
    notice.addView(close);
    notice.setVisibility(GONE);
    addView(notice, new LayoutParams(-1, -2));

    scrim = new View(activity);
    scrim.setVisibility(INVISIBLE);
    scrim.setOnClickListener(v -> { if (isTap()) closeDrawer(); });
    scrim.setOnContextClickListener(v -> { closeDrawer(); return true; });
    addView(scrim, new LayoutParams(-1, -1));
    drawer = new Drawer(activity, this, look);
    drawer.setVisibility(INVISIBLE);
    addView(drawer, new LayoutParams(-1, -1));

    desktop = new Desktop(this, memory);
    taskbar = new Taskbar(activity, this, look, places);
    taskbar.setVisibility(GONE);
    addView(taskbar, new LayoutParams(-1, -2, Gravity.BOTTOM));

    removeZone = look.text(activity, 15, look.onSurface, Look.MEDIUM);
    removeZone.setText("Remove");
    removeZone.setGravity(Gravity.CENTER);
    removeZone.setPadding(look.dp(18), 0, look.dp(24), 0);
    removeZone.setCompoundDrawablesRelativeWithIntrinsicBounds(new Glyph(Glyph.CLOSE, look.onSurface, look.dp(20)), null, null, null);
    removeZone.setCompoundDrawablePadding(look.dp(8));
    removeZone.setVisibility(GONE);
    addView(removeZone, new LayoutParams(-2, look.dp(48), Gravity.TOP | Gravity.CENTER_HORIZONTAL));
    widgets = new Widgets(activity, this, look, places, page);
    popup = new Popup(activity, look);
    popup.leave = () -> { if (drawerAt > 0) popup.closeNow(); else desktop.hide(popup::closeNow); };
    addView(popup, new LayoutParams(-1, -1));

    status = new View(activity);
    status.setContentDescription("Status bar");
    status.setOnClickListener(v -> { if (isTap()) openShade(); });
    addView(status, new LayoutParams(-1, 0));
    shade = new Shade(activity, this, look, quick, memory);
    addView(shade, new LayoutParams(-1, -1));
    install = new Install(activity, this, look);
    addView(install, new LayoutParams(-1, -1));
    splash = new Splash(activity);
    addView(splash, new LayoutParams(-1, -1));

    setOnApplyWindowInsetsListener((v, insets) -> {
      Insets reported = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()), now = activity.barsFor(reported);
      if (!now.equals(bars)) { bars = now; activity.bars = now; width = 0; requestLayout(); }
      return WindowInsets.CONSUMED;
    });
    typer.requestFocus();
  }

  @Override protected void onConfigurationChanged(android.content.res.Configuration now) {
    super.onConfigurationChanged(now);
    post(activity::checkNight);
  }

  @Override protected void onMeasure(int widthSpec, int heightSpec) {
    int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
    if ((w != width || h != height) && w > 0 && h > 0) {
      boolean first = width == 0;
      width = w;
      height = h;
      popup.closeNow();
      endDrag(false);
      if (wallpaper == null || wallpaper.getWidth() != w || wallpaper.getHeight() != h) {
        wallpaper = look.wallpaper(w, h);
        activity.saveWallpaper(wallpaper);
      }
      boolean was = desk;
      desk = popup.calm = page.desk = Desktop.fits(w, h, look.density);
      if (was != desk && !first) { drawerTo(0); shadeTo(0); if (shadeAt == 0 && tray) shadeClosed(); }
      if (was != desk) post(page::bindWidgets); // the desktop has none
      if (!desk) desktop.tellNone();
      Insets bars = desk ? Insets.of(0, 0, 0, look.dp(Taskbar.HEIGHT)) : this.bars;
      taskbar.setVisibility(desk ? VISIBLE : GONE);
      page.setBars(bars);
      drawer.arrange(w, h, bars, desk);
      shade.arrange(w, h, bars, desk);
      install.arrange(w, h, bars, desk ? desktop : null);
      status.getLayoutParams().height = bars.top;
      LayoutParams at = (LayoutParams) notice.getLayoutParams();
      at.width = Math.min(w - bars.left - bars.right - look.dp(24), look.dp(440));
      boolean wide = (w - bars.left - bars.right) / look.density >= 600; // beside the date, else over it
      at.gravity = Gravity.TOP | (wide ? Gravity.RIGHT : Gravity.CENTER_HORIZONTAL);
      at.rightMargin = wide ? bars.right + look.dp(28) : 0;
      at.topMargin = bars.top + look.dp(10);
      ((LayoutParams) removeZone.getLayoutParams()).topMargin = bars.top + look.dp(20);
      drawerTo(drawerAt);
    }
    super.onMeasure(widthSpec, heightSpec);
  }

  @Override protected void onDraw(Canvas c) { if (wallpaper != null) c.drawBitmap(wallpaper, 0, 0, null); }

  /** A background that shows a ripple when pressed. */
  Drawable pressable(Drawable content, float radius) {
    return new RippleDrawable(ColorStateList.valueOf(Look.alpha(look.onSurface, 0.12f)), content, look.round(-1, radius));
  }

  // --- contents

  void bind(List<App> apps, List<App.Note> notes, boolean loaded) {
    boolean same = bound && apps.equals(this.apps); // as when only a notification's progress moved
    this.apps = apps;
    this.notes = notes;
    bound = loaded;
    if (!same) {
      places.learn(apps);
      places.also(pinned);
      loadPinned();
      drawer.bind(apps);
    }
    shade.bind(notes);
    notesChanged();
    if (!same) { page.bind(shown(), loaded); page.bindWidgets(); }
    bindTaskbar();
    tick();
  }

  // --- pinned shortcuts

  private List<App> pinned = new ArrayList<>();

  private List<App> shown() {
    if (pinned.isEmpty()) return apps;
    List<App> all = new ArrayList<>(apps);
    all.addAll(pinned);
    return all;
  }

  void takePinned(Launcher old) { pinned = old.pinned; }

  void loadPinned() {
    List<String> ids = places.shortcuts();
    if (!bound || ids.isEmpty() && pinned.isEmpty()) return;
    List<App> of = apps;
    activity.work(() -> {
      List<String> gone = new ArrayList<>();
      List<App> found = Shortcuts.pinned(activity, of, ids, gone::add);
      post(() -> {
        if (of != apps) return; // it is being asked again
        gone.forEach(places::remove);
        showPinned(found);
      });
    });
  }

  private void showPinned(List<App> now) {
    pinned = now;
    places.learn(apps);
    places.also(now);
    page.bind(shown(), bound);
    bindTaskbar();
  }

  /** An app wants one of its shortcuts here, and the user has agreed. Returns whether there is room. */
  boolean pin(String name, String shortcut) {
    for (App app : apps) {
      if (!Shortcuts.packageOf(app.id).equals(name) || !Shortcuts.has(activity, app.id)) continue;
      String id = Shortcuts.id(app.id, shortcut);
      if (!places.shortcuts().contains(id)) {
        if (!places.homeHasRoom()) return false;
        places.addToHome(id);
      }
      loadPinned();
      return true;
    }
    return false;
  }

  /** Takes something off the home screen, for the app of a shortcut as well. */
  private void remove(App app) {
    places.remove(app.id);
    if (app.shortcut != null) {
      pinned.removeIf(each -> each.id.equals(app.id));
      keep(app);
    }
  }

  private void keep(App shortcut) {
    List<String> left = places.shortcuts();
    activity.work(() -> {
      Shortcuts.keep(activity, shortcut.owner.id, left);
      post(this::loadPinned); // with its short label
    });
  }

  void say(String what) { android.widget.Toast.makeText(activity, what, android.widget.Toast.LENGTH_SHORT).show(); }

  private void bindTaskbar() { taskbar.bind(apps, (int) notes.stream().filter(n -> !shade.isDismissed(n)).count()); }

  /** The dots follow the notifications that are left. */
  void notesChanged() {
    int[] before = apps.stream().mapToInt(a -> a.notes).toArray();
    for (App app : apps) app.notes = 0;
    for (App.Note n : notes) {
      if (shade.isDismissed(n)) continue;
      if (!n.ongoing) n.app.notes++;
    }
    if (java.util.Arrays.equals(before, apps.stream().mapToInt(a -> a.notes).toArray())) return;
    page.bind(shown(), true);
    bindTaskbar();
    drawer.list.invalidateViews();
  }

  /** Called every second; changes nothing unless the text on screen is out of date. */
  void tick() {
    String today = android.text.format.DateFormat.format(android.text.format.DateFormat.getBestDateTimePattern(
        getResources().getConfiguration().getLocales().get(0), "EEEMMMd"), new java.util.Date()).toString();
    App one = null;
    int running = 0;
    for (App app : apps) if (app.running) { running++; one = app; }
    page.setGlance(today, running == 0 ? "" : running == 1 ? one.label() + " is running" : running + " apps running");
    shade.tick();
    taskbar.tick();
  }

  void message(String text) {
    noticeText.setText(text);
    noticeText.setMaxLines(5);
    boolean show = !text.isEmpty();
    if (show) {
      if (splash.getVisibility() == VISIBLE) backHome(); // the app did not start
      if (leaving) dropShade();
    }
    page.showGlance(!show);
    if (show == (notice.getVisibility() == VISIBLE)) return;
    notice.setVisibility(show ? VISIBLE : GONE);
    if (show) {
      notice.setTranslationY(-look.dp(60));
      notice.setAlpha(0);
      notice.animate().translationY(0).alpha(1).setDuration(300).setInterpolator(new PathInterpolator(0, 0, 0, 1)).start();
    }
  }

  void request(String what, String id, String rest) { Log.i(HomeActivity.TAG, what + " " + id + " " + rest); }

  // --- icons

  void wire(AppIcon icon) {
    icon.setOnClickListener(v -> { if (icon.app.shortcut != null) openShortcut(icon.app, icon); else open(icon.app, icon); });
    icon.setOnLongClickListener(v -> { menu(icon); return true; });
    icon.setOnContextClickListener(v -> { menu(icon); return true; });
  }

  private RectF boundsOf(AppIcon icon) {
    int[] mine = new int[2], its = new int[2];
    getLocationInWindow(mine);
    icon.getLocationInWindow(its);
    RectF r = icon.iconBounds();
    r.offset(its[0] - mine[0], its[1] - mine[1]);
    return r;
  }

  /** Ask for the app. The window shows it growing out of its icon, so it needs to know where that is. */
  void open(App app, AppIcon from) {
    if (splash.getVisibility() == VISIBLE) return;
    activity.requested();
    if (from != null) {
      RectF r = boundsOf(from);
      request("FROM", app.id, Math.round(r.left) + " " + Math.round(r.top) + " " + Math.round(r.width()));
    }
    if (app.managedActivity != null) {
      // A managed service already has its own instance and account data.
      // Starting its exported settings through the bridge reuses that instance.
      String pkg = app.id.substring(app.id.indexOf('/') + 1);
      new Thread(() -> {
        try {
          activity.startActivity(new Intent(Intent.ACTION_MAIN).setClassName(pkg, app.managedActivity));
        } catch (RuntimeException e) {
          Log.w(HomeActivity.TAG, "Cannot open managed settings: " + e);
          post(() -> say("Could not open " + app.label()));
        }
      }, "managed-settings").start();
    } else request("OPEN", app.id, app.label());
    popup.close();
    if (desk) { closePanels(); return; }
    splash.start();
  }

  /** Its icon on the taskbar was clicked: the window comes to the front, or goes away if it is there. */
  void task(App app) {
    if (!app.running) { open(app, null); return; }
    closePanels();
    request("TASK", app.id, app.label());
  }

  private void closePanels() {
    if (popup.isOpen()) popup.close();
    if (drawerAt > 0) closeDrawer();
    if (shadeAt > 0) closeShade();
  }

  void toggleDrawer() { if (drawerAt > 0) closeDrawer(); else openDrawer(true); }
  void toggleShade() { if (shadeAt > 0) closeShade(); else openShade(); }

  /** A shortcut of an app: the app grows out of this icon, too. */
  void openShortcut(App shortcut, AppIcon from) {
    if (shortcut.off != null) { say(shortcut.off); return; }
    if (splash.getVisibility() == VISIBLE) return;
    activity.requested();
    RectF r = boundsOf(from);
    request("FROM", shortcut.owner.id, Math.round(r.left) + " " + Math.round(r.top) + " " + Math.round(r.width()));
    new Thread(() -> { // it answers once the app is there
      try { Shortcuts.start(activity, shortcut); } catch (RuntimeException e) { Log.w(HomeActivity.TAG, "cannot open the shortcut: " + e); }
    }, "shortcut").start();
    popup.close();
    splash.start();
  }

  private void menu(AppIcon icon) {
    App app = icon.app;
    if (touching) { held = app; heldIcon = icon; }
    popup.begin();
    boolean shortcut = app.shortcut != null;
    if (!shortcut && app.managedActivity == null) for (App each : Shortcuts.of(activity, app, (height - bars.top - bars.bottom) / look.dp(52) - 6)) {
      popup.add(new android.graphics.drawable.BitmapDrawable(getResources(), each.info.icon), each.label(), () -> openShortcut(each, icon))
          .setOnLongClickListener(v -> { held = Shortcuts.badged(each); heldIcon = null; return true; }); // it can be dragged out
    }
    popup.gap();
    if (shortcut) popup.add(Glyph.OPEN, "Open", () -> openShortcut(app, icon));
    else if (app.running) popup.add(Glyph.CLOSE, "Close", () -> { activity.requested(); request("CLOSE", app.id, app.label()); });
    else popup.add(Glyph.OPEN, "Open", () -> open(app, icon));
    boolean home = places.onHome(app.id), dock = places.inDock(app.id);
    if (!home && places.homeHasRoom()) popup.add(Glyph.HOME, desk ? "Add to desktop" : dock ? "Move to home screen" : "Add to home screen", () -> { places.addToHome(app.id); placed(); });
    if (!dock && places.dockHasRoom()) popup.add(Glyph.DOCK, desk ? "Pin to taskbar" : home ? "Move to dock" : "Add to dock", () -> { places.addToDock(app.id); placed(); });
    if (home || dock) popup.add(Glyph.REMOVE, desk ? dock ? "Unpin from taskbar" : "Remove from desktop" : dock ? "Remove from dock" : "Remove from home screen", () -> { remove(app); placed(); });
    if (!shortcut && app.managedActivity == null) popup.add(Glyph.BIN, "Uninstall", () -> { activity.requested(); request("UNINSTALL", app.id, app.label()); });
    showPopup(boundsOf(icon));
  }

  private void placed() { page.bind(shown(), true); bindTaskbar(); }

  private void showPopup(RectF anchor) {
    if (!desk) { popup.show(anchor, bars, width, height); return; }
    if (drawerAt > 0) { // inside that panel, which the window shows already
      popup.show(anchor, Insets.of(drawer.getLeft(), drawer.getTop(), width - drawer.getRight(), height - drawer.getBottom()), width, height);
      return;
    }
    popup.show(anchor, Insets.of(0, 0, 0, anchor.top > height - look.dp(Taskbar.HEIGHT) ? 0 : look.dp(Taskbar.HEIGHT)), width, height);
    popup.setAlpha(0);
    desktop.show(popup.place, look.dp(22), false, () -> popup.setAlpha(1));
  }

  private void wallpaperMenu() {
    popup.begin();
    popup.add(Glyph.PICTURE, "Next wallpaper", () -> { places.wallpaper = (places.wallpaper + 1) % Look.COUNT; places.save(); activity.rebuild(); });
    if (!desk && widgets.work()) popup.add(Glyph.WIDGETS, "Widgets", widgets::openSheet);
    popup.add(Glyph.APPS, "All apps", () -> openDrawer(false));
    showPopup(new RectF(lastX, lastY, lastX, lastY));
  }

  // --- for widgets: see Widgets.java

  boolean busy() { return drawerAt > 0 || shadeAt > 0 || popup.isOpen() || dragging != null || install.isOpen() || splash.getVisibility() == VISIBLE; }
  Page page() { return page; }
  Insets bars() { return bars; }
  float fingerX() { return lastX; }
  float fingerY() { return lastY; }
  void toViews(MotionEvent e) { super.dispatchTouchEvent(e); }
  void closeMenu() { popup.closeNow(); }
  void menu(List<Object[]> rows, RectF anchor) {
    popup.begin();
    for (Object[] row : rows) popup.add((String) row[0], (String) row[1], (Runnable) row[2]);
    showPopup(anchor);
  }
  void showRemove(boolean show) { removeZone.setAlpha(1); removeZone.setVisibility(show ? VISIBLE : GONE); }
  /** Whether the finger is where things are removed. */
  boolean aimRemove() {
    boolean over = overRemove();
    removeZone.setBackground(look.round(over ? look.error : look.container, 24));
    return over;
  }

  // --- the drawer

  void openDrawer(boolean search) {
    if (desk) {
      popup.closeNow();
      if (shadeAt > 0) { shadeTo(0); shadeClosed(); }
      drawer.bind(apps);
      desktop.show(Desktop.of(drawer), look.dp(Drawer.CORNER), false, () -> { drawerTo(1); drawer.field.requestFocus(); });
      return;
    }
    drawerSpring.start(Math.max(drawerAt, 0.001f), 1, 0, null);
    drawerTo(Math.max(drawerAt, 0.001f));
    if (search) drawer.field.requestFocus();
  }

  void closeDrawer() { settleDrawer(0, 0); }

  private void settleDrawer(float to, float speed) {
    if (desk) {
      if (to == 1) openDrawer(true);
      else if (drawerAt > 0) { popup.closeNow(); desktop.hide(() -> { drawerTo(0); resetDrawer(); }); }
      return;
    }
    if (to == 0) typer.requestFocus();
    drawerSpring.start(drawerAt, to, speed, to == 0 ? this::resetDrawer : null);
  }

  private void resetDrawer() {
    if (drawer.field.length() > 0) drawer.field.setText("");
    drawer.list.setSelection(0);
    typer.requestFocus();
    // Typer is a hidden editor for the Mac keyboard. It must not keep the
    // on-screen IME open after the visible search field has been dismissed.
    android.view.WindowInsetsController controller = getWindowInsetsController();
    if (controller != null) controller.hide(WindowInsets.Type.ime());
  }

  private void drawerTo(float p) {
    drawerAt = p;
    if (desk) {
      for (View v : new View[] {drawer, scrim}) v.setVisibility(p > 0 ? VISIBLE : INVISIBLE);
      scrim.setAlpha(0);
      drawer.setAlpha(1);
      drawer.setTranslationY(0);
      page.setAlpha(1);
      page.setScaleX(1);
      page.setScaleY(1);
      notice.setAlpha(1);
      showPage();
      return;
    }
    boolean sheet = drawer.sheet;
    drawer.setVisibility(p > 0 ? VISIBLE : INVISIBLE);
    drawer.setTranslationY((1 - p) * (sheet ? height - bars.top : height * 0.92f));
    drawer.setAlpha(sheet ? 1 : clamp((p - 0.12f) / 0.4f));
    scrim.setVisibility(p > 0 ? VISIBLE : INVISIBLE);
    scrim.setBackgroundColor(sheet ? 0xFF000000 : look.surface);
    scrim.setAlpha(sheet ? 0.35f * p : 0.97f * clamp(p / 0.65f));
    float home = 1 - clamp(p / 0.45f);
    page.setAlpha(home);
    page.setScaleX(1 - 0.06f * p);
    page.setScaleY(1 - 0.06f * p);
    notice.setAlpha(home);
    showPage();
  }

  private void showPage() { page.setVisibility(!desk && (shadeAt >= 1 || drawerAt >= 0.45f) ? INVISIBLE : VISIBLE); }

  private static float clamp(float f) { return Math.max(0, Math.min(1, f)); }

  // --- the tray

  private void grabShade() {
    if (shadeAt > 0 || over != 0 || desk) return;
    int w = Math.max(1, width / 8), h = Math.max(1, height / 8);
    Bitmap small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
    Canvas c = new Canvas(small);
    c.scale(w / (float) width, h / (float) height);
    shade.setVisibility(INVISIBLE);
    draw(c);
    shade.setBlur(Look.blur(small));
    shade.tick();
  }

  void openShade() {
    if (desk) {
      popup.closeNow();
      drawerTo(0);
      shade.arrange(width, height, Insets.of(0, 0, 0, look.dp(Taskbar.HEIGHT)), true);
      shade.tick();
      desktop.show(shade.place(), look.dp(Shade.CORNER), false, () -> shadeTo(1));
      return;
    }
    popup.close();
    grabShade();
    settleShade(1, 0);
  }

  void closeShade() { if (!leaving) settleShade(0, 0); }

  private void settleShade(float to, float speed) {
    if (desk) {
      if (to == 1) openShade();
      else if (shadeAt > 0 && !closing) { closing = true; desktop.hide(() -> { shadeTo(0); shadeClosed(); }); }
      return;
    }
    closing = to == 0;
    shadeSpring.start(shadeAt, to, speed, to == 0 ? this::shadeClosed : null);
  }

  private void shadeTo(float p) {
    shadeAt = p;
    if (p > 0) tellTray(true);
    shade.to(p);
    showPage();
  }

  /** capdroid shows no pop-ups over an open tray. */
  private void tellTray(boolean open) {
    if (open == tray) return;
    tray = open;
    request("TRAY", open ? "open" : "closed", "-");
  }

  private void quickTo(float p) { shade.quickTo(clamp(p)); }

  /** Go to the full quick settings (1) or back to the row of tiles (0). */
  void settleQuick(float to, float speed) { quickSpring.start(shade.quickAt(), to, speed, null); }

  private final Runnable quickSettled = this::quickTold;

  /** Something was chosen. What the catalog does not confirm in time goes back. */
  void quickChanged() {
    shade.quickChanged();
    removeCallbacks(quickSettled);
    postDelayed(quickSettled, Quick.Setting.WAIT + 50);
  }

  /** The catalog was read. */
  void quickTold() { shade.quickChanged(); }

  void stopTyping() { typer.requestFocus(); }

  private final Runnable forgetShade = this::dropShade;

  private void shadeClosed() {
    closing = false;
    quickSpring.stop();
    shade.reset();
    tellTray(false);
    if (over == 0) return;
    request("SHADE_CLOSED", String.valueOf(over), "-");
    over = 0;
    postDelayed(forgetShade, 500); // the window is switching back to the app
  }

  /** The tray was pulled down over an open app, which this picture shows. */
  void shadeOver(long number, Bitmap picture) {
    removeCallbacks(forgetShade);
    shadeSpring.stop();
    backHome();
    leaving = closing = false;
    quickSpring.stop();
    over = number;
    activity.backdrop = picture;
    shade.reset();
    shade.tick();
    shadeTo(0);
    shade.setBackdrop(picture);
    afterFrame(() -> {
      request("SHADE_READY", String.valueOf(number), "-");
      if (over == number) settleShade(1, 0);
    });
  }

  void shadeBlur(long number, Bitmap blurred) { if (over == number) shade.setBlur(blurred); }

  void afterFrame(Runnable then) {
    boolean[] done = {false};
    Runnable once = () -> { if (!done[0]) { done[0] = true; then.run(); } };
    ViewTreeObserver tree = getViewTreeObserver();
    if (isHardwareAccelerated()) tree.registerFrameCommitCallback(() -> post(once));
    postDelayed(once, isHardwareAccelerated() ? 250 : 40); // in case no frame is reported
    invalidate();
  }

  /** Close the tray at once, as when an app or the home screen takes its place. */
  void dropShade() {
    if (desk && shadeAt > 0) desktop.tellNone();
    removeCallbacks(forgetShade);
    shadeSpring.stop();
    quickSpring.stop();
    over = 0;
    leaving = closing = false;
    activity.backdrop = null;
    shade.setBackdrop(null);
    shadeTo(0);
    shade.reset();
    tellTray(false);
  }

  /** Installing or removing an app: see Install. */
  void installing(Install.State now, boolean calm) {
    if (now != null && !install.isOpen() && !calm) {
      dropShade();
      popup.closeNow();
      endDrag(false);
      if (now.over) backHome();
    }
    install.show(now, calm);
  }

  boolean trayIsOpen() { return tray; }

  /** Take over the open tray of the views that this replaces, because the colours changed. */
  void takeTray(Launcher old, Bitmap picture) {
    tray = true;
    over = old.over;
    leaving = old.leaving;
    if (over != 0) {
      shade.setBackdrop(picture);
      shade.setBlur(Look.blur(picture));
      takeTray(old.closing);
    } else getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
      @Override public boolean onPreDraw() { // now there is a home page to blur
        getViewTreeObserver().removeOnPreDrawListener(this);
        if (tray && shadeAt == 0 && desk) {
          if (old.closing) { shadeClosed(); return true; }
          shade.tick();
          desktop.show(shade.place(), look.dp(Shade.CORNER), false, () -> { shadeTo(1); shade.restore(); quickChanged(); });
        } else if (tray && shadeAt == 0) { grabShade(); takeTray(old.closing); }
        return true;
      }
    });
    if (leaving) postDelayed(forgetShade, 2500);
  }

  private void takeTray(boolean closing) {
    shade.tick();
    if (closing) { shadeTo(0); shadeClosed(); return; }
    shadeTo(1);
    shade.restore();
    quickChanged();
  }

  void rememberTray() { shade.remember(); }

  void openNote(App.Note n) {
    if (leaving || !isTap()) return;
    activity.requested();
    request("NOTE_OPEN", n.id, "-");
    leave();
  }

  /** A button of a notification. It may bring up its app, or work without showing anything. */
  void act(App.Note n, int index, boolean screen) {
    if (leaving) return;
    activity.requested();
    request("NOTE_ACTION", n.id, String.valueOf(index));
    if (screen) leave();
  }

  /** Stay as it is until the window switches to the app, which should not take long. */
  private void leave() {
    leaving = true;
    shadeSpring.start(shadeAt, 1, 0, null);
    postDelayed(forgetShade, 2500);
  }

  // --- going back and home

  void back() {
    if (splash.getVisibility() == VISIBLE || leaving) return;
    if (install.isOpen()) { install.back(); return; }
    if (dragging != null) endDrag(false);
    else if (!popup.isOpen() && shadeAt == 0 && widgets.back()) return;
    else if (popup.isOpen()) popup.close();
    else if (shadeAt > 0) { if (closing || !shade.back()) closeShade(); }
    else if (drawerAt > 0) closeDrawer();
  }

  /** The plain home page, at once. */
  void backHome() {
    if (desk && (popup.isOpen() || drawerAt > 0)) desktop.tellNone();
    widgets.back();
    popup.closeNow();
    endDrag(false);
    splash.stop();
    drawerSpring.stop();
    drawerTo(0);
    resetDrawer();
  }

  boolean drawerOpen() { return drawerAt > 0.5f; }
  String query() { return drawer.field.getText().toString(); }
  void restoreDrawer(String query) {
    if (desktop.isPaused()) { post(() -> { openDrawer(true); drawer.field.setText(query); drawer.field.setSelection(query.length()); }); return; }
    drawerTo(1);
    if (!query.isEmpty()) type(query);
  }

  // --- gestures

  private final int slop;
  private int mode;
  private float downX, downY, startAt, lastX, lastY;
  private boolean touching;
  private VelocityTracker speed;
  private App held, dragging;   // pressed for long; then picked up
  private AppIcon heldIcon;

  @Override public boolean dispatchTouchEvent(MotionEvent e) {
    int action = e.getActionMasked();
    lastX = e.getX();
    lastY = e.getY();
    if (action == MotionEvent.ACTION_DOWN) {
      touching = true;
      if (speed != null) speed.recycle();
      speed = VelocityTracker.obtain();
    }
    if (speed != null) speed.addMovement(e);
    if (splash.getVisibility() == VISIBLE || leaving) return true;
    if (widgets.touch(e)) { if (action == MotionEvent.ACTION_UP) touching = false; return true; }
    boolean handled = super.dispatchTouchEvent(e);
    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) { touching = false; held = null; }
    return handled;
  }

  @Override public boolean onInterceptTouchEvent(MotionEvent e) {
    float dx = e.getX() - downX, dy = e.getY() - downY;
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        mode = NONE;
        downX = e.getX();
        downY = e.getY();
        if (install.isOpen() || desk) return false;
        // Catch a tray or drawer that is still moving.
        if (shadeSpring.isRunning() && shadeAt < 0.97f) return begin(SHADE);
        if (shadeAt > 0 && quickSpring.isRunning() && shade.quickAt() > 0.03f && shade.quickAt() < 0.97f) return begin(QUICK);
        if (shadeAt == 0 && drawerSpring.isRunning() && drawerAt < 0.97f) return begin(DRAWER);
        return false;
      case MotionEvent.ACTION_MOVE:
        if (install.isOpen() || desk && held == null) return false;
        if (held != null) {
          if (Math.hypot(dx, dy) <= slop) return false;
          pickUp();
          return true;
        }
        if (popup.isOpen() || Math.abs(dy) <= slop || Math.abs(dy) < Math.abs(dx)) return false;
        if (shadeAt == 0 && drawerAt == 0 && (widgets.isOpen() || page.scrolls(downX, downY))) return false;
        if (shadeAt > 0) {
          if (shade.sizesScroll(downX, downY, dy < 0 ? 1 : -1)) return false;
          if (shade.canGrow() && (dy < 0 ? shade.quickAt() > 0 : shade.growsFrom(downX, downY))) return begin(QUICK);
          return dy < 0 && shade.closesFrom(downX, downY) && begin(SHADE);
        }
        if (over != 0 || shade.getVisibility() == VISIBLE) return false;
        if (dy > 0 && downY <= Math.max(bars.top, look.dp(24))) return begin(SHADE);
        if (drawerAt > 0) return dy > 0 && drawer.dragsFrom(downY - drawer.getTop()) && begin(DRAWER);
        return begin(dy < 0 ? DRAWER : SHADE);
      default:
        return false;
    }
  }

  /** Whether the finger stayed in place. A view also counts a drag that ends inside it as a click. */
  boolean isTap() { return Math.hypot(lastX - downX, lastY - downY) <= slop; }

  private boolean begin(int what) {
    mode = what;
    if (what == SHADE) {
      grabShade();
      shadeSpring.stop();
      startAt = shadeAt;
      closing = false;
    } else if (what == QUICK) {
      quickSpring.stop();
      startAt = shade.quickAt();
    } else {
      drawerSpring.stop();
      startAt = drawerAt;
    }
    downY = lastY;
    return true;
  }

  @Override public boolean onTouchEvent(MotionEvent e) {
    int action = e.getActionMasked();
    boolean up = action == MotionEvent.ACTION_UP, cancel = action == MotionEvent.ACTION_CANCEL;
    if (mode == DRAG) {
      if (up || cancel) endDrag(up);
      else moveDrag();
      return true;
    }
    if (mode == NONE) return onInterceptTouchEvent(e) || action == MotionEvent.ACTION_DOWN;
    int what = mode;
    float range = what == SHADE ? shade.range() : what == QUICK ? shade.growth() : -height * (drawer.sheet ? 1 : 0.92f);
    float p = clamp(startAt + (e.getY() - downY) / range);
    if (!up && !cancel) {
      if (what == SHADE) shadeTo(p); else if (what == QUICK) quickTo(p); else drawerTo(p);
      return true;
    }
    mode = NONE;
    speed.computeCurrentVelocity(1000);
    float v = speed.getYVelocity() / range;
    boolean fling = Math.abs(speed.getYVelocity()) > look.dp(300);
    float to = fling ? (v > 0 ? 1 : 0) : startAt < 0.5f ? (p > 0.3f ? 1 : 0) : (p > 0.7f ? 1 : 0);
    if (what == SHADE) settleShade(to, v); else if (what == QUICK) settleQuick(to, v); else settleDrawer(to, v);
    return true;
  }

  // A trackpad's scroll has a tail; one swipe does one thing.
  private long lastWheel;
  private boolean wheelUsed, wheelAtEdge, wheelAtTop;

  /** Scrolling works like the same movement of a finger. */
  @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
    if (e.getActionMasked() == MotionEvent.ACTION_BUTTON_PRESS) {
      lastX = downX = e.getX();
      lastY = downY = e.getY();
      if (popup.isOpen()) { popup.close(); return true; }
    }
    if (desk) return super.dispatchGenericMotionEvent(e);
    if (e.getActionMasked() != MotionEvent.ACTION_SCROLL) return super.dispatchGenericMotionEvent(e);
    float v = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
    if (install.isOpen()) return super.dispatchGenericMotionEvent(e);
    boolean open = shadeAt > 0, inDrawer = !open && drawerAt > 0;
    long now = SystemClock.uptimeMillis();
    if (now - lastWheel > 300) {
      wheelUsed = false;
      wheelAtTop = shade.growsFrom(e.getX(), e.getY());
      wheelAtEdge = open ? shade.atEnd() : !inDrawer || drawer.atTop();
    }
    lastWheel = now;
    if (wheelUsed || v == 0 || leaving || dragging != null || splash.getVisibility() == VISIBLE) return true;
    if (popup.isOpen()) { popup.close(); wheelUsed = true; }
    else if (!open && !inDrawer && (widgets.isOpen() || page.scrolls(e.getX(), e.getY()))) return super.dispatchGenericMotionEvent(e);
    else if (open && shade.sizesScroll(e.getX(), e.getY(), v < 0 ? 1 : -1)) return super.dispatchGenericMotionEvent(e);
    else if (open && v < 0 && shade.quickAt() > 0) { settleQuick(0, 0); wheelUsed = true; }
    else if (open && v > 0 && shade.canGrow() && wheelAtTop) { settleQuick(1, 0); wheelUsed = true; }
    else if (open && v < 0 && wheelAtEdge) { closeShade(); wheelUsed = true; }
    else if (inDrawer && v > 0 && wheelAtEdge) { closeDrawer(); wheelUsed = true; }
    else if (!open && !inDrawer && shade.getVisibility() != VISIBLE) {
      if (v < 0) openDrawer(false); else openShade();
      wheelUsed = true;
    } else return super.dispatchGenericMotionEvent(e);
    return true;
  }

  // --- dragging an app to another place

  private void pickUp() {
    mode = DRAG;
    dragging = held;
    popup.closeNow();
    if (heldIcon != null && heldIcon.getParent() == page) heldIcon.setAlpha(0);
    if (drawerAt > 0) closeDrawer();
    if (places.onHome(dragging.id) || places.inDock(dragging.id)) {
      removeZone.setVisibility(VISIBLE);
      removeZone.setAlpha(0);
      removeZone.animate().alpha(1).setDuration(150).start();
    }
    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
    moveDrag();
  }

  private boolean overRemove() { return removeZone.getVisibility() == VISIBLE && lastY < removeZone.getBottom() + look.dp(16); }

  private void moveDrag() {
    boolean remove = overRemove();
    removeZone.setBackground(look.round(remove ? look.error : look.container, 24));
    if (remove) page.noAim(); else page.aim(lastX, lastY);
    invalidate();
  }

  private void endDrag(boolean drop) {
    if (dragging == null) return;
    App app = dragging;
    dragging = null;
    mode = NONE;
    if (heldIcon != null) heldIcon.setAlpha(1);
    boolean remove = overRemove();
    removeZone.setVisibility(GONE);
    if (drop && remove) remove(app);
    else if (drop) {
      if (app.shortcut != null && !places.shortcuts().contains(app.id)) {
        if (places.homeHasRoom()) { pinned.add(app); places.also(pinned); page.drop(app); keep(app); }
        else say("There is no room on the home screen");
      } else page.drop(app);
    }
    page.noAim();
    page.bind(shown(), true);
    invalidate();
    float x = lastX, y = lastY;
    if (drop && !remove) getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
      @Override public boolean onPreDraw() {
        getViewTreeObserver().removeOnPreDrawListener(this);
        AppIcon icon = page.iconOf(app.id);
        if (icon == null) return true;
        RectF at = boundsOf(icon);
        icon.setTranslationX(x - at.centerX());
        icon.setTranslationY(y - at.centerY());
        icon.animate().translationX(0).translationY(0).setDuration(260).setInterpolator(new PathInterpolator(0.2f, 0, 0, 1)).start();
        return true;
      }
    });
  }

  private final Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);

  @Override protected void dispatchDraw(Canvas c) {
    super.dispatchDraw(c);
    widgets.draw(c);
    if (dragging == null) return;
    float r = page.icon * 0.56f;
    c.drawBitmap(dragging.info.icon, null, new RectF(lastX - r, lastY - r, lastX + r, lastY + r), smooth);
  }

  // --- typing starts a search

  private void type(CharSequence text) {
    if (install.isOpen() || shadeAt > 0 || popup.isOpen() || widgets.isOpen() || dragging != null || splash.getVisibility() == VISIBLE) return;
    if (drawerAt < 1) openDrawer(true);
    if (drawer.getVisibility() == VISIBLE) drawer.field.requestFocus();
    drawer.field.append(text);
  }

  @Override public boolean dispatchKeyEvent(KeyEvent e) {
    if (super.dispatchKeyEvent(e)) return true;
    int c = e.getUnicodeChar();
    if (e.getAction() != KeyEvent.ACTION_DOWN || c <= ' ' || e.isCtrlPressed() || e.isMetaPressed() || drawer.field.isFocused()) return false;
    type(new String(Character.toChars(c)));
    return true;
  }

  /** Has the focus while no field has, to receive what is typed. */
  private final class Typer extends View {
    Typer(Context context) {
      super(context);
      setFocusable(true);
      setFocusableInTouchMode(true);
      setDefaultFocusHighlightEnabled(false);
      setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    @Override public boolean onCheckIsTextEditor() { return true; }
    @Override public InputConnection onCreateInputConnection(EditorInfo info) {
      info.inputType = EditorInfo.TYPE_CLASS_TEXT;
      info.imeOptions = EditorInfo.IME_ACTION_NONE | EditorInfo.IME_FLAG_NO_FULLSCREEN;
      return new BaseInputConnection(this, false) {
        @Override public boolean commitText(CharSequence text, int cursor) {
          type(text.toString().replace('\n', ' '));
          return true;
        }
      };
    }
  }

  // --- an icon growing into its app

  /** While an app starts, nothing here can be touched. If none has come after a while, the home page is back. */
  private final class Splash extends View {
    private final Runnable over = Launcher.this::backHome;

    Splash(Context context) { super(context); setVisibility(GONE); }

    void start() {
      stop();
      setVisibility(VISIBLE);
      postDelayed(over, 350); // hidden by then, so that the home page is what one comes back to
    }

    void stop() {
      removeCallbacks(over);
      setVisibility(GONE);
    }
  }
}
