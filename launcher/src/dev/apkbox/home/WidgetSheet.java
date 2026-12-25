package dev.apkbox.home;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProviderInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RemoteViews;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** All widgets that apps offer. A tap offers to add one, a long press takes it to the home page. */
final class WidgetSheet extends FrameLayout {
  private static final class Offer { AppWidgetProviderInfo info; CharSequence label, about; Drawable icon, image; RemoteViews views; }

  private final HomeActivity activity;
  private final Launcher launcher;
  private final Look look;
  private final Widgets widgets;
  private final LinearLayout list;
  private View added; // the button that is shown now

  WidgetSheet(HomeActivity activity, Launcher launcher, Look look, Widgets widgets) {
    super(activity);
    this.activity = activity;
    this.launcher = launcher;
    this.look = look;
    this.widgets = widgets;
    setBackgroundColor(0x52000000);
    setOnClickListener(v -> widgets.closeSheet());
    LinearLayout panel = new LinearLayout(activity);
    panel.setOrientation(LinearLayout.VERTICAL);
    panel.setClickable(true);
    android.graphics.drawable.GradientDrawable paper = look.round(look.container, 0);
    float r = look.dp(28);
    paper.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
    panel.setBackground(paper);
    TextView title = look.text(activity, 22, look.onSurface, Look.REGULAR);
    title.setText("Widgets");
    title.setGravity(Gravity.CENTER);
    title.setPadding(0, look.dp(22), 0, look.dp(14));
    panel.addView(title);
    list = new LinearLayout(activity);
    list.setOrientation(LinearLayout.VERTICAL);
    list.setPadding(look.dp(16), 0, look.dp(16), launcher.bars().bottom + look.dp(20));
    ScrollView scroll = new ScrollView(activity);
    scroll.setVerticalScrollBarEnabled(false);
    scroll.addView(list);
    panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    LayoutParams at = new LayoutParams(Math.min(launcher.getWidth(), look.dp(600)), -1, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    at.topMargin = launcher.bars().top + look.dp(launcher.getHeight() / look.density < 480 ? 8 : 72);
    addView(panel, at);
    panel.setTranslationY(launcher.getHeight() / 2f);
    panel.animate().translationY(0).setDuration(260).setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0, 0, 1));
    load();
  }

  void load() {
    activity.work(() -> { // labels and pictures come from the apps' files
      PackageManager packages = activity.getPackageManager();
      Map<String, List<Offer>> apps = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
      try {
        for (AppWidgetProviderInfo info : widgets.manager.getInstalledProviders()) {
          if ((info.widgetFeatures & AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER) != 0) continue;
          try {
            Offer it = new Offer();
            it.info = info;
            it.label = info.loadLabel(packages);
            it.about = info.loadDescription(activity);
            String app = info.provider.getPackageName();
            android.content.pm.ApplicationInfo of = packages.getApplicationInfo(app, 0);
            it.icon = of.loadIcon(packages);
            it.views = widgets.manager.getWidgetPreview(info.provider, null, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN);
            if (it.views == null && info.previewLayout != 0) it.views = new RemoteViews(app, info.previewLayout);
            if (it.views == null && info.previewImage != 0) it.image = info.loadPreviewImage(activity, 0);
            apps.computeIfAbsent(of.loadLabel(packages) + "\n" + app, k -> new ArrayList<>()).add(it);
          } catch (Exception e) { Log.w(HomeActivity.TAG, "cannot offer " + info.provider + ": " + e); }
        }
      } catch (RuntimeException e) { Log.w(HomeActivity.TAG, "no list of widgets", e); }
      post(() -> show(apps));
    });
  }

  private void show(Map<String, List<Offer>> apps) {
    list.removeAllViews();
    added = null;
    if (apps.isEmpty()) {
      TextView none = look.text(activity, 15, look.onVariant, Look.REGULAR);
      none.setText("No app has widgets");
      none.setGravity(Gravity.CENTER);
      none.setPadding(0, look.dp(60), 0, 0);
      list.addView(none);
    }
    for (Map.Entry<String, List<Offer>> app : apps.entrySet()) {
      LinearLayout card = new LinearLayout(activity);
      card.setOrientation(LinearLayout.VERTICAL);
      card.setBackground(look.round(look.surface, 24));
      card.setPadding(look.dp(16), look.dp(14), look.dp(16), look.dp(18));
      TextView name = look.text(activity, 16, look.onSurface, Look.MEDIUM);
      name.setText(app.getKey().substring(0, app.getKey().lastIndexOf('\n')));
      Drawable icon = app.getValue().get(0).icon;
      icon.setBounds(0, 0, look.dp(32), look.dp(32));
      name.setCompoundDrawablesRelative(icon, null, null, null);
      name.setCompoundDrawablePadding(look.dp(12));
      name.setGravity(Gravity.CENTER_VERTICAL);
      card.addView(name);
      for (Offer each : app.getValue()) card.addView(offer(each));
      LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-1, -2);
      at.bottomMargin = look.dp(8);
      list.addView(card, at);
    }
  }

  private View offer(Offer of) {
    int[] span = widgets.span(of.info);
    LinearLayout box = new LinearLayout(activity);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setGravity(Gravity.CENTER_HORIZONTAL);
    box.setPadding(0, look.dp(16), 0, 0);
    View preview = preview(of, span);
    box.addView(preview);
    TextView name = look.text(activity, 14, look.onSurface, Look.MEDIUM), size = look.text(activity, 13, look.onVariant, Look.REGULAR);
    name.setText(of.label);
    name.setPadding(0, look.dp(10), 0, 0);
    size.setText(span[0] + " × " + span[1]);
    box.addView(name, new LinearLayout.LayoutParams(-2, -2));
    box.addView(size, new LinearLayout.LayoutParams(-2, -2));
    if (of.about != null && of.about.length() > 0) {
      TextView about = look.text(activity, 13, look.onVariant, Look.REGULAR);
      about.setText(of.about);
      about.setGravity(Gravity.CENTER);
      box.addView(about, new LinearLayout.LayoutParams(-2, -2));
    }
    TextView add = look.text(activity, 14, look.onPrimary, Look.MEDIUM);
    add.setText("Add");
    add.setGravity(Gravity.CENTER);
    add.setPadding(look.dp(24), look.dp(9), look.dp(24), look.dp(9));
    add.setBackground(launcher.pressable(look.round(look.primary, 20), 20));
    add.setVisibility(GONE);
    add.setOnClickListener(v -> { widgets.closeSheet(); widgets.add(of.info, null, null, true); });
    LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(-2, -2);
    at.topMargin = look.dp(10);
    box.addView(add, at);
    box.setContentDescription(of.label + ", " + span[0] + " by " + span[1]);
    box.setOnClickListener(v -> {
      if (added != null) added.setVisibility(GONE);
      added = add;
      add.setVisibility(VISIBLE);
    });
    box.setOnLongClickListener(v -> { widgets.lift(of.info, 0, span, preview); return true; });
    return box;
  }

  /** As large as on the home page, or as much smaller as it must be. */
  private View preview(Offer of, int[] span) {
    Page page = launcher.page();
    int w = span[0] * page.cellWidth - look.dp(8), h = span[1] * page.cellHeight - look.dp(8);
    float scale = Math.min(1, Math.min(look.dp(270) / (float) w, look.dp(200) / (float) h));
    FrameLayout frame = new FrameLayout(activity) {
      @Override public boolean onInterceptTouchEvent(MotionEvent e) { return true; } // only a picture
    };
    int width = Math.round(w * scale), height = Math.round(h * scale);
    if (of.views != null) {
      WidgetView view = new WidgetView(activity);
      view.setAppWidget(AppWidgetManager.INVALID_APPWIDGET_ID, of.info);
      view.setPadding(0, 0, 0, 0);
      view.updateAppWidget(of.views);
      view.setPivotX(0);
      view.setPivotY(0);
      view.setScaleX(scale);
      view.setScaleY(scale);
      frame.addView(view, new LayoutParams(w, h));
      frame.setClipChildren(false);
    } else {
      ImageView image = new ImageView(activity);
      image.setScaleType(of.image != null ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_INSIDE);
      image.setImageDrawable(of.image != null ? of.image : of.icon.getConstantState() != null ? of.icon.getConstantState().newDrawable() : of.icon);
      if (of.image == null) image.setBackground(look.round(look.high, 16));
      frame.addView(image, new LayoutParams(-1, -1));
    }
    frame.setLayoutParams(new LinearLayout.LayoutParams(width, height));
    return frame;
  }
}
