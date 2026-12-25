package dev.apkbox.home;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The home page: date, icons, dock and search bar. It works out its own grid from its size. */
final class Page extends ViewGroup {
  private final Launcher launcher;
  private final Look look;
  private final Places places;
  private final LinearLayout glance;
  private final TextView date, note, empty;
  final LinearLayout search;
  private final Map<String, AppIcon> icons = new HashMap<>();
  private final Map<String, Integer> cells = new HashMap<>(); // cell on the page, or -1 - slot in the dock
  private List<App> apps = new ArrayList<>();
  private boolean glanceShown = true;
  private Insets bars = Insets.NONE;
  boolean desk; // a desktop: only icons, as the taskbar has the rest
  int columns = 4, rows = 5, icon;
  int cellWidth, cellHeight;
  private int gridLeft, gridTop, dockLeft, dockTop, dockWidth, dockHeight;
  private int target = Integer.MIN_VALUE; // where a dragged app would land, numbered like cells
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

  Page(Context context, Launcher launcher, Look look, Places places) {
    super(context);
    this.launcher = launcher;
    this.look = look;
    this.places = places;
    setWillNotDraw(false);
    glance = new LinearLayout(context);
    glance.setOrientation(LinearLayout.VERTICAL);
    date = look.text(context, 24, look.label, Look.REGULAR);
    note = look.text(context, 14, Look.alpha(look.label, 0.82f), Look.MEDIUM);
    if (look.labelShadow != 0) for (TextView t : new TextView[] {date, note}) t.setShadowLayer(look.dp(2), 0, look.dp(0.5f), look.labelShadow);
    note.setPadding(0, look.dp(3), 0, 0);
    glance.addView(date);
    glance.addView(note);
    addView(glance);
    empty = look.text(context, 16, look.label, Look.REGULAR);
    empty.setGravity(Gravity.CENTER);
    empty.setLineSpacing(0, 1.2f);
    empty.setText("No apps yet\n\nAdd one in a terminal:\ncapdroid add app.apk");
    empty.setVisibility(GONE);
    addView(empty);

    search = new LinearLayout(context);
    search.setGravity(Gravity.CENTER_VERTICAL);
    search.setPadding(look.dp(18), 0, look.dp(18), 0);
    search.setBackground(launcher.pressable(look.round(look.night ? look.high : look.surface, 27), 27));
    search.setElevation(look.dp(1));
    TextView hint = look.text(context, 16, look.onVariant, Look.REGULAR);
    hint.setText("Search apps");
    hint.setCompoundDrawablesRelativeWithIntrinsicBounds(new Glyph(Glyph.SEARCH, look.onVariant, look.dp(24)), null, null, null);
    hint.setCompoundDrawablePadding(look.dp(12));
    search.addView(hint);
    search.setOnClickListener(v -> launcher.openDrawer(true));
    addView(search);
  }

  void setBars(Insets bars) { this.bars = bars; requestLayout(); }

  void setGlance(String today, String below) {
    if (!today.contentEquals(date.getText())) date.setText(today);
    if (!below.contentEquals(note.getText())) note.setText(below);
  }

  /** On a narrow screen a message takes the place of the date. */
  void showGlance(boolean show) { glanceShown = show; requestLayout(); }

  void bind(List<App> apps, boolean loaded) {
    this.apps = apps;
    empty.setVisibility(apps.isEmpty() && loaded ? VISIBLE : GONE);
    Set<String> wanted = new HashSet<>();
    for (App app : apps) {
      boolean dock = places.inDock(app.id);
      if (!dock && !places.onHome(app.id)) continue;
      wanted.add(app.id);
      AppIcon view = icons.get(app.id);
      if (view != null && (view.getTag() == Boolean.TRUE) != dock) { removeView(view); view = null; }
      if (view == null) {
        view = new AppIcon(getContext(), look, !dock, look.dp(60), true);
        view.setTag(dock);
        launcher.wire(view);
        icons.put(app.id, view);
        addView(view);
      }
      view.bind(app, false);
    }
    icons.entrySet().removeIf(e -> {
      if (wanted.contains(e.getKey())) return false;
      removeView(e.getValue());
      return true;
    });
    requestLayout();
  }

  AppIcon iconOf(String id) { return icons.get(id); }

  @Override protected void onMeasure(int widthSpec, int heightSpec) {
    int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
    setMeasuredDimension(w, h);
    if (w == 0 || h == 0) return;
    search.setVisibility(desk ? GONE : VISIBLE);
    glance.setVisibility(desk ? GONE : VISIBLE);
    int left = bars.left, right = w - bars.right, top = bars.top, bottom = h - bars.bottom;
    boolean wide = (right - left) / look.density >= 600, low = (bottom - top) / look.density < 480;
    icon = look.dp(low ? 54 : wide ? 66 : 62);
    int side = look.dp(wide ? 36 : 14), bar = look.dp(54);
    dockHeight = AppIcon.height(look, icon, false);
    if (wide) { // the search bar shares a row with the dock
      dockTop = bottom - look.dp(low ? 4 : 28) - dockHeight;
      cellWidth = look.dp(low ? 84 : 104);
      dockWidth = cellWidth;
      dockLeft = right - side - Places.DOCK * dockWidth;
      place(search, left + side, dockTop + (dockHeight - bar) / 2, Math.min(look.dp(480), dockLeft - left - side - look.dp(20)), bar);
    } else {
      int y = bottom - look.dp(bars.bottom > 0 ? 14 : 24) - bar;
      place(search, left + look.dp(20), y, right - left - look.dp(40), bar);
      dockTop = y - look.dp(8) - dockHeight;
      dockLeft = left + side;
      dockWidth = (right - left - 2 * side) / Places.DOCK;
    }
    if (desk) dockTop = bottom - look.dp(8);
    int inset = look.dp(wide ? 40 : 26);
    glance.setAlpha(glanceShown || wide ? 1 : 0);
    glance.measure(MeasureSpec.makeMeasureSpec(right - left - 2 * inset, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED);
    int glanceTop = top + look.dp(low ? 4 : 28);
    glance.setTag(new int[] {left + inset, glanceTop});
    gridLeft = left + side;
    gridTop = desk ? top + look.dp(16) : glanceTop + glance.getMeasuredHeight() + look.dp(low ? 2 : 20);
    int width = right - left - 2 * side, height = dockTop - look.dp(low ? 0 : 6) - gridTop, least = AppIcon.height(look, icon, true) + look.dp(2);
    columns = !wide ? 4 : low ? Math.max(4, width / look.dp(80)) : desk ? 11 : width > look.dp(900) ? 8 : 6;
    rows = Math.max(1, Math.min(wide && !low ? 6 : 5, height / Math.max(least, low ? 0 : look.dp(100))));
    cellWidth = width / columns;
    cellHeight = height / rows;
    cells.clear();
    for (int i = 0; i < Places.DOCK; i++) if (places.dockAt(i) != null) cells.put(places.dockAt(i), -1 - i);
    cells.putAll(places.cells(apps, columns, rows));
    for (Map.Entry<String, AppIcon> e : icons.entrySet()) {
      AppIcon v = e.getValue();
      Integer cell = cells.get(e.getKey());
      v.setVisibility(cell == null || desk && cell < 0 ? INVISIBLE : VISIBLE);
      if (cell == null) continue;
      v.setIconSize(icon);
      RectF at = place(cell);
      v.measure(MeasureSpec.makeMeasureSpec((int) at.width(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((int) at.height(), MeasureSpec.EXACTLY));
    }
    for (Map.Entry<Integer, WidgetView> e : guests.entrySet()) {
      int[] at = places.widgetAt(e.getKey());
      WidgetView v = e.getValue();
      v.setVisibility(at == null ? INVISIBLE : VISIBLE);
      if (at == null) continue;
      RectF r = area(at);
      v.sized((int) r.width(), (int) r.height());
      v.measure(MeasureSpec.makeMeasureSpec((int) r.width(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((int) r.height(), MeasureSpec.EXACTLY));
    }
    empty.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED);
  }

  private void place(View v, int x, int y, int w, int h) {
    v.setTag(new int[] {x, y});
    v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
  }

  /** The area of a cell of the page, or of the dock if negative. */
  private RectF place(int cell) {
    float x = cell < 0 ? dockLeft + (-1 - cell) * dockWidth : gridLeft + cell % columns * cellWidth;
    float y = cell < 0 ? dockTop : gridTop + cell / columns * cellHeight;
    return new RectF(x, y, x + (cell < 0 ? dockWidth : cellWidth), y + (cell < 0 ? dockHeight : cellHeight));
  }

  @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
    for (View v : new View[] {search, glance}) {
      int[] at = (int[]) v.getTag();
      if (at != null) v.layout(at[0], at[1], at[0] + v.getMeasuredWidth(), at[1] + v.getMeasuredHeight());
    }
    for (Map.Entry<String, AppIcon> e : icons.entrySet()) {
      Integer cell = cells.get(e.getKey());
      if (cell == null) continue;
      RectF at = place(cell);
      e.getValue().layout((int) at.left, (int) at.top, (int) at.left + e.getValue().getMeasuredWidth(), (int) at.top + e.getValue().getMeasuredHeight());
    }
    for (Map.Entry<Integer, WidgetView> e : guests.entrySet()) {
      int[] cells = places.widgetAt(e.getKey());
      if (cells == null) continue;
      RectF at = area(cells);
      e.getValue().layout((int) at.left, (int) at.top, (int) at.left + e.getValue().getMeasuredWidth(), (int) at.top + e.getValue().getMeasuredHeight());
    }
    int y = gridTop + (dockTop - gridTop - empty.getMeasuredHeight()) / 2;
    empty.layout(gridLeft, y, gridLeft + empty.getMeasuredWidth(), y + empty.getMeasuredHeight());
  }

  // --- widgets

  private final Map<Integer, WidgetView> guests = new HashMap<>();
  private int[] aimed; // where a dragged widget would land
  private boolean aimedWell;

  void bindWidgets() {
    Map<Integer, WidgetView> now = desk ? Map.of() : launcher.widgets.views(); // the desktop has no place for them
    guests.values().removeIf(v -> { if (now.containsValue(v)) return false; removeView(v); return true; });
    now.forEach((id, v) -> { if (guests.put(id, v) != v) addView(v); });
    requestLayout();
  }

  /** The area of a widget: some cells, with a little space around. */
  RectF area(int[] at) {
    float gap = look.dp(4), x = gridLeft + at[0] * cellWidth, y = gridTop + at[1] * cellHeight;
    return new RectF(x + gap, y + gap, x + at[2] * cellWidth - gap, y + at[3] * cellHeight - gap);
  }
  int[] cellsAt(float left, float top, int w, int h) {
    return new int[] {clamp(Math.round((left - gridLeft) / cellWidth), columns - w + 1), clamp(Math.round((top - gridTop) / cellHeight), rows - h + 1), w, h};
  }
  /** The line between cells that is nearest to a point. */
  int lineAt(float x, float y, boolean upright) { return upright ? clamp(Math.round((x - gridLeft) / cellWidth), columns + 1) : clamp(Math.round((y - gridTop) / cellHeight), rows + 1); }
  void aim(int[] at, boolean well) { aimed = at; aimedWell = well; invalidate(); }

  boolean scrolls(float x, float y) {
    for (WidgetView v : guests.values()) {
      if (v.getVisibility() == VISIBLE && x >= v.getLeft() && x < v.getRight() && y >= v.getTop() && y < v.getBottom()) return WidgetView.scrolls(v, x - v.getLeft(), y - v.getTop());
    }
    return false;
  }

  // --- dragging

  void aim(float x, float y) {
    int now;
    if (y > dockTop - look.dp(6) && !desk) now = -1 - clamp((int) ((x - dockLeft) / dockWidth), Places.DOCK);
    else now = clamp((int) ((y - gridTop) / cellHeight), rows) * columns + clamp((int) ((x - gridLeft) / cellWidth), columns);
    if (now != target) { target = now; invalidate(); }
  }
  void noAim() { target = Integer.MIN_VALUE; invalidate(); }
  private static int clamp(int i, int n) { return Math.max(0, Math.min(n - 1, i)); }

  void drop(App app) {
    if (target >= 0 && places.covered(target)) { // a widget stays where it is
      if (app.shortcut != null && !places.onHome(app.id) && !places.inDock(app.id)) places.addToHome(app.id);
    } else if (target != Integer.MIN_VALUE) places.put(app.id, target < 0, target < 0 ? -1 - target : target, columns, rows);
    noAim();
  }

  @Override protected void onDraw(Canvas c) {
    if (aimed != null) {
      paint.setStyle(Paint.Style.FILL);
      paint.setColor(Look.alpha(aimedWell ? look.label : look.error, 0.14f));
      c.drawRoundRect(area(aimed), look.dp(16), look.dp(16), paint);
      paint.setStyle(Paint.Style.STROKE);
      paint.setStrokeWidth(look.dp(2));
      paint.setColor(Look.alpha(aimedWell ? look.label : look.error, 0.6f));
      c.drawRoundRect(area(aimed), look.dp(16), look.dp(16), paint);
    }
    if (target == Integer.MIN_VALUE) return;
    RectF at = place(target);
    boolean dock = target < 0;
    float top = at.top + Math.max(0, (at.height() - AppIcon.height(look, icon, !dock)) / 2) + look.dp(dock ? 8 : 4);
    paint.setStyle(Paint.Style.FILL);
    paint.setColor(Look.alpha(look.label, 0.10f));
    c.drawCircle(at.centerX(), top + icon / 2f, icon * 0.5f, paint);
    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeWidth(look.dp(2));
    paint.setColor(Look.alpha(look.label, 0.6f));
    c.drawCircle(at.centerX(), top + icon / 2f, icon * 0.5f, paint);
  }
}
