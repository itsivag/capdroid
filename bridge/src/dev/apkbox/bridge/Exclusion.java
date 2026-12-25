package dev.apkbox.bridge;

import android.graphics.Rect;
import android.graphics.Region;
import android.graphics.RegionIterator;
import android.os.IBinder;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Where an app does not want the gesture for Back at the sides (View.setSystemGestureExclusionRects), worked out as in Android's
 * DisplayContent.calculateSystemGestureExclusion. The window on the Mac leaves touches there to the app: see Screen.
 */
final class Exclusion {
    private static final int LIMIT = 200;       // dp of each edge, from the bottom up
    private static final Map<IBinder, List<Rect>> asked = new ConcurrentHashMap<>();

    @SuppressWarnings("unchecked") static void ask(IBinder window, Object rects) {
        if (rects == null || ((List<?>) rects).isEmpty()) asked.remove(window); else asked.put(window, new ArrayList<>((List<Rect>) rects));
    }
    static void forget(IBinder window) { asked.remove(window); }

    /** In display pixels, or an empty list. `side` is how wide the edges are where the gesture begins, 0 without gestures. */
    static List<Rect> now(int side, int width, int height) {
        List<Rect> found = new ArrayList<>();
        if (side == 0) return found;
        Region free = new Region(0, 0, width, height);  // what no window further up takes
        Rect[] edges = {new Rect(0, 0, side, height), new Rect(width - side, 0, width, height)};
        int[] left = {Bars.dp(LIMIT), Bars.dp(LIMIT)};
        for (Object window : Bars.windows()) {
            WindowManager.LayoutParams its = Bars.attributes(window);
            if ((its.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0 || !Bars.shows(window)) continue;
            Rect frame = (Rect) Hidden.run(window, "frame");
            Region own = touchable(window, its, frame, width, height);
            own.op(free, Region.Op.INTERSECT);
            boolean immersive = (Bars.number(window, "requestedVisibleTypes") & WindowInsets.Type.navigationBars()) == 0
                    && Bars.behaviour(window) == WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE;
            Region wish = new Region();
            if (immersive && Hidden.info().targetSdkVersion < 29) wish.set(own);    // older apps knew only the swipe that brings the bars back
            else for (Rect each : asked.getOrDefault(((android.os.IInterface) Bars.client(window)).asBinder(), List.of())) {
                Rect there = new Rect(each);
                there.offset(frame.left, frame.top);
                wish.op(there, Region.Op.UNION);
            }
            wish.op(own, Region.Op.INTERSECT);
            for (int i = 0; i < 2 && !wish.isEmpty(); i++) {
                Region part = new Region(wish);
                part.op(edges[i], Region.Op.INTERSECT);
                List<Rect> rects = new ArrayList<>();
                RegionIterator each = new RegionIterator(part);
                for (Rect it = new Rect(); each.next(it); it = new Rect()) rects.add(0, it);
                for (Rect it : rects) {
                    if (!immersive) {
                        if (left[i] <= 0) break;
                        int high = it.height();
                        if (high > left[i]) it.top = it.bottom - left[i];
                        left[i] -= high;
                    }
                    found.add(it);
                }
            }
            free.op(own, Region.Op.DIFFERENCE);
        }
        return found;
    }

    /** Touches beside a window belong to it as well, unless it says otherwise. */
    private static Region touchable(Object window, WindowManager.LayoutParams its, Rect frame, int width, int height) {
        int apart = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        if ((its.flags & apart) == 0) return new Region(0, 0, width, height);
        if (Bars.number(window, "touchableInsets") != 3) return new Region(frame);  // TOUCHABLE_INSETS_REGION
        Region region = new Region((Region) Bars.of(window, "touchableRegion"));
        region.translate(frame.left, frame.top);
        return region;
    }

    static boolean any() { return !asked.isEmpty() || Hidden.info() != null && Hidden.info().targetSdkVersion < 29; }
}
