package dev.apkbox.uitest;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.ImageView;

/** A whole screen of one kind: --es kind secure (red, not to be captured) or noise (a picture that a PNG cannot pack). */
public class Other extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ImageView view = new ImageView(this);
        view.setContentDescription("whole screen");
        view.setScaleType(ImageView.ScaleType.FIT_XY);
        if ("secure".equals(getIntent().getStringExtra("kind"))) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            view.setBackgroundColor(0xffff0000);
        } else {
            int[] dots = new java.util.Random(1).ints(720 * 1600, 0, 1 << 24).map(c -> c | 0xff000000).toArray();
            view.setImageBitmap(Bitmap.createBitmap(dots, 720, 1600, Bitmap.Config.ARGB_8888));
        }
        setContentView(view);
    }
}
