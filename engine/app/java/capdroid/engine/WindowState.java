package capdroid.engine;

import android.graphics.Rect;
import android.graphics.Region;
import android.os.IBinder;
import android.view.IWindow;
import android.view.InputChannel;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.window.ClientWindowFrames;

/** One window of the app: where it lies, and what it is drawn into. CapDroid's bridge reads it by these names. */
class WindowState {
    final IWindow client;
    final WindowManager.LayoutParams attrs = new WindowManager.LayoutParams();
    final WindowState parent;
    final int order;
    final ClientWindowFrames frames = new ClientWindowFrames();
    int viewVisibility, requestedVisibleTypes = WindowInsets.Type.defaultVisible(), width, height, drawn;
    /** When it was drawn first. */
    long since;
    boolean removed, permanentlyHidden, hasGivenInsets;
    ActivityRecord activity;                    // null for windows that do not belong to one
    int touchableInsets;                        // what is touchable: ViewTreeObserver.InternalInsetsInfo
    final Region touchableRegion = new Region();
    final Rect touchableEdges = new Rect();
    final Rect contentInsets = new Rect(), visibleInsets = new Rect();
    SurfaceControl surface, dim;
    InputChannel channel;

    WindowState(IWindow client, WindowState parent, int order) {
        this.client = client;
        this.parent = parent;
        this.order = order;
    }

    IBinder token() {
        return client.asBinder();
    }

    Rect frame() {
        return new Rect(frames.frame);
    }

    /** It and all that it is attached to are to be seen. */
    boolean shown() {
        return viewVisibility == View.VISIBLE && !removed && !permanentlyHidden && (parent == null || parent.shown());
    }

    boolean has(int flag) {
        return (attrs.flags & flag) != 0;
    }

    /** Whether a touch there is for this window. */
    boolean touchable(int x, int y) {
        if (!frames.frame.contains(x, y)) {
            return !has(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        }
        x -= frames.frame.left;
        y -= frames.frame.top;
        return switch (touchableInsets) {
            case ViewTreeObserver.InternalInsetsInfo.TOUCHABLE_INSETS_FRAME -> true;
            case ViewTreeObserver.InternalInsetsInfo.TOUCHABLE_INSETS_REGION -> touchableRegion.contains(x, y);
            default -> x >= touchableEdges.left && y >= touchableEdges.top && x < frames.frame.width() - touchableEdges.right && y < frames.frame.height() - touchableEdges.bottom;
        };
    }

    @Override
    public String toString() {
        return "Window{" + Integer.toHexString(System.identityHashCode(this)) + " u0 " + attrs.getTitle() + "}";
    }
}
