package dev.apkbox.home;

import android.content.Context;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The bar at the bottom of the desktop: all apps, those in the dock, the others that run, and the way to the tray. The window shows it over the apps. */
final class Taskbar extends ViewGroup {
  static final int HEIGHT = 56; // dp, as Desk.taskbar in screen/desktop.swift
  private static final int CELL = 52, ICON = 38;

  private final Launcher launcher;
  private final Look look;
  private final Places places;
  private final ImageView all, bell;
  private final View line, edge;
  private final LinearLayout tray;
  private final TextView time, date, count;
  private final Map<String, AppIcon> icons = new HashMap<>();
  private List<AppIcon> pinned = new ArrayList<>(), others = new ArrayList<>();
  private Locale locale;

  Taskbar(Context context, Launcher launcher, Look look, Places places) {
    super(context);
    this.launcher = launcher;
    this.look = look;
    this.places = places;
    setBackgroundColor(Look.alpha(look.night ? look.surface : look.container, 0.94f));
    setClickable(true); // what is beside the icons is not the wallpaper
    setAccessibilityPaneTitle("Taskbar");
    edge = new View(context);
    edge.setBackgroundColor(Look.alpha(look.outline, 0.25f));
    addView(edge);
    all = new ImageView(context);
    all.setImageDrawable(new Glyph(Glyph.APPS, look.onSurface, look.dp(24)));
    all.setScaleType(ImageView.ScaleType.CENTER);
    all.setBackground(launcher.pressable(look.round(Look.alpha(look.primary, 0.12f), 14), 14));
    all.setContentDescription("All apps");
    all.setOnClickListener(v -> launcher.toggleDrawer());
    addView(all);
    line = new View(context);
    line.setBackground(look.round(Look.alpha(look.outline, 0.6f), 1));
    addView(line);

    tray = new LinearLayout(context);
    tray.setGravity(Gravity.CENTER_VERTICAL);
    tray.setPadding(look.dp(14), 0, look.dp(14), 0);
    tray.setBackground(launcher.pressable(look.round(Look.alpha(look.primary, 0.10f), 20), 20));
    tray.setContentDescription("Notifications and quick settings");
    tray.setOnClickListener(v -> launcher.toggleShade());
    bell = new ImageView(context);
    bell.setImageDrawable(new Glyph(Glyph.BELL, look.onSurface, look.dp(20)));
    tray.addView(bell);
    count = look.text(context, 12, look.onSurface, Look.MEDIUM);
    count.setPadding(look.dp(2), 0, look.dp(10), 0);
    tray.addView(count);
    for (String sign : new String[] {Glyph.WIFI, Glyph.BATTERY}) {
      ImageView v = new ImageView(context);
      v.setImageDrawable(new Glyph(sign, look.onSurface, look.dp(20)));
      v.setPadding(0, 0, look.dp(6), 0);
      tray.addView(v);
    }
    LinearLayout clock = new LinearLayout(context);
    clock.setOrientation(LinearLayout.VERTICAL);
    clock.setGravity(Gravity.RIGHT);
    clock.setPadding(look.dp(6), 0, 0, 0);
    time = look.text(context, 13, look.onSurface, Look.MEDIUM);
    date = look.text(context, 11, look.onVariant, Look.REGULAR);
    for (TextView t : new TextView[] {time, date}) { t.setIncludeFontPadding(false); t.setGravity(Gravity.RIGHT); clock.addView(t); }
    date.setPadding(0, look.dp(3), 0, 0);
    tray.addView(clock);
    addView(tray);
    tick();
  }

  void tick() {
    Date now = new Date();
    Locale locale = getResources().getConfiguration().getLocales().get(0);
    String clock = DateFormat.getTimeFormat(getContext()).format(now);
    if (clock.contentEquals(time.getText()) && locale.equals(this.locale)) return;
    this.locale = locale;
    time.setText(clock);
    date.setText(DateFormat.format(DateFormat.getBestDateTimePattern(locale, "EEEMMMd"), now));
  }

  void bind(List<App> apps, int notes) {
    Map<String, App> byId = new HashMap<>();
    for (App app : apps) byId.put(app.id, app);
    List<AppIcon> pinned = new ArrayList<>(), others = new ArrayList<>();
    for (int i = 0; i < Places.DOCK; i++) if (places.dockAt(i) != null && byId.containsKey(places.dockAt(i))) pinned.add(icon(byId.get(places.dockAt(i))));
    // Those that run keep their places, and new ones come at the end.
    for (AppIcon before : this.others) {
      App app = byId.get(before.app.id);
      if (app != null && app.running && !places.inDock(app.id)) others.add(icon(app));
    }
    for (App app : apps) if (app.running && !places.inDock(app.id) && others.stream().noneMatch(v -> v.app.id.equals(app.id))) others.add(icon(app));
    this.pinned = pinned;
    this.others = others;
    icons.entrySet().removeIf(e -> {
      if (pinned.contains(e.getValue()) || others.contains(e.getValue())) return false;
      removeView(e.getValue());
      return true;
    });
    line.setVisibility(pinned.isEmpty() || others.isEmpty() ? GONE : VISIBLE);
    bell.setVisibility(notes > 0 ? VISIBLE : GONE);
    count.setVisibility(notes > 0 ? VISIBLE : GONE);
    count.setText(String.valueOf(notes));
    requestLayout();
  }

  private AppIcon icon(App app) {
    AppIcon v = icons.computeIfAbsent(app.id, id -> {
      AppIcon made = new AppIcon(getContext(), look, false, look.dp(ICON), false);
      made.task = true;
      made.setTooltipText(app.label());
      launcher.wire(made);
      made.setOnClickListener(w -> launcher.task(made.app));
      addView(made);
      return made;
    });
    v.bind(app, false);
    return v;
  }

  @Override protected void onMeasure(int widthSpec, int heightSpec) {
    int w = MeasureSpec.getSize(widthSpec), h = look.dp(HEIGHT);
    setMeasuredDimension(w, h);
    exactly(edge, w, Math.max(1, look.dp(0.5f)));
    exactly(all, look.dp(44), look.dp(44));
    exactly(line, look.dp(1.5f), look.dp(24));
    tray.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.makeMeasureSpec(look.dp(40), MeasureSpec.EXACTLY));
    for (AppIcon v : icons.values()) exactly(v, look.dp(CELL), h);
  }

  private static void exactly(View v, int w, int h) { v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)); }

  @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
    int w = r - l, h = b - t, cell = look.dp(CELL), gap = look.dp(8), wide = look.dp(17), right = w - look.dp(12) - tray.getMeasuredWidth();
    at(edge, 0, 0);
    at(tray, right, (h - tray.getMeasuredHeight()) / 2);
    boolean both = !pinned.isEmpty() && !others.isEmpty();
    int length = all.getMeasuredWidth() + gap + (pinned.size() + others.size()) * cell + (both ? wide : 0);
    int x = Math.max(look.dp(12), Math.min((w - length) / 2, right - gap - length)); // in the middle, as far as there is room
    at(all, x, (h - all.getMeasuredHeight()) / 2);
    x += all.getMeasuredWidth() + gap;
    for (AppIcon v : pinned) { at(v, x, 0); x += cell; }
    if (both) { at(line, x + wide / 2, (h - line.getMeasuredHeight()) / 2); x += wide; }
    for (AppIcon v : others) {
      v.setVisibility(x + cell <= right ? VISIBLE : INVISIBLE);
      at(v, x, 0);
      x += cell;
    }
  }

  private static void at(View v, int x, int y) { v.layout(x, y, x + v.getMeasuredWidth(), y + v.getMeasuredHeight()); }
}
