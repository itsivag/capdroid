package dev.apkbox.touch;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

/**
 * A white screen with a black square under the finger, which turns red when it is held. The key W draws for two seconds with work that takes
 * one to six ms, and F for two seconds without a pause, on a surface of its own.
 */
public class Main extends Activity {
    private void draws(String how, int n) { Log.i("TOUCH", how + " drew " + n); }

    private void work() {
        View view = new View(this) {
            private final long end = SystemClock.uptimeMillis() + 2000;
            private int n;
            @Override protected void onDraw(Canvas canvas) {
                long busy = System.nanoTime() + (1 + n % 6) * 1_000_000L;
                while (System.nanoTime() < busy) { }
                canvas.drawColor(0xff000000 | n++ * 97);
                if (SystemClock.uptimeMillis() < end) invalidate();
                else post(() -> { ((android.view.ViewGroup) getParent()).removeView(this); draws("work", n); });
            }
        };
        addContentView(view, new android.view.ViewGroup.LayoutParams(-1, -1));
    }

    private void fast() {
        android.view.SurfaceView view = new android.view.SurfaceView(this);
        view.getHolder().addCallback(new android.view.SurfaceHolder.Callback() {
            @Override public void surfaceCreated(android.view.SurfaceHolder holder) {
                new Thread(() -> {
                    int n = 0;
                    for (long end = SystemClock.uptimeMillis() + 2000; SystemClock.uptimeMillis() < end; n++) {
                        Canvas canvas = holder.lockHardwareCanvas();
                        canvas.drawColor(0xff000000 | n * 97);
                        holder.unlockCanvasAndPost(canvas);
                    }
                    int all = n;
                    runOnUiThread(() -> { ((android.view.ViewGroup) view.getParent()).removeView(view); draws("fast", all); });
                }).start();
            }
            @Override public void surfaceChanged(android.view.SurfaceHolder holder, int format, int width, int height) { }
            @Override public void surfaceDestroyed(android.view.SurfaceHolder holder) { }
        });
        addContentView(view, new android.view.ViewGroup.LayoutParams(-1, -1));
    }

    @Override public boolean onKeyDown(int key, android.view.KeyEvent e) {
        if (key == android.view.KeyEvent.KEYCODE_W) work();
        else if (key == android.view.KeyEvent.KEYCODE_F) fast();
        else return super.onKeyDown(key, e);
        return true;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(new View(this) {
            private final Paint paint = new Paint();
            private float x = 360, y = 780;
            private boolean held;
            { setOnLongClickListener(v -> { held = true; Log.i("TOUCH", "held"); invalidate(); return true; }); }

            @Override protected void onDraw(Canvas canvas) {
                canvas.drawColor(0xffffffff);
                paint.setColor(held ? 0xffff0000 : 0xff000000);
                canvas.drawRect(x - 30, y - 30, x + 30, y + 30, paint);
            }

            @Override public boolean onTouchEvent(MotionEvent e) {
                super.onTouchEvent(e);
                int[] at = new int[2];
                getLocationOnScreen(at);
                x = e.getX();
                y = e.getY();
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) held = false;
                Log.i("TOUCH", MotionEvent.actionToString(e.getAction()) + " " + (x + at[0]) + " " + (y + at[1]) + " points=" + (e.getHistorySize() + 1)
                        + " age=" + (SystemClock.uptimeMillis() - e.getEventTime()) + " since=" + (e.getEventTime() - e.getDownTime()));
                invalidate();
                return true;
            }

            @Override public boolean onGenericMotionEvent(MotionEvent e) {
                if (e.getActionMasked() != MotionEvent.ACTION_SCROLL) return false;
                y += 100 * e.getAxisValue(MotionEvent.AXIS_VSCROLL);
                Log.i("TOUCH", "scroll " + e.getAxisValue(MotionEvent.AXIS_VSCROLL) + " " + e.getAxisValue(MotionEvent.AXIS_HSCROLL));
                invalidate();
                return true;
            }
        });
    }
}
