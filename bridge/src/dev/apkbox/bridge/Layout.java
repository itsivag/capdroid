package dev.apkbox.bridge;

import android.graphics.Rect;
import android.view.InsetsState;
import android.view.WindowLayout;
import android.view.WindowManager;
import android.window.ClientWindowFrames;

/** Android's own code for the place of a window, which apksim uses too. Here it knows what is at the edges of the screen as it really is. */
final class Layout extends WindowLayout {
    /** Corrects the state itself, as apksim passes it on to the window afterwards. */
    @Override public void computeFrames(WindowManager.LayoutParams its, InsetsState state, Rect safe, Rect bounds, int mode, int width, int height,
                                        int types, float scale, ClientWindowFrames frames) {
        Bars.correct(state);
        Pip.mode(); // apksim gives the window its configuration next
        Hidden.run(state, "getDisplayCutoutSafe", safe);
        super.computeFrames(its, state, safe, bounds, mode, width, height, types, scale, frames);
    }
}
