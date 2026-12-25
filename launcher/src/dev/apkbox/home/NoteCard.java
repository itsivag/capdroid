package dev.apkbox.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.StaticLayout;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;

/**
 * A card of the tray: one notification, or the heading of an app's group. It is updated in place, and
 * only where something changed, because progress can arrive several times a second while the user
 * scrolls, swipes or types a reply.
 */
final class NoteCard extends LinearLayout {
  private final Shade shade;
  private final Look look;
  private final LinearLayout words, below, buttons;
  private final ImageView badge, thumb, large;
  private final TextView small, title, text, sent, chevron;
  private final TextView[] lines = new TextView[3]; // of a closed group
  private final Bar bar;
  private LinearLayout reply;
  private EditText field;
  private App.Note note;
  private App.Action[] shown = {};
  private String chevronNow = "", measured = "";
  private float topNow = -1, bottomNow = -1;
  private boolean isLong;

  NoteCard(Context context, Shade shade, Look look) {
    super(context);
    this.shade = shade;
    this.look = look;
    setOrientation(VERTICAL);
    setPadding(look.dp(16), look.dp(14), look.dp(8), look.dp(14));
    LinearLayout top = new LinearLayout(context);
    addView(top, new LayoutParams(-1, -2));
    badge = new ImageView(context);
    LayoutParams at = new LayoutParams(look.dp(36), look.dp(36));
    at.rightMargin = look.dp(14);
    top.addView(badge, at);
    words = new LinearLayout(context);
    words.setOrientation(VERTICAL);
    words.setMinimumHeight(look.dp(36));
    words.setGravity(Gravity.CENTER_VERTICAL);
    top.addView(words, new LayoutParams(0, -2, 1));
    small = line(12, look.onVariant, Look.MEDIUM, 0);
    small.setSingleLine();
    title = line(15, look.onSurface, Look.MEDIUM, 2);
    text = line(14, look.onVariant, Look.REGULAR, 1);
    for (int i = 0; i < 3; i++) { lines[i] = line(14, look.onVariant, Look.REGULAR, 3); lines[i].setSingleLine(); }
    bar = new Bar(context);
    at = new LayoutParams(-1, look.dp(4));
    at.topMargin = look.dp(10);
    at.bottomMargin = look.dp(4);
    words.addView(bar, at);
    thumb = picture(10);
    at = new LayoutParams(look.dp(48), look.dp(48));
    at.leftMargin = look.dp(12);
    top.addView(thumb, at);
    chevron = look.text(context, 12, look.onVariant, Look.MEDIUM);
    chevron.setGravity(Gravity.CENTER);
    chevron.setBackground(look.round(look.high, 14));
    at = new LayoutParams(-2, look.dp(28));
    at.leftMargin = look.dp(8);
    at.rightMargin = look.dp(4);
    top.addView(chevron, at);

    below = new LinearLayout(context);
    below.setOrientation(VERTICAL);
    addView(below, new LayoutParams(-1, -2));
    large = picture(14);
    below.addView(large);
    sent = look.text(context, 14, Look.alpha(look.onVariant, 0.65f), Look.REGULAR);
    sent.setMaxLines(3);
    sent.setEllipsize(TextUtils.TruncateAt.END);
    sent.setPadding(0, look.dp(8), look.dp(8), 0);
    below.addView(sent);
    buttons = new LinearLayout(context);
    at = new LayoutParams(-1, look.dp(36));
    at.topMargin = look.dp(12);
    below.addView(buttons, at);
  }

  private TextView line(int sp, int colour, android.graphics.Typeface face, int above) {
    TextView t = look.text(getContext(), sp, colour, face);
    t.setEllipsize(TextUtils.TruncateAt.END);
    t.setPadding(0, look.dp(above), 0, 0);
    words.addView(t);
    return t;
  }

  private ImageView picture(float radius) {
    ImageView v = new ImageView(getContext());
    v.setScaleType(ImageView.ScaleType.CENTER_CROP);
    v.setClipToOutline(true);
    v.setOutlineProvider(new ViewOutlineProvider() {
      @Override public void getOutline(View view, Outline o) { o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), look.dp(radius)); }
    });
    return v;
  }

  // --- changing only what differs

  private static void put(TextView v, CharSequence text) {
    if (!TextUtils.equals(v.getText(), text)) v.setText(text);
    show(v, text.length() > 0);
  }
  private static void show(View v, boolean visible) {
    int now = visible ? VISIBLE : GONE;
    if (v.getVisibility() != now) v.setVisibility(now);
  }
  private static void lines(TextView v, int most) { if (v.getMaxLines() != most) v.setMaxLines(most); }
  private static void image(ImageView v, Bitmap b) {
    if (v.getTag() == b) return;
    v.setTag(b);
    v.setImageBitmap(b);
  }

  private void corners(float top, float bottom) {
    if (top == topNow && bottom == bottomNow) return;
    topNow = top;
    bottomNow = bottom;
    GradientDrawable paper = look.round(look.container, 0);
    float t = look.dp(top), b = look.dp(bottom);
    paper.setCornerRadii(new float[] {t, t, t, t, b, b, b, b});
    setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(Look.alpha(look.onSurface, 0.10f)), paper, null));
  }

  /** The app's small icon, white on a circle in the app's colour; without one, the app's own icon. */
  private void badge(App.Note n) {
    show(badge, true);
    Bitmap b = n.icon == null ? n.app.info.icon : n.icon;
    if (badge.getTag() == b) return;
    image(badge, b);
    int pad = n.icon == null ? 0 : look.dp(8);
    badge.setPadding(pad, pad, pad, pad);
    badge.setColorFilter(n.icon == null ? null : new PorterDuffColorFilter(0xFFFFFFFF, PorterDuff.Mode.SRC_IN));
    badge.setBackground(n.icon == null ? null : look.round(n.app.info.accent, 18));
  }

  private void chevron(boolean open, String count, boolean visible, String key) {
    int now = visible ? VISIBLE : INVISIBLE;
    if (chevron.getVisibility() != now) chevron.setVisibility(now);
    String state = open + count + key;
    if (state.equals(chevronNow)) return;
    chevronNow = state;
    chevron.setText(count);
    chevron.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, new Glyph(open ? Glyph.UP : Glyph.DOWN, look.onVariant, look.dp(18)), null);
    chevron.setPadding(look.dp(count.isEmpty() ? 5 : 9), 0, look.dp(5), 0);
    chevron.setContentDescription(open ? "Collapse" : "Expand");
    chevron.setOnClickListener(v -> shade.setOpen(key, !open));
  }

  private static String ago(long when) {
    if (when <= 0) return "";
    long minutes = (System.currentTimeMillis() - when) / 60000;
    return minutes < 1 ? "now" : minutes < 60 ? minutes + "m" : minutes < 24 * 60 ? minutes / 60 + "h" : minutes / 1440 + "d";
  }

  private void head(String app, long when) {
    String ago = ago(when);
    put(small, app + (app.isEmpty() || ago.isEmpty() ? "" : "  •  ") + ago);
  }

  /** Be the heading of these notifications of one app, which also sums them up while the group is closed. */
  void group(List<App.Note> group, String key, boolean open, float top, float bottom) {
    App.Note first = group.get(0);
    corners(top, bottom);
    badge(first);
    head(first.app.label(), first.when);
    for (View v : new View[] {title, text, bar, thumb, below}) show(v, false);
    for (int i = 0; i < 3; i++) {
      App.Note n = i < group.size() && !open ? group.get(i) : null;
      show(lines[i], n != null);
      if (n == null) continue;
      String all = n.title + (n.title.isEmpty() || n.text.isEmpty() ? "" : "  ") + n.text.replace('\n', ' ');
      if (all.contentEquals(lines[i].getText())) continue;
      android.text.SpannableString s = new android.text.SpannableString(all);
      s.setSpan(new android.text.style.ForegroundColorSpan(look.onSurface), 0, n.title.length(), 0);
      s.setSpan(new android.text.style.TypefaceSpan(Look.MEDIUM), 0, n.title.length(), 0);
      lines[i].setText(s);
    }
    chevron(open, open ? "" : String.valueOf(group.size()), true, key);
    if (note != null || !hasOnClickListeners()) setOnClickListener(v -> chevron.performClick());
    note = null;
  }

  /** Be this notification. In an open group the heading above already names the app. */
  void note(App.Note n, boolean alone, boolean open, float top, float bottom, int width) {
    if (note == null) setOnClickListener(v -> shade.openNote(note));
    note = n;
    corners(top, bottom);
    if (alone) badge(n); else show(badge, false);
    for (TextView line : lines) show(line, false);
    head(alone ? n.app.label() : "", n.when);
    put(title, n.title);
    put(text, n.text);
    lines(title, open ? 4 : 1);
    lines(text, open ? 30 : 2);

    boolean big = open && n.picture != null && n.wide;
    show(thumb, n.picture != null && !big);
    if (n.picture != null) image(big ? large : thumb, n.picture);
    int left = alone ? look.dp(50) : 0, room = width - look.dp(16 + 48) - left - (n.picture != null ? look.dp(60) : 0);
    String state = room + n.title + "\n" + n.text;
    if (!state.equals(measured)) {
      measured = state;
      isLong = title.getPaint().measureText(n.title) > room
          || StaticLayout.Builder.obtain(n.text, 0, n.text.length(), text.getPaint(), room).build().getLineCount() > 2;
    }
    chevron(open, "", isLong || n.actions.length > 0 || n.picture != null && n.wide, n.id);
    bar.set(n.progress, n.busy);

    String answer = shade.answer(n);
    boolean replying = open && shade.isReplying(n);
    show(below, open && (big || n.actions.length > 0) || !answer.isEmpty());
    if (below.getPaddingLeft() != left) below.setPadding(left, 0, 0, 0);
    show(large, big);
    if (big) {
      int w = width - look.dp(16 + 8 + 8) - left;
      int h = Math.min(look.dp(220), Math.round(w * n.picture.getHeight() / (float) n.picture.getWidth()));
      LayoutParams at = (LayoutParams) large.getLayoutParams();
      if (at.width != w || at.height != h) { at.width = w; at.height = h; at.topMargin = look.dp(12); large.setLayoutParams(at); }
    }
    put(sent, answer);
    buttons(n.actions, width - look.dp(16 + 8 + 8) - left);
    show(buttons, open && !replying && n.actions.length > 0);
    if (replying) openField(); else if (reply != null) show(reply, false);
  }

  private void buttons(App.Action[] now, int room) {
    boolean same = now.length == shown.length;
    for (int i = 0; same && i < now.length; i++) same = now[i].title.equals(shown[i].title);
    shown = now;
    if (same) return;
    buttons.removeAllViews();
    float all = 0;
    TextView[] made = new TextView[Math.min(3, now.length)];
    for (int i = 0; i < made.length; i++) {
      int index = i;
      TextView b = made[i] = look.text(getContext(), 14, look.onSecondary, Look.MEDIUM);
      b.setText(now[i].title);
      b.setSingleLine();
      b.setEllipsize(TextUtils.TruncateAt.END);
      b.setGravity(Gravity.CENTER);
      b.setPadding(look.dp(16), 0, look.dp(16), 0);
      b.setBackground(shade.pressable(look.round(look.secondary, 18), 18));
      b.setFocusable(true);
      b.setOnClickListener(v -> shade.act(note, index));
      all += b.getPaint().measureText(now[i].title) + look.dp(32 + 8);
    }
    for (TextView b : made) {
      LayoutParams at = all > room ? new LayoutParams(0, -1, 1) : new LayoutParams(-2, -1);
      if (buttons.getChildCount() > 0) at.leftMargin = look.dp(8);
      if (all > room) b.setPadding(look.dp(8), 0, look.dp(8), 0);
      buttons.addView(b, at);
    }
  }

  // --- replying

  private void openField() {
    if (reply == null) {
      reply = new LinearLayout(getContext());
      reply.setGravity(Gravity.CENTER_VERTICAL);
      reply.setBackground(look.round(look.high, 24));
      reply.setPadding(look.dp(16), 0, look.dp(2), 0);
      field = new EditText(getContext());
      field.setSingleLine();
      field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
      field.setImeOptions(EditorInfo.IME_ACTION_SEND);
      field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(900)}); // what fits in one line of the log
      field.setSaveEnabled(false);
      field.setTextSize(15);
      field.setTypeface(Look.REGULAR);
      field.setTextColor(look.onSurface);
      field.setHintTextColor(look.onVariant);
      field.setHighlightColor(Look.alpha(look.primary, 0.35f));
      GradientDrawable cursor = look.round(look.primary, 1);
      cursor.setSize(look.dp(2), look.dp(18));
      field.setTextCursorDrawable(cursor);
      field.setBackground(null);
      field.setPadding(0, 0, 0, 0);
      field.addTextChangedListener(new TextWatcher() {
        public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
        public void onTextChanged(CharSequence s, int a, int b, int c) {}
        public void afterTextChanged(Editable s) { shade.draft(s.toString()); }
      });
      field.setOnEditorActionListener((v, action, event) -> {
        if (event == null || event.getAction() == KeyEvent.ACTION_DOWN) shade.sendReply(note);
        return true;
      });
      reply.addView(field, new LayoutParams(0, -1, 1));
      ImageView send = new ImageView(getContext());
      send.setImageDrawable(new Glyph(Glyph.SEND, look.primary, look.dp(22)));
      send.setPadding(look.dp(11), look.dp(11), look.dp(11), look.dp(11));
      send.setContentDescription("Send");
      send.setBackground(shade.pressable(null, 22));
      send.setOnClickListener(v -> shade.sendReply(note));
      reply.addView(send);
      LayoutParams at = new LayoutParams(-1, look.dp(46));
      at.topMargin = look.dp(12);
      at.rightMargin = look.dp(8);
      below.addView(reply, at);
      reply.setVisibility(GONE);
    }
    if (reply.getVisibility() == VISIBLE) return;
    reply.setVisibility(VISIBLE);
    field.setHint(shade.replyHint(note));
    field.setText(shade.draft());
    field.setSelection(field.length());
    field.requestFocus();
  }

  /** Progress. Moves by itself only while the end is not known, and slowly, to keep the window cheap. */
  private final class Bar extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float value = -1;
    private boolean busy;

    Bar(Context context) { super(context); setVisibility(GONE); }

    void set(float value, boolean busy) {
      if (value == this.value && busy == this.busy) return;
      this.value = value;
      this.busy = busy;
      show(this, busy || value >= 0);
      setStateDescription(busy ? "In progress" : Math.round(value * 100) + "%");
      invalidate();
    }

    @Override protected void onDraw(Canvas c) {
      float w = getWidth(), h = getHeight(), r = h / 2;
      paint.setColor(look.secondary);
      c.drawRoundRect(0, 0, w, h, r, r, paint);
      paint.setColor(look.primary);
      if (!busy) {
        if (value > 0) c.drawRoundRect(0, 0, Math.max(h, w * Math.min(1, value)), h, r, r, paint);
        return;
      }
      float t = SystemClock.uptimeMillis() % 1500 / 1500f, from = w * (t * 1.4f - 0.4f);
      c.drawRoundRect(Math.max(0, from), 0, Math.min(w, from + w * 0.4f), h, r, r, paint);
      if (shade.isOpen()) postInvalidateDelayed(45);
    }
  }
}
