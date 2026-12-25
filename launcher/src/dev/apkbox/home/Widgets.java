package dev.apkbox.home;

import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.util.Log;
import android.util.SizeF;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The widgets on the home page: adding, moving, resizing and removing them. The service behind it is the bridge's Widgets.java. */
final class Widgets {
  private static final int HOST = 1, SETUP = 71, AGAIN = 72;
  private static Host host; // one for the process, whereas views come and go with the wallpaper
  private static int waiting; // the ID of a widget that the user is setting up
  private static int[] waitingAt;

  private static final class Host extends AppWidgetHost {
    Host(Context context) { super(context.getApplicationContext(), HOST); }
    @Override protected AppWidgetHostView onCreateView(Context context, int id, AppWidgetProviderInfo info) { return new WidgetView(context); }
    @Override public void onAppWidgetRemoved(int id) { if (Guests.home != null) Guests.home.launcher().widgets.gone(id); }
    @Override protected void onProvidersChanged() { if (Guests.home != null) Guests.home.launcher().widgets.providers(); }
  }

  private final HomeActivity activity;
  private final Launcher launcher;
  private final Look look;
  private final Places places;
  private final Page page;
  final AppWidgetManager manager;
  final FrameLayout layer; // the list of widgets, or the frame around one
  private WidgetSheet sheet;
  private Frame frame;

  Widgets(HomeActivity activity, Launcher launcher, Look look, Places places, Page page) {
    this.activity = activity;
    this.launcher = launcher;
    this.look = look;
    this.places = places;
    this.page = page;
    manager = AppWidgetManager.getInstance(activity);
    layer = new FrameLayout(activity);
    launcher.addView(layer, new FrameLayout.LayoutParams(-1, -1));
    if (host == null && manager != null) try {
      manager.isRequestPinAppWidgetSupported(); // the first question wakes the service, which then says that this phone has widgets
      host = new Host(activity);
      host.startListening();
      tidy();
    } catch (RuntimeException e) { Log.w(HomeActivity.TAG, "no widgets", e); }
  }

  boolean work() { return host != null; }

  /** IDs without a place are left from a setup that was never finished, and places without an ID from a lost file. */
  private void tidy() {
    List<Integer> there = new ArrayList<>();
    for (int id : host.getAppWidgetIds()) {
      if (places.widgets().contains(id)) there.add(id); else host.deleteAppWidgetId(id);
    }
    for (int id : places.widgets()) if (!there.contains(id)) places.removeWidget(id);
  }

  // --- the views

  private final Map<Integer, WidgetView> views = new HashMap<>();

  /** The views of all widgets whose app is there. */
  Map<Integer, WidgetView> views() {
    views.keySet().retainAll(places.widgets());
    for (int id : places.widgets()) {
      if (views.containsKey(id) || host == null) continue;
      try {
        AppWidgetProviderInfo info = manager.getAppWidgetInfo(id);
        if (info == null) continue;
        WidgetView view = (WidgetView) host.createView(activity, id, info);
        view.setPadding(0, 0, 0, 0);
        view.onHold = () -> hold(view, info);
        view.setContentDescription(info.loadLabel(activity.getPackageManager()));
        views.put(id, view);
      } catch (RuntimeException e) { Log.w(HomeActivity.TAG, "cannot show widget " + id, e); }
    }
    return views;
  }

  private void gone(int id) {
    places.removeWidget(id);
    closeFrame();
    page.bindWidgets();
  }

  private void providers() {
    page.bindWidgets();
    if (sheet != null) sheet.load();
  }

  // --- sizes

  /** How many cells a length takes, which is at least one. */
  private static int cells(int length, int cell, int most) { return Math.max(1, Math.min(most, (int) Math.ceil(length / (double) cell))); }

  int[] span(AppWidgetProviderInfo info) {
    return new int[] {info.targetCellWidth > 0 ? Math.min(info.targetCellWidth, page.columns) : cells(info.minWidth, page.cellWidth, page.columns),
        info.targetCellHeight > 0 ? Math.min(info.targetCellHeight, page.rows) : cells(info.minHeight, page.cellHeight, page.rows)};
  }

  /** The fewest and the most cells: columns, rows, columns, rows. */
  private int[] limits(AppWidgetProviderInfo info) {
    int[] span = span(info);
    boolean wide = (info.resizeMode & AppWidgetProviderInfo.RESIZE_HORIZONTAL) != 0, high = (info.resizeMode & AppWidgetProviderInfo.RESIZE_VERTICAL) != 0;
    return new int[] {wide && info.minResizeWidth > 0 ? Math.min(span[0], cells(info.minResizeWidth, page.cellWidth, page.columns)) : span[0],
        high && info.minResizeHeight > 0 ? Math.min(span[1], cells(info.minResizeHeight, page.cellHeight, page.rows)) : span[1],
        !wide ? span[0] : info.maxResizeWidth <= 0 ? page.columns : Math.max(span[0], Math.min(page.columns, info.maxResizeWidth / page.cellWidth)),
        !high ? span[1] : info.maxResizeHeight <= 0 ? page.rows : Math.max(span[1], Math.min(page.rows, info.maxResizeHeight / page.cellHeight))};
  }

  // --- adding and removing

  /** Returns the ID, or 0 if it did not work. `at` is null for the first place with room. */
  int add(AppWidgetProviderInfo info, int[] at, Bundle extras, boolean setup) {
    int[] span = span(info), least = limits(info);
    if (at == null) at = places.room(span[0], span[1]);
    if (at == null) at = places.room(least[0], least[1]);
    if (at == null) { launcher.say("There is no room on the home screen"); return 0; }
    int id = host.allocateAppWidgetId();
    Bundle options = extras == null ? new Bundle() : new Bundle(extras);
    RectF r = page.area(at);
    int w = Math.round(r.width() / look.density), h = Math.round(r.height() / look.density);
    options.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, w);
    options.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, w);
    options.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, h);
    options.putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, h);
    options.putParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, new ArrayList<>(List.of(new SizeF(w, h))));
    if (!manager.bindAppWidgetIdIfAllowed(id, info.provider, options)) {
      Log.w(HomeActivity.TAG, "widget " + id + " of " + info.provider + " was refused");
      host.deleteAppWidgetId(id);
      launcher.say("This widget cannot be added");
      return 0;
    }
    int optional = AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL | AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE;
    if (!setup || info.configure == null || (info.widgetFeatures & optional) == optional) { place(id, at); return id; }
    if (waiting != 0) host.deleteAppWidgetId(waiting);
    waiting = id;
    waitingAt = at;
    if (!configure(info, id, SETUP)) { host.deleteAppWidgetId(id); waiting = 0; return 0; }
    return id;
  }

  private boolean configure(AppWidgetProviderInfo info, int id, int request) {
    try {
      activity.startActivityForResult(new Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).setComponent(info.configure).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id), request);
      return true;
    } catch (RuntimeException e) {
      Log.w(HomeActivity.TAG, "cannot set up the widget", e);
      launcher.say("This widget cannot be set up");
      return false;
    }
  }

  void result(int request, int result) {
    if (request != SETUP || waiting == 0) return;
    int id = waiting;
    waiting = 0;
    if (result != android.app.Activity.RESULT_OK) { host.deleteAppWidgetId(id); return; }
    if (!places.free(waitingAt, 0)) waitingAt = places.room(waitingAt[2], waitingAt[3]); // something came in the meantime
    if (waitingAt == null) { host.deleteAppWidgetId(id); launcher.say("There is no room on the home screen"); }
    else place(id, waitingAt);
  }

  private void place(int id, int[] at) {
    places.putWidget(id, at);
    page.bindWidgets();
  }

  private void remove(int id) {
    host.deleteAppWidgetId(id);
    gone(id);
  }

  // --- a long press: a menu, or dragging

  private AppWidgetProviderInfo held;
  private int heldId;
  private int[] heldSpan, target;
  private Bitmap picture;
  private float pictureWidth, pictureHeight, fromX, fromY, x, y;
  private boolean silent, moving;

  private void hold(WidgetView view, AppWidgetProviderInfo info) {
    if (launcher.busy()) return;
    int id = view.getAppWidgetId();
    int[] at = places.widgetAt(id), least = limits(info);
    if (at == null) return;
    launcher.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    lift(info, id, new int[] {at[2], at[3]}, view);
    List<Object[]> rows = new ArrayList<>();
    if (info.configure != null && (info.widgetFeatures & AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE) != 0) rows.add(new Object[] {Glyph.PICTURE, "Widget settings", (Runnable) () -> configure(info, id, AGAIN)});
    if (least[0] != least[2] || least[1] != least[3]) rows.add(new Object[] {Glyph.SCREENS, "Resize", (Runnable) () -> resize(id, least)});
    rows.add(new Object[] {Glyph.REMOVE, "Remove", (Runnable) () -> remove(id)});
    launcher.menu(rows, page.area(at));
  }

  /** The finger holds a widget, which it may drag from here on. `id` is 0 for one from the list. */
  void lift(AppWidgetProviderInfo info, int id, int[] span, View looks) {
    if (looks.getWidth() == 0 || looks.getHeight() == 0) return;
    held = info;
    heldId = id;
    heldSpan = span;
    silent = moving = false;
    fromX = launcher.fingerX();
    fromY = launcher.fingerY();
    picture = Bitmap.createBitmap(looks.getWidth(), looks.getHeight(), Bitmap.Config.ARGB_8888);
    try { looks.draw(new Canvas(picture)); } catch (RuntimeException e) { Log.w(HomeActivity.TAG, "a widget without a picture: " + e); }
    RectF room = page.area(new int[] {0, 0, span[0], span[1]});
    float scale = id != 0 ? 1 : Math.min(room.width() / picture.getWidth(), room.height() / picture.getHeight());
    pictureWidth = picture.getWidth() * scale;
    pictureHeight = picture.getHeight() * scale;
  }

  /** Takes all touches while a widget is held. */
  boolean touch(MotionEvent e) {
    if (held == null) return false;
    x = e.getX();
    y = e.getY();
    int action = e.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN) { drop(false); return false; } // the end got lost
    if (!silent) { // what is below must not take this for a tap
      silent = true;
      MotionEvent cancel = MotionEvent.obtain(e);
      cancel.setAction(MotionEvent.ACTION_CANCEL);
      launcher.toViews(cancel);
      cancel.recycle();
    }
    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) { drop(action == MotionEvent.ACTION_UP); return true; }
    if (!moving && Math.hypot(x - fromX, y - fromY) > ViewConfiguration.get(activity).getScaledTouchSlop()) {
      moving = true;
      launcher.closeMenu();
      closeSheet();
      if (heldId != 0) { views.get(heldId).setAlpha(0); launcher.showRemove(true); }
    }
    if (moving) {
      if (heldId != 0 && launcher.aimRemove()) target = null;
      else target = page.cellsAt(x - pictureWidth / 2, y - pictureHeight / 2, heldSpan[0], heldSpan[1]);
      page.aim(target, target != null && places.free(target, heldId));
      launcher.invalidate();
    }
    return true;
  }

  private void drop(boolean here) {
    AppWidgetProviderInfo info = held;
    int id = heldId;
    int[] at = target;
    boolean remove = moving && here && id != 0 && launcher.aimRemove(), was = moving;
    held = null;
    target = null;
    picture = null;
    moving = false;
    page.aim(null, false);
    launcher.showRemove(false);
    launcher.invalidate();
    if (id != 0 && views.get(id) != null) views.get(id).setAlpha(1);
    if (!was || !here) return;
    if (remove) remove(id);
    else if (at == null) return;
    else if (!places.free(at, id)) launcher.say("There is no room here");
    else if (id == 0) add(info, at, null, true);
    else place(id, at);
  }

  private final Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);

  void draw(Canvas c) {
    if (!moving || picture == null) return;
    smooth.setAlpha(220);
    c.drawBitmap(picture, null, new RectF(x - pictureWidth / 2, y - pictureHeight / 2, x + pictureWidth / 2, y + pictureHeight / 2), smooth);
  }

  // --- the list and the frame

  void openSheet() {
    closeFrame();
    sheet = new WidgetSheet(activity, launcher, look, this);
    layer.addView(sheet, new FrameLayout.LayoutParams(-1, -1));
  }
  void closeSheet() { if (sheet != null) { layer.removeView(sheet); sheet = null; } }

  private void resize(int id, int[] limits) {
    closeFrame();
    if (places.widgetAt(id) == null) return;
    frame = new Frame(id, limits);
    layer.addView(frame, new FrameLayout.LayoutParams(-1, -1));
  }
  private void closeFrame() { if (frame != null) { layer.removeView(frame); frame = null; } }

  boolean isOpen() { return sheet != null || frame != null; }
  /** Returns whether there was something to close. */
  boolean back() {
    boolean open = isOpen() || moving;
    drop(false);
    closeSheet();
    closeFrame();
    return open;
  }

  /** Four handles around a widget. */
  private final class Frame extends View {
    private final int id;
    private final int[] limits;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int side = -1; // left, top, right, bottom

    Frame(int id, int[] limits) {
      super(activity);
      this.id = id;
      this.limits = limits;
      setContentDescription("Drag a handle to resize the widget");
    }

    private float[] handle(int side) {
      RectF r = page.area(places.widgetAt(id));
      return new float[] {side == 0 ? r.left : side == 2 ? r.right : r.centerX(), side == 1 ? r.top : side == 3 ? r.bottom : r.centerY()};
    }
    private boolean moves(int side) { return limits[side % 2] != limits[side % 2 + 2]; }

    @Override protected void onDraw(Canvas c) {
      int[] at = places.widgetAt(id);
      if (at == null) return;
      paint.setStyle(Paint.Style.STROKE);
      paint.setStrokeWidth(look.dp(2));
      paint.setColor(look.primary);
      c.drawRoundRect(page.area(at), look.dp(16), look.dp(16), paint);
      paint.setStyle(Paint.Style.FILL);
      for (int i = 0; i < 4; i++) if (moves(i)) c.drawCircle(handle(i)[0], handle(i)[1], look.dp(7), paint);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
      int[] at = places.widgetAt(id);
      if (at == null) { closeFrame(); return true; }
      switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          side = -1;
          for (int i = 0; i < 4; i++) if (moves(i) && Math.hypot(e.getX() - handle(i)[0], e.getY() - handle(i)[1]) < look.dp(28)) side = i;
          return true;
        case MotionEvent.ACTION_MOVE: {
          if (side < 0) return true;
          int axis = side % 2, line = page.lineAt(e.getX(), e.getY(), axis == 0), end = at[axis] + at[axis + 2];
          int[] now = at.clone();
          if (side < 2) { now[axis] = Math.max(end - limits[axis + 2], Math.min(line, end - limits[axis])); now[axis + 2] = end - now[axis]; }
          else now[axis + 2] = Math.max(limits[axis], Math.min(limits[axis + 2], line - at[axis]));
          if (java.util.Arrays.equals(now, at) || !places.free(now, id)) return true;
          places.putWidget(id, now);
          page.requestLayout();
          invalidate();
          return true;
        }
        case MotionEvent.ACTION_UP: if (side < 0) closeFrame(); return true;
        default: return true;
      }
    }
  }
}
