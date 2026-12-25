package dev.apkbox.videotest;

import android.app.Activity;
import android.graphics.*;
import android.media.*;
import android.os.*;
import android.util.Log;
import android.view.*;
import android.widget.FrameLayout;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.concurrent.*;

/** Runs one group of checks. A check fails by throwing. */
public class Main extends Activity {
    interface Check { String run() throws Exception; }
    static String dir;
    FrameLayout root;
    final Handler main = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        root = new FrameLayout(this);
        setContentView(root);
        dir = getIntent().getStringExtra("dir") + "/";
        String what = getIntent().getStringExtra("what");
        new Thread(() -> {
            try {
                Thread.sleep(300);
                ((Group) Class.forName("dev.apkbox.videotest." + what).getConstructor().newInstance()).all(this);
            } catch (Throwable e) {
                Log.e("VIDEOTEST", "FAIL the group " + what, e);
            }
            Log.i("VIDEOTEST", "done " + what);
        }, "test").start();
    }
    interface Group { void all(Main app) throws Exception; }

    static void check(String name, Check check) {
        try {
            String said = check.run();
            Log.i("VIDEOTEST", "ok   " + name + (said == null ? "" : ": " + said));
        } catch (Throwable e) {
            StackTraceElement at = null;
            for (StackTraceElement each : e.getStackTrace()) if (at == null && each.getClassName().contains("videotest") && !each.getMethodName().matches("must|same|look")) at = each;
            Log.i("VIDEOTEST", "FAIL " + name + ": " + e + " at " + at);
            if (!(e instanceof AssertionError)) Log.w("VIDEOTEST-TRACE", e);
        }
    }
    static void must(boolean is, Object what) { if (!is) throw new AssertionError(what); }
    static void same(Object is, Object wanted, String what) { must(java.util.Objects.equals(is, wanted), what + " is " + is + ", not " + wanted); }

    <T> T onMain(Callable<T> task) throws Exception {
        FutureTask<T> future = new FutureTask<>(task);
        main.post(future);
        return future.get(20, TimeUnit.SECONDS);
    }

    /** Puts a view in place of all others, and waits for its surface. */
    <V extends View> V put(V view, int w, int h) throws Exception {
        onMain(() -> { root.removeAllViews(); root.addView(view, new FrameLayout.LayoutParams(w, h)); return null; });
        for (int i = 0; i < 200; i++) {
            Thread.sleep(20);
            if (view instanceof TextureView ? ((TextureView) view).isAvailable() : !(view instanceof SurfaceView) || ((SurfaceView) view).getHolder().getSurface().isValid()) return view;
        }
        throw new AssertionError("no surface");
    }
    /** What a view shows. */
    Bitmap see(View view) throws Exception {
        if (view instanceof TextureView) {
            // apksim shows the first pictures of a new surface while they are still copied, those of a Canvas as well: then look again
            for (int i = 0;; i++) {
                Bitmap b = onMain(() -> ((TextureView) view).getBitmap());
                boolean whole = true;
                for (int k = 0; k < 64; k++) whole &= Color.alpha(b.getPixel((k % 8 * 2 + 1) * b.getWidth() / 16, (k / 8 * 2 + 1) * b.getHeight() / 16)) == 255;
                if (whole || i == 10) return b;
                Thread.sleep(3);
            }
        }
        Bitmap to = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        SynchronousQueue<Integer> done = new SynchronousQueue<>();
        HandlerThread thread = new HandlerThread("copy");
        thread.start();
        PixelCopy.request((SurfaceView) view, to, result -> { try { done.put(result); } catch (InterruptedException ignored) { } }, new Handler(thread.getLooper()));
        Integer result = done.poll(5, TimeUnit.SECONDS);
        thread.quit();
        must(result != null && result == PixelCopy.SUCCESS, "PixelCopy says " + result);
        return to;
    }

    static final int[] COLORS = {0xc82828, 0x28c828, 0x2828c8, 0xc8c828}; // clockwise from the top left
    /** Which picture of a test video this is. Its colours have to be right, and it has to be upright once `turned`. */
    static int look(Bitmap b, int turned, int fps) {
        must(b != null, "no picture");
        int id = 0;
        for (int i = 0; i < 8; i++) id = id << 1 | (Color.green(at(b, turned, 0.15 + 0.1 * i, 0.5)) > 128 ? 1 : 0);
        double[][] corners = {{0.12, 0.12}, {0.88, 0.12}, {0.88, 0.88}, {0.12, 0.88}};
        for (int i = 0; i < 4; i++) {
            int is = at(b, turned, corners[i][0], corners[i][1]), wanted = COLORS[(i + id / fps) % 4];
            must(near(is, wanted, 4), "in picture " + id + ", corner " + i + " is " + Integer.toHexString(is) + ", not " + Integer.toHexString(wanted));
        }
        return id;
    }
    static boolean near(int a, int b, int by) {
        return Math.abs(Color.red(a) - Color.red(b)) <= by && Math.abs(Color.green(a) - Color.green(b)) <= by && Math.abs(Color.blue(a) - Color.blue(b)) <= by;
    }
    static int at(Bitmap b, int turned, double u, double v) {
        double x = turned == 90 ? 1 - v : turned == 180 ? 1 - u : turned == 270 ? v : u, y = turned == 90 ? u : turned == 180 ? 1 - v : turned == 270 ? 1 - u : v;
        return b.getPixel((int) (x * b.getWidth()), (int) (y * b.getHeight()));
    }

    static MediaExtractor open(String file, String kind) throws Exception {
        MediaExtractor x = new MediaExtractor();
        x.setDataSource(dir + file);
        for (int i = 0; i < x.getTrackCount(); i++) {
            if (!x.getTrackFormat(i).getString("mime").startsWith(kind)) continue;
            x.selectTrack(i);
            return x;
        }
        throw new AssertionError("no " + kind + " in " + file);
    }
    static MediaFormat format(MediaExtractor x) { return x.getTrackFormat(x.getSampleTrackIndex()); }
}
