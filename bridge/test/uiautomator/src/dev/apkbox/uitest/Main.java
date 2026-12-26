package dev.apkbox.uitest;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Bundle;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.webkit.WebView;
import android.widget.*;

public class Main extends Activity {
    private TextView title;
    private int taps;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout all = new LinearLayout(this);
        all.setOrientation(LinearLayout.VERTICAL);
        all.setFitsSystemWindows(true);
        title = add(all, new TextView(this), R.id.title, 28);
        title.setText("a<b> & \"c\" 'd' \u00fc \ud83d\ude00 x\u0001y\nz");
        EditText name = add(all, new EditText(this), R.id.name, 44);
        name.setHint("Your name");
        EditText secret = add(all, new EditText(this), R.id.secret, 44);
        secret.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        secret.setText("hunter2");
        LinearLayout line = add(all, new LinearLayout(this), View.NO_ID, 48);
        CheckBox check = add(line, new CheckBox(this), R.id.check, 48);
        check.setText("Ready");
        check.setChecked(true);
        button(line, R.id.go, "Count", v -> title.setText("tapped " + ++taps));
        button(line, R.id.ask, "Ask", v -> new AlertDialog.Builder(this).setTitle("Sure?").setMessage("A dialog on top")
                .setPositiveButton("Yes", (d, w) -> title.setText("confirmed")).show());
        button(line, R.id.off, "Off", v -> {}).setEnabled(false);
        ImageView picture = add(all, new ImageView(this), R.id.picture, 24);
        picture.setImageResource(android.R.drawable.star_on);
        picture.setContentDescription("A star");
        ListView list = add(all, new ListView(this), R.id.list, 130);
        list.setAdapter(new BaseAdapter() {
            public int getCount() { return 30; }
            public Object getItem(int i) { return i; }
            public long getItemId(int i) { return i; }
            public View getView(int i, View old, ViewGroup parent) {
                LinearLayout row = new LinearLayout(Main.this);
                row.setId(R.id.row);
                TextView first = add(row, new TextView(Main.this), R.id.first, 32);
                first.setText("item " + i);
                TextView second = add(row, new TextView(Main.this), R.id.second, 32);
                second.setText("  detail " + i);
                return row;
            }
        });
        add(all, new Drawn(this), R.id.custom, 40);
        WebView web = add(all, new WebView(this), R.id.web, 130);
        web.getSettings().setJavaScriptEnabled(true);
        web.loadDataWithBaseURL(null, "<meta name=viewport content='width=device-width'><h1>Web heading</h1><a href='#' onclick=\"document.querySelector('h1').textContent='Web tapped';return false\">Web link</a><br><input type=password value=websecret>", "text/html", "utf-8", null);
        setContentView(all);
    }

    int px(int dp) { return Math.round(dp * getResources().getDisplayMetrics().density); }

    <T extends View> T add(ViewGroup in, T view, int id, int dp) {
        view.setId(id);
        boolean across = in instanceof LinearLayout && ((LinearLayout) in).getOrientation() == LinearLayout.HORIZONTAL;
        in.addView(view, new ViewGroup.LayoutParams(across ? -2 : -1, px(dp)));
        return view;
    }

    Button button(ViewGroup in, int id, String text, View.OnClickListener tap) {
        Button b = add(in, new Button(this), id, 48);
        b.setText(text);
        b.setOnClickListener(tap);
        return b;
    }

    /** Two things that are drawn, not views: only accessibility tells of them, as with Compose. */
    class Drawn extends View {
        private final Paint paint = new Paint();
        private String last = "virtual two";

        Drawn(Context context) { super(context); }

        private Rect place(int i) { return new Rect(i * getWidth() / 2, 0, (i + 1) * getWidth() / 2, getHeight()); }

        @Override protected void onDraw(Canvas canvas) {
            paint.setTextSize(px(16));
            for (int i = 0; i < 2; i++) {
                paint.setColor(i == 0 ? 0xffddeeff : 0xffffeedd);
                canvas.drawRect(place(i), paint);
                paint.setColor(Color.BLACK);
                canvas.drawText(i == 0 ? "virtual one" : last, place(i).left + 8, getHeight() / 2f, paint);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_UP && e.getX() > getWidth() / 2f) { last = "virtual tapped"; invalidate(); }
            return true;
        }

        @Override public AccessibilityNodeProvider getAccessibilityNodeProvider() {
            return new AccessibilityNodeProvider() {
                @Override public AccessibilityNodeInfo createAccessibilityNodeInfo(int id) {
                    if (id == HOST_VIEW_ID) {
                        AccessibilityNodeInfo host = AccessibilityNodeInfo.obtain(Drawn.this);
                        onInitializeAccessibilityNodeInfo(host);
                        host.addChild(Drawn.this, 0);
                        host.addChild(Drawn.this, 1);
                        return host;
                    }
                    AccessibilityNodeInfo node = AccessibilityNodeInfo.obtain(Drawn.this, id);
                    int[] at = new int[2];
                    getLocationOnScreen(at);
                    Rect r = place(id);
                    r.offset(at[0], at[1]);
                    node.setBoundsInScreen(r);
                    node.setClassName("android.widget.Button");
                    node.setPackageName(getContext().getPackageName());
                    node.setText(id == 0 ? "virtual one" : last);
                    node.setClickable(true);
                    node.setEnabled(true);
                    node.setVisibleToUser(true);
                    node.setParent(Drawn.this);
                    return node;
                }
            };
        }
    }
}
