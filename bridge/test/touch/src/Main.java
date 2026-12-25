package dev.apkbox.touch;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

/** A white screen with a black square under the finger, which turns red when it is held. */
public class Main extends Activity {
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
