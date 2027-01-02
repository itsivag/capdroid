package capdroid.engine;

import android.graphics.Rect;
import android.view.InsetsSource;
import android.view.InsetsState;
import android.view.WindowInsets;

/** The room at the edges of the screen that belongs to the phone. The window on the Mac draws what is there. */
class SystemBars {
    /** Nobody needs to draw the bars in here. */
    static boolean sLayersCreated = true;

    static InsetsState insetsState() {
        Rect all = DeviceConfiguration.screen();
        int top = DeviceConfiguration.statusBarPx(), bottom = DeviceConfiguration.navigationBarPx();
        InsetsState state = new InsetsState();
        state.setDisplayFrame(all);
        Rect above = new Rect(0, 0, all.right, top), below = new Rect(0, all.bottom - bottom, all.right, all.bottom);
        if (top > 0) {
            source(state, 1, WindowInsets.Type.statusBars(), above);
            source(state, 1, WindowInsets.Type.tappableElement(), above);
            source(state, 1, WindowInsets.Type.mandatorySystemGestures(), above);
        }
        if (bottom > 0) {
            source(state, 2, WindowInsets.Type.navigationBars(), below);
            source(state, 2, WindowInsets.Type.tappableElement(), below);
            source(state, 2, WindowInsets.Type.mandatorySystemGestures(), below);
        }
        int ime = WindowManagerState.get().imeHeight();
        if (ime > 0) {
            source(state, 0, WindowInsets.Type.ime(), new Rect(0, all.bottom - ime, all.right, all.bottom));
        }
        return state;
    }

    private static void source(InsetsState state, int index, int type, Rect frame) {
        InsetsSource s = state.getOrCreateSource(InsetsSource.createId(null, index, type), type);
        s.setFrame(frame);
        s.setVisible(true);
    }
}
