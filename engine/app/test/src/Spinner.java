package org.capdroid.test.first;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ProgressBar;

/** A turning circle, which hwui's RenderThread moves without the main thread, and a button that hides and shows it. */
public class Spinner extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout all = new FrameLayout(this);
        ProgressBar turning = new ProgressBar(this);
        turning.setId(7);
        all.addView(turning, new FrameLayout.LayoutParams(300, 300, Gravity.CENTER));
        Button turn = new Button(this);
        turn.setId(8);
        turn.setText("Hide or show");
        turn.setStateListAnimator(null);
        turn.setBackgroundColor(Color.LTGRAY);      // without a ripple, which would be drawn after the tap
        turn.setOnClickListener(v -> turning.setVisibility(turning.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        all.addView(turn, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        all.setFitsSystemWindows(true);
        setContentView(all);
    }
}
