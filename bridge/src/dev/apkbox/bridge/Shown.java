package dev.apkbox.bridge;

import android.graphics.Rect;
import android.graphics.RectF;
import android.util.Size;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import java.util.ArrayList;
import java.util.List;

/**
 * A SurfaceView whose surface has another size than the view. Android scales the picture. apksim puts it on the screen as it
 * is and cuts it off, so whoever draws it makes it as large as it is shown. The app still finds the size that it asked for.
 * CapDroid's own engine scales as Android does, and there the surface is left as it is.
 */
final class Shown {
    private final SurfaceView view;
    private final Surface surface;
    private int w, h; // that the surface has now, or 0
    private final SurfaceControl.Transaction change = new SurfaceControl.Transaction();

    private Shown(SurfaceView view, Surface surface) {
        this.view = view;
        this.surface = surface;
    }

    /** The view that shows this surface, or null if it is none of a SurfaceView. */
    static Shown of(Surface surface) {
        try {
            Class<?> type = Hidden.type("android.view.WindowManagerGlobal");
            Object windows = Hidden.run(type, "getInstance");
            List<View> roots;
            synchronized (Hidden.get(type, "mLock", windows)) {
                roots = new ArrayList<>();
                for (Object each : (List<?>) Hidden.get(type, "mViews", windows)) roots.add((View) each);
            }
            long id = id(surface);
            for (View root : roots) {
                SurfaceView found = find(root, surface, id);
                if (found != null) return new Shown(found, surface);
            }
        } catch (RuntimeException e) { // the app has changed its views meanwhile
            Bridge.log("looking for a surface's view", e);
        }
        return null;
    }

    private static long id(Surface surface) { return (Long) Hidden.run(Hidden.type("android.hardware.camera2.utils.SurfaceUtils"), "getSurfaceId", surface); }

    private static SurfaceView find(View in, Surface surface, long id) {
        if (in instanceof SurfaceView) {
            Surface its = ((SurfaceView) in).getHolder().getSurface();
            if (its == surface || its != null && its.isValid() && id(its) == id) return (SurfaceView) in;
        }
        if (!(in instanceof ViewGroup)) return null;
        for (int i = 0; i < ((ViewGroup) in).getChildCount(); i++) {
            View child = ((ViewGroup) in).getChildAt(i);
            SurfaceView found = child == null ? null : find(child, surface, id);
            if (found != null) return found;
        }
        return null;
    }

    private static final boolean SCALED = Hidden.run(Hidden.type("android.os.ServiceManager"), "getService", "activity").getClass().getName().startsWith("capdroid.");

    /** Before a picture is drawn: gives the surface the size that it has on the screen. */
    void fit() {
        if (SCALED) return;
        Rect place = (Rect) Hidden.get(SurfaceView.class, "mRTLastReportedPosition", view);
        if (place.isEmpty()) place = (Rect) Hidden.get(SurfaceView.class, "mScreenRect", view);
        SurfaceControl layer = view.getSurfaceControl();
        if (place.isEmpty() || layer == null || !layer.isValid()) return;
        if (w != place.width() || h != place.height()) {
            Sockets.resize(surface, w = place.width(), h = place.height());
        }
        show(layer, w, h);
    }

    /** The view limits the picture to the size that the app asked for, and to what its parents show of it. Both are for the new size now. */
    private void show(SurfaceControl layer, int w, int h) {
        RectF crop = new RectF((RectF) Hidden.get(SurfaceView.class, "mRTLastSetCrop", view));
        int width = (Integer) Hidden.get(SurfaceView.class, "mSurfaceWidth", view), height = (Integer) Hidden.get(SurfaceView.class, "mSurfaceHeight", view);
        SurfaceControl picture = (SurfaceControl) Hidden.get(SurfaceView.class, "mBlastSurfaceControl", view);
        if (width <= 0 || height <= 0 || picture == null || !picture.isValid()) return;
        if (w == 0) { w = width; h = height; }
        if (crop.isEmpty()) crop.set(0, 0, width, height);
        Rect part = new Rect();
        new RectF(crop.left * w / width, crop.top * h / height, crop.right * w / width, crop.bottom * h / height).round(part);
        Hidden.run(change.setCrop(layer, part), "setDestinationFrame", picture, w, h);
        change.apply();
    }

    /** Gives the app its surface back as it was. */
    void leave() {
        if (w > 0 && surface.isValid()) {
            Sockets.resize(surface, 0, 0);
            SurfaceControl layer = view.getSurfaceControl();
            if (layer != null && layer.isValid()) show(layer, 0, 0);
        }
        w = h = 0;
    }
}
