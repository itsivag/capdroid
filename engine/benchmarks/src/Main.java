package dev.capdroid.bench;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.FrameMetrics;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * What measure.py scrolls and touches. The extra "mode" chooses: list (rows with a picture and text), web (a long article), anim (a moving
 * square), touch (the screen changes colour under a finger). The key R forgets the frame times so far, and P prints them.
 */
public class Main extends Activity {
    private final List<Long> frames = new ArrayList<>();

    private static void say(String what) { Log.i("BENCH", what); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String mode = getIntent().getStringExtra("mode");
        setContentView("web".equals(mode) ? web() : "anim".equals(mode) ? anim() : "touch".equals(mode) ? touch() : list());
        HandlerThread thread = new HandlerThread("metrics");
        thread.start();
        getWindow().addOnFrameMetricsAvailableListener((window, metrics, dropped) -> {
            synchronized (frames) { frames.add(metrics.getMetric(FrameMetrics.TOTAL_DURATION)); }
        }, new Handler(thread.getLooper()));
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(e);
        synchronized (frames) {
            if (e.getKeyCode() == KeyEvent.KEYCODE_R) {
                frames.clear();
                say("forgot");
            } else if (e.getKeyCode() == KeyEvent.KEYCODE_P) {
                Collections.sort(frames);
                int n = frames.size();
                say("frames " + n + (n == 0 ? "" : " p50 " + frames.get(n / 2) + " p95 " + frames.get(n * 95 / 100) + " p99 " + frames.get(n * 99 / 100)));
            } else {
                return super.dispatchKeyEvent(e);
            }
        }
        return true;
    }

    private static final String TEXT = "The quick brown fox jumps over the lazy dog while the engine draws one line after another and nobody has to wait. ";

    private View list() {
        ListView list = new ListView(this);
        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return 100000; }
            @Override public Object getItem(int i) { return i; }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View old, ViewGroup parent) {
                LinearLayout row = (LinearLayout) old;
                if (row == null) {
                    row = new LinearLayout(Main.this);
                    row.setPadding(24, 24, 24, 24);
                    row.addView(new ImageView(Main.this), 112, 112);
                    TextView text = new TextView(Main.this);
                    text.setPadding(24, 0, 0, 0);
                    row.addView(text);
                }
                GradientDrawable round = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {color(i), color(i + 5)});
                round.setCornerRadius(28);
                ((ImageView) row.getChildAt(0)).setImageDrawable(round);
                ((TextView) row.getChildAt(1)).setText("Row " + i + "\n" + TEXT.substring(i % 20));
                return row;
            }
        });
        say("ready");
        return list;
    }

    private static int color(int i) { return Color.HSVToColor(new float[] {i * 37 % 360, 0.6f, 0.9f}); }

    private View web() {
        StringBuilder page = new StringBuilder("<!doctype html><meta name=viewport content='width=device-width'><style>body{font:16px/1.5 sans-serif;margin:16px}"
                + ".p{height:180px;border-radius:12px;margin:12px 0}table{border-collapse:collapse;width:100%}td{border:1px solid #aaa;padding:4px}</style><h1>A long article</h1>");
        for (int i = 0; i < 400; i++) {
            page.append("<h2>Part ").append(i).append("</h2><p>");
            for (int j = 0; j < 5; j++) page.append(TEXT).append("<a href='#'>link ").append(j).append("</a> ");
            page.append("</p>");
            if (i % 3 == 0) page.append("<div class=p style='background:linear-gradient(45deg,hsl(").append(i * 37 % 360).append(",70%,60%),hsl(").append(i * 53 % 360).append(",70%,40%))'></div>");
            if (i % 4 == 0) page.append("<table><tr><td>one<td>two<td>three<tr><td>four<td>five<td>six</table>");
        }
        WebView web = new WebView(this);
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                view.postVisualStateCallback(1, new WebView.VisualStateCallback() { @Override public void onComplete(long id) { say("ready"); } });
            }
        });
        web.loadDataWithBaseURL("https://bench.invalid/", page.toString(), "text/html", "utf-8", null);
        return web;
    }

    private View anim() {
        say("ready");
        return new View(this) {
            private final Paint paint = new Paint();
            private int n;
            @Override protected void onDraw(Canvas canvas) {
                canvas.drawColor(Color.WHITE);
                paint.setColor(color(n));
                int x = n * 7 % Math.max(1, getWidth() - 200);
                canvas.drawRect(x, 600, x + 200, 800, paint);
                n++;
                invalidate();
            }
        };
    }

    private View touch() {
        say("ready");
        return new View(this) {
            private boolean down;
            @Override protected void onDraw(Canvas canvas) { canvas.drawColor(down ? Color.BLACK : Color.WHITE); }
            @Override public boolean onTouchEvent(MotionEvent e) {
                down = e.getActionMasked() == MotionEvent.ACTION_DOWN || e.getActionMasked() == MotionEvent.ACTION_MOVE;
                invalidate();
                return true;
            }
        };
    }
}
