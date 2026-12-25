package dev.apkbox.home;

import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What the user keeps on the home page and in the dock. An app is in one of the two or only in the
 * drawer. Each grid size remembers its own cells, because the screen can change shape.
 */
final class Places {
  static final int DOCK = 4, MOST = 20; // MOST: what every screen shape has room for

  private final SharedPreferences prefs;
  private final Set<String> known = new LinkedHashSet<>(), home = new LinkedHashSet<>();
  private final String[] dock = new String[DOCK];
  private final Map<String, Map<String, Integer>> grids = new HashMap<>();
  private Set<String> present = new HashSet<>();
  int wallpaper;

  Places(SharedPreferences prefs) {
    this.prefs = prefs;
    try {
      JSONObject o = new JSONObject(prefs.getString("places", "{}"));
      wallpaper = o.optInt("wallpaper");
      read(o.optJSONArray("known"), known);
      read(o.optJSONArray("home"), home);
      JSONArray d = o.optJSONArray("dock");
      for (int i = 0; d != null && i < DOCK; i++) dock[i] = d.isNull(i) ? null : d.getString(i);
      JSONObject g = o.optJSONObject("grids");
      if (g != null) for (String key : (Iterable<String>) g::keys) {
        Map<String, Integer> cells = new HashMap<>();
        JSONObject from = g.getJSONObject(key);
        for (String id : (Iterable<String>) from::keys) cells.put(id, from.getInt(id));
        grids.put(key, cells);
      }
      JSONObject w = o.optJSONObject("widgets");
      if (w != null) for (String key : (Iterable<String>) w::keys) {
        Map<Integer, int[]> places = new HashMap<>();
        JSONObject from = w.getJSONObject(key);
        for (String id : (Iterable<String>) from::keys) {
          JSONArray at = from.getJSONArray(id);
          places.put(Integer.valueOf(id), new int[] {at.getInt(0), at.getInt(1), at.getInt(2), at.getInt(3)});
          widgets.add(Integer.valueOf(id));
        }
        widgetGrids.put(key, places);
      }
    } catch (JSONException e) { /* start afresh */ }
  }

  private static void read(JSONArray from, Set<String> to) throws JSONException {
    for (int i = 0; from != null && i < from.length(); i++) to.add(from.getString(i));
  }

  void save() {
    try {
      JSONArray d = new JSONArray();
      for (String id : dock) d.put(id == null ? JSONObject.NULL : id);
      JSONObject w = new JSONObject();
      for (Map.Entry<String, Map<Integer, int[]>> grid : widgetGrids.entrySet()) {
        JSONObject places = new JSONObject();
        for (Map.Entry<Integer, int[]> e : grid.getValue().entrySet()) places.put(String.valueOf(e.getKey()), new JSONArray(e.getValue()));
        w.put(grid.getKey(), places);
      }
      prefs.edit().putString("places", new JSONObject().put("widgets", w).put("wallpaper", wallpaper).put("known", new JSONArray(known))
          .put("home", new JSONArray(home)).put("dock", d).put("grids", new JSONObject(grids)).toString()).commit();
    } catch (JSONException e) { throw new IllegalStateException(e); }
  }

  boolean onHome(String id) { return home.contains(id); }
  boolean inDock(String id) { return Arrays.asList(dock).contains(id); }

  /** The app in this place of the dock, if it is still installed. */
  String dockAt(int i) { return dock[i] != null && present.contains(dock[i]) ? dock[i] : null; }
  boolean dockHasRoom() { return freeInDock() >= 0; }
  private int freeInDock() {
    for (int i = 0; i < DOCK; i++) if (dockAt(i) == null) return i;
    return -1;
  }
  boolean homeHasRoom() {
    int taken = shownOnHome();
    if (taken >= MOST) return false;
    for (int[] at : shownWidgets.values()) taken += at[2] * at[3];
    return shownWidgets.isEmpty() || taken < columns * rows;
  }
  private int shownOnHome() {
    int n = 0;
    for (String id : home) if (present.contains(id)) n++;
    return n;
  }

  /** New apps go to the home page. The first time, a few that are easy to recognize go to the dock. */
  void learn(List<App> apps) {
    present = new HashSet<>();
    for (App app : apps) present.add(app.id);
    boolean first = known.isEmpty(), changed = false;
    Set<String> labels = new HashSet<>();
    for (App app : apps) {
      if (!known.add(app.id)) continue;
      changed = true;
      int free = first && app.info.ownIcon && labels.add(app.label()) ? freeInDock() : -1;
      if (free >= 0) dock[free] = app.id;
      else if (homeHasRoom()) home.add(app.id);
    }
    if (changed) save();
  }

  /** The pinned shortcuts among what the user keeps. They have IDs of their own: see Shortcuts. */
  List<String> shortcuts() {
    List<String> out = new ArrayList<>();
    for (String id : home) if (id.startsWith("shortcut:")) out.add(id);
    for (String id : dock) if (id != null && id.startsWith("shortcut:")) out.add(id);
    return out;
  }

  /** These are there as well as the apps. */
  void also(List<App> shortcuts) { for (App each : shortcuts) present.add(each.id); }

  /** The cell of every app on the home page. Apps without one get the lowest rows with enough room. */
  Map<String, Integer> cells(List<App> apps, int columns, int rows) {
    Map<String, Integer> kept = grids.computeIfAbsent(columns + "x" + rows, k -> new HashMap<>()), result = new HashMap<>();
    boolean[] used = new boolean[columns * rows];
    this.columns = columns;
    this.rows = rows;
    List<String> loose = new ArrayList<>();
    for (App app : apps) {
      if (!home.contains(app.id)) continue;
      Integer cell = kept.get(app.id);
      if (cell == null || cell >= used.length || used[cell]) loose.add(app.id);
      else { used[cell] = true; result.put(app.id, cell); }
    }
    // Icons come first: a widget that would leave one without a place is not shown in this grid.
    Map<Integer, int[]> guests = widgetGrids.computeIfAbsent(columns + "x" + rows, k -> new HashMap<>());
    shownWidgets.clear();
    int free = -loose.size();
    for (boolean each : used) if (!each) free++;
    for (int id : widgets) {
      int[] at = guests.get(id);
      if (at == null || at[2] * at[3] > free || !fits(at, used)) continue;
      take(at, used);
      free -= at[2] * at[3];
      shownWidgets.put(id, at);
    }
    settle(loose, used, result, kept, columns);
    boolean moved = false;
    for (int id : widgets) { // those that are new to this grid, or whose place was taken
      if (shownWidgets.containsKey(id)) continue;
      int[] like = guests.get(id);
      for (Map<Integer, int[]> other : widgetGrids.values()) if (like == null) like = other.get(id);
      int[] at = like == null ? null : room(Math.min(columns, like[2]), Math.min(rows, like[3]), used);
      if (at == null) continue;
      take(at, used);
      guests.put(id, at);
      shownWidgets.put(id, at);
      moved = true;
    }
    if (moved) save();
    taken = used;
    return result;
  }

  private void settle(List<String> loose, boolean[] used, Map<String, Integer> result, Map<String, Integer> kept, int columns) {
    if (loose.isEmpty()) return;
    int start = used.length, room = 0;
    while (start > 0 && room < loose.size()) {
      start -= columns;
      for (int i = start; i < start + columns; i++) if (!used[i]) room++;
    }
    for (int i = start, next = 0; i < used.length && next < loose.size(); i++) if (!used[i]) { used[i] = true; result.put(loose.get(next++), i); }
    kept.putAll(result);
    save();
  }

  // Widgets. In each grid they have a left column, a top row, a width and a height.

  private final Set<Integer> widgets = new java.util.TreeSet<>();
  private final Map<String, Map<Integer, int[]>> widgetGrids = new HashMap<>();
  private final Map<Integer, int[]> shownWidgets = new HashMap<>(); // in the present grid
  private boolean[] taken = {};
  private int columns, rows;

  Set<Integer> widgets() { return new java.util.TreeSet<>(widgets); }
  /** Where it is in the present grid, or null if there is no room for it. */
  int[] widgetAt(int id) { return shownWidgets.get(id); }

  private boolean fits(int[] at, boolean[] used) {
    if (at[0] < 0 || at[1] < 0 || at[2] < 1 || at[3] < 1 || at[0] + at[2] > columns || at[1] + at[3] > rows) return false;
    for (int y = at[1]; y < at[1] + at[3]; y++) for (int x = at[0]; x < at[0] + at[2]; x++) if (used[y * columns + x]) return false;
    return true;
  }
  private void take(int[] at, boolean[] used) {
    for (int y = at[1]; y < at[1] + at[3]; y++) for (int x = at[0]; x < at[0] + at[2]; x++) used[y * columns + x] = true;
  }
  private int[] room(int w, int h, boolean[] used) {
    for (int y = 0; y + h <= rows; y++) for (int x = 0; x + w <= columns; x++) {
      int[] at = {x, y, w, h};
      if (fits(at, used)) return at;
    }
    return null;
  }

  int[] room(int w, int h) { return taken.length == 0 ? null : room(w, h, taken); }
  /** Whether nothing else than this widget is there. */
  boolean free(int[] at, int id) {
    boolean[] used = taken.clone();
    int[] own = shownWidgets.get(id);
    if (own != null) for (int y = own[1]; y < own[1] + own[3]; y++) for (int x = own[0]; x < own[0] + own[2]; x++) used[y * columns + x] = false;
    return used.length > 0 && fits(at, used);
  }
  boolean covered(int cell) {
    for (int[] at : shownWidgets.values()) if (cell % columns >= at[0] && cell % columns < at[0] + at[2] && cell / columns >= at[1] && cell / columns < at[1] + at[3]) return true;
    return false;
  }
  void putWidget(int id, int[] at) {
    int[] own = shownWidgets.get(id);
    if (own != null) for (int y = own[1]; y < own[1] + own[3]; y++) for (int x = own[0]; x < own[0] + own[2]; x++) taken[y * columns + x] = false;
    take(at, taken);
    widgets.add(id);
    shownWidgets.put(id, at);
    widgetGrids.computeIfAbsent(columns + "x" + rows, k -> new HashMap<>()).put(id, at);
    save();
  }
  void removeWidget(int id) {
    if (!widgets.remove(id)) return;
    shownWidgets.remove(id);
    for (Map<Integer, int[]> grid : widgetGrids.values()) grid.remove(id);
    save();
  }

  void remove(String id) {
    home.remove(id);
    for (int i = 0; i < DOCK; i++) if (id.equals(dock[i])) dock[i] = null;
    for (Map<String, Integer> cells : grids.values()) cells.remove(id);
    save();
  }
  void addToHome(String id) { remove(id); home.add(id); save(); }
  void addToDock(String id) {
    int free = freeInDock();
    if (free < 0) return;
    remove(id);
    dock[free] = id;
    save();
  }

  /** Drop an app somewhere; whatever is there takes the place the app came from. */
  void put(String id, boolean toDock, int index, int columns, int rows) {
    Map<String, Integer> cells = grids.computeIfAbsent(columns + "x" + rows, k -> new HashMap<>());
    int fromDock = Arrays.asList(dock).indexOf(id);
    Integer fromCell = home.contains(id) ? cells.get(id) : null;
    String other = null;
    if (toDock) other = dockAt(index);
    else for (Map.Entry<String, Integer> e : cells.entrySet())
      if (e.getValue() == index && home.contains(e.getKey()) && present.contains(e.getKey())) other = e.getKey();
    if (id.equals(other)) return;
    remove(id);
    if (other != null) remove(other);
    if (toDock) dock[index] = id;
    else { home.add(id); cells.put(id, index); }
    if (other != null) {
      if (fromDock >= 0) dock[fromDock] = other;
      else {
        home.add(other);
        if (fromCell != null) cells.put(other, fromCell);
      }
    }
    save();
  }
}
