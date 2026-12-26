package mirrored;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;

/** Four colours, a field for text in the middle, and notes in the log of what comes in. A tap in the last colour lets it move. */
public class Main extends Activity {
    private static final int[] FIRST = {0xffff0000, 0xff00ff00, 0xff0000ff, 0xffffff00}, SECOND = {0xff00ffff, 0xffff00ff, 0xffffffff, 0xff404040};
    private boolean moves;
    private int step;

    private static void note(String text) { Log.i("mirrored", text); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        int[] colours = getPackageName().endsWith("second") ? SECOND : FIRST;
        FrameLayout all = new FrameLayout(this);
        View picture = new View(this) {
            final Paint paint = new Paint();
            @Override protected void onDraw(Canvas canvas) {
                float w = getWidth() / 2f, h = getHeight() / 2f;
                for (int i = 0; i < 4; i++) {
                    paint.setColor(colours[i]);
                    canvas.drawRect(i % 2 * w, i / 2 * h, (i % 2 + 1) * w, (i / 2 + 1) * h, paint);
                }
                if (!moves) return;
                paint.setColor(0xff000000);
                canvas.drawRect(0, step * 7 % h, w / 4, step * 7 % h + 40, paint);
                step++;
                postInvalidateOnAnimation();
            }
            @Override public boolean onTouchEvent(MotionEvent e) {
                int x = Math.round(e.getX()), y = Math.round(e.getY());
                note("touch " + e.getActionMasked() + " " + x + " " + y);
                if (e.getActionMasked() == 1 && x > getWidth() / 2 && y > getHeight() / 2) { moves = !moves; invalidate(); }
                return true;
            }
            @Override public boolean onGenericMotionEvent(MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_SCROLL) note("scroll " + e.getAxisValue(MotionEvent.AXIS_VSCROLL));
                return true;
            }
        };
        all.addView(picture);
        EditText field = new EditText(this);
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { note("text " + s); }
        });
        all.addView(field, new FrameLayout.LayoutParams(200, 100, android.view.Gravity.CENTER));
        setContentView(all);
        field.requestFocus();
        field.setCursorVisible(false);  // it would blink
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN) note("key " + e.getKeyCode() + " " + (e.isCtrlPressed() ? "c" : "") + (e.isShiftPressed() ? "s" : ""));
        return super.dispatchKeyEvent(e);
    }
}
