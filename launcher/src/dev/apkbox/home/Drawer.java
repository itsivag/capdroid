package dev.apkbox.home;

import android.content.Context;
import android.graphics.Insets;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/** All apps, with a search field. Covers a phone; a sheet on larger screens. */
final class Drawer extends LinearLayout {
  private final Launcher launcher;
  private final Look look;
  private final View handle;
  private final LinearLayout bar;
  private final ImageView clear;
  private final TextView none;
  final EditText field;
  final GridView list;
  private final Cells cells = new Cells();
  private List<App> apps = new ArrayList<>(), shown = new ArrayList<>();
  private int icon;
  boolean sheet;
  static final int CORNER = 28;

  Drawer(Context context, Launcher launcher, Look look) {
    super(context);
    this.launcher = launcher;
    this.look = look;
    setOrientation(VERTICAL);
    setClickable(true); // nothing behind it can be touched
    setAccessibilityPaneTitle("All apps");

    handle = new View(context);
    handle.setBackground(look.round(look.outline, 2));
    LayoutParams at = new LayoutParams(look.dp(32), look.dp(4));
    at.gravity = Gravity.CENTER_HORIZONTAL;
    at.topMargin = look.dp(12);
    addView(handle, at);

    bar = new LinearLayout(context);
    bar.setGravity(Gravity.CENTER_VERTICAL);
    bar.setBackground(look.round(look.high, 27));
    bar.setPadding(look.dp(18), 0, look.dp(8), 0);
    ImageView lens = new ImageView(context);
    lens.setImageDrawable(new Glyph(Glyph.SEARCH, look.onVariant, look.dp(24)));
    bar.addView(lens);
    field = new EditText(context);
    field.setHint("Search apps");
    field.setSingleLine();
    field.setTextSize(16);
    field.setTypeface(Look.REGULAR);
    field.setTextColor(look.onSurface);
    field.setHintTextColor(look.onVariant);
    field.setHighlightColor(Look.alpha(look.primary, 0.35f));
    field.setBackground(null);
    field.setPadding(look.dp(12), 0, look.dp(8), 0);
    field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
    android.graphics.drawable.GradientDrawable cursor = look.round(look.primary, 1);
    cursor.setSize(look.dp(2), look.dp(20));
    field.setTextCursorDrawable(cursor);
    field.addTextChangedListener(new TextWatcher() {
      public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
      public void onTextChanged(CharSequence s, int a, int b, int c) {}
      public void afterTextChanged(Editable s) { filter(); list.setSelection(0); }
    });
    field.setOnEditorActionListener((v, action, event) -> {
      if ((event == null || event.getAction() == KeyEvent.ACTION_DOWN) && !query().isEmpty() && !shown.isEmpty())
        launcher.open(shown.get(0), iconAt(0));
      return true;
    });
    bar.addView(field, new LayoutParams(0, -1, 1));
    clear = new ImageView(context);
    clear.setImageDrawable(new Glyph(Glyph.CLOSE, look.onVariant, look.dp(22)));
    clear.setPadding(look.dp(10), look.dp(10), look.dp(10), look.dp(10));
    clear.setContentDescription("Clear search");
    clear.setVisibility(INVISIBLE);
    clear.setOnClickListener(v -> field.setText(""));
    bar.addView(clear);
    addView(bar, new LayoutParams(-1, look.dp(54)));

    FrameLayout body = new FrameLayout(context);
    list = new GridView(context);
    list.setSelector(android.R.color.transparent);
    list.setVerticalScrollBarEnabled(false);
    list.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
    list.setClipToPadding(false);
    list.setFocusable(false);
    list.setAdapter(cells);
    body.addView(list, new FrameLayout.LayoutParams(-1, -1));
    none = look.text(context, 16, look.onVariant, Look.REGULAR);
    none.setGravity(Gravity.CENTER_HORIZONTAL);
    none.setPadding(look.dp(24), look.dp(72), look.dp(24), 0);
    body.addView(none, new FrameLayout.LayoutParams(-1, -2));
    addView(body, new LayoutParams(-1, 0, 1));
  }

  /** Fit a screen of this size. */
  void arrange(int w, int h, Insets bars, boolean desk) {
    int inner = w - bars.left - bars.right;
    boolean low = (h - bars.top - bars.bottom) / look.density < 480;
    sheet = inner / look.density >= 600 && !low;
    handle.setVisibility(sheet && !desk ? VISIBLE : GONE);
    FrameLayout.LayoutParams at = (FrameLayout.LayoutParams) getLayoutParams();
    at.width = sheet ? Math.min(inner - look.dp(32), look.dp(840)) : w;
    at.height = sheet ? h - bars.top - look.dp(20) : h;
    at.bottomMargin = 0;
    if (desk) {
      at.width = look.dp(720);
      at.height = Math.min(look.dp(580), h - bars.bottom - look.dp(24));
      at.bottomMargin = bars.bottom + look.dp(12);
    }
    at.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
    setLayoutParams(at);
    int left = sheet ? 0 : bars.left, right = sheet ? 0 : bars.right;
    setPadding(left, sheet ? 0 : bars.top, right, 0);
    android.graphics.drawable.GradientDrawable paper = look.round(look.surface, 0);
    float r = look.dp(CORNER), below = desk ? r : 0;
    paper.setCornerRadii(new float[] {r, r, r, r, below, below, below, below});
    setClipToOutline(desk);
    setOutlineProvider(new android.view.ViewOutlineProvider() {
      @Override public void getOutline(View v, android.graphics.Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r); }
    });
    setBackground(sheet ? paper : null);
    LayoutParams b = (LayoutParams) bar.getLayoutParams();
    b.leftMargin = b.rightMargin = look.dp(sheet ? 28 : 16);
    b.topMargin = look.dp(desk ? 24 : sheet ? 16 : low ? 4 : 10);
    b.height = look.dp(low ? 46 : 54);
    bar.setLayoutParams(b);
    icon = look.dp(low ? 54 : 62);
    int side = look.dp(sheet ? 20 : 12), width = (sheet ? at.width : inner) - 2 * side;
    list.setNumColumns(Math.max(4, width / look.dp(sheet ? 120 : 94)));
    list.setPadding(side, look.dp(low ? 8 : 16), side, (desk ? 0 : bars.bottom) + look.dp(20));
    list.setVerticalSpacing(look.dp(low ? 4 : 14));
    cells.notifyDataSetChanged();
  }

  void bind(List<App> apps) { this.apps = apps; filter(); }

  String query() { return field.getText().toString().trim().toLowerCase(); }

  private void filter() {
    String query = query();
    // Best first: the name starts with it, then a word does, then it is somewhere inside.
    List<List<App>> ranks = new ArrayList<>();
    for (int i = 0; i < 3; i++) ranks.add(new ArrayList<>());
    for (App app : apps) {
      String name = app.label().toLowerCase();
      int rank = name.startsWith(query) ? 0 : name.contains(" " + query) ? 1 : name.contains(query) ? 2 : 3;
      if (rank < 3) ranks.get(rank).add(app);
    }
    shown = new ArrayList<>();
    for (List<App> rank : ranks) shown.addAll(rank);
    none.setText(apps.isEmpty() ? "No apps yet" : "No matching apps");
    none.setVisibility(shown.isEmpty() ? VISIBLE : GONE);
    clear.setVisibility(field.length() == 0 ? INVISIBLE : VISIBLE);
    cells.notifyDataSetChanged();
  }

  private AppIcon iconAt(int i) {
    View v = list.getChildAt(i - list.getFirstVisiblePosition());
    return v instanceof AppIcon ? (AppIcon) v : null;
  }

  boolean atTop() { return !list.canScrollVertically(-1); }

  /** Whether dragging down from here (in this view) moves the drawer rather than the list. */
  boolean dragsFrom(float y) { return atTop() || y < bar.getBottom(); }

  private final class Cells extends BaseAdapter {
    @Override public int getCount() { return shown.size(); }
    @Override public Object getItem(int i) { return shown.get(i); }
    @Override public long getItemId(int i) { return i; }
    @Override public View getView(int i, View old, ViewGroup parent) {
      AppIcon v = (AppIcon) old;
      if (v == null) {
        v = new AppIcon(getContext(), look, true, icon, false);
        launcher.wire(v);
      }
      v.setIconSize(icon);
      // The list keeps notes of its own in the layout parameters, so they must not be replaced.
      int height = AppIcon.height(look, icon, true) + look.dp(6);
      if (v.getLayoutParams() == null) v.setLayoutParams(new AbsListView.LayoutParams(-1, height));
      else v.getLayoutParams().height = height;
      v.bind(shown.get(i), i == 0 && !query().isEmpty());
      return v;
    }
  }
}
