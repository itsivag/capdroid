package dev.apkbox.cameratest;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.hardware.camera2.CameraDevice;
import android.os.IBinder;
import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.FrameLayout;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** A preview in a SurfaceView, as it is on the display: it fills the view whatever the surface's size is, and nothing else. */
final class Views implements SurfaceHolder.Callback {
    private final Main app;
    private final String id;
    private FrameLayout box, all;
    private final BlockingQueue<String> sizes = new LinkedBlockingQueue<>();

    Views(Main app, String id) {
        this.app = app;
        this.id = id;
    }

    private static void check(String what, Object found, Object expected) { Main.check("surface: " + what, found, expected); }

    /** A SurfaceView of this size in a box of 400 by 600, scaled by the app as CameraX does. */
    private SurfaceView show(int w, int h, float scaleX, float scaleY, int fixedW, int fixedH) throws Exception {
        SurfaceView view = new SurfaceView(app);
        view.getHolder().addCallback(this);
        if (fixedW > 0) view.getHolder().setFixedSize(fixedW, fixedH);
        sizes.clear();
        app.runOnUiThread(() -> {
            all = new FrameLayout(app);
            all.setBackgroundColor(Color.WHITE);
            box = new FrameLayout(app);
            FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(400, 600);
            at.leftMargin = 100;
            at.topMargin = 80;
            all.addView(box, at);
            view.setPivotX(0);
            view.setPivotY(0);
            view.setScaleX(scaleX);
            view.setScaleY(scaleY);
            box.addView(view, new FrameLayout.LayoutParams(w, h));
            app.setContentView(all);
        });
        String size = sizes.poll(5, TimeUnit.SECONDS);
        check("the app finds its size", size, fixedW > 0 ? fixedW + "x" + fixedH : w + "x" + h);
        SystemClock.sleep(200);
        return view;
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {}
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) { sizes.add(w + "x" + h); }
    @Override public void surfaceDestroyed(SurfaceHolder holder) {}

    /** The box on the display, and white around it. */
    private void look(String what, String expected) throws Exception {
        int[] at = new int[2];
        box.getLocationOnScreen(at);
        Bitmap display = display(), it = Bitmap.createBitmap(display, at[0], at[1], 400, 600);
        check(what, Main.colours(it, 0), expected);
        if (app.getIntent().hasExtra("save")) try (java.io.FileOutputStream file = new java.io.FileOutputStream(new java.io.File(app.bus, what.replace(' ', '-') + ".png"))) { display.compress(Bitmap.CompressFormat.PNG, 100, file); }
        // Just inside of the lower right corner is the scene, and just outside is not
        int in = it.getPixel(397, 540), right = display.getPixel(at[0] + 402, at[1] + 540), below = display.getPixel(at[0] + 200, at[1] + 602);
        check("  up to its edge", in != Color.WHITE && Color.red(in) + Color.green(in) + Color.blue(in) > 0, true);
        check("  and no further", right == Color.WHITE && below == Color.WHITE, true);
    }

    /** What the engine's compositor shows. */
    private Bitmap display() throws Exception {
        IBinder any = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "activity");
        boolean own = any.getClass().getName().startsWith("capdroid."); // the engine's classes, all in one package
        Class<?> flinger = any.getClass().getClassLoader().loadClass(own ? "capdroid.engine.SurfaceFlinger" : "com.droidsim.ui.SurfaceFlinger");
        Rect size = app.getWindowManager().getCurrentWindowMetrics().getBounds();
        ByteBuffer pixels = ByteBuffer.allocateDirect(size.width() * size.height() * 4);
        java.lang.reflect.Method configure = flinger.getDeclaredMethod("configure"), capture = flinger.getDeclaredMethod("nativeCapture", ByteBuffer.class);
        configure.setAccessible(true);
        capture.setAccessible(true);
        configure.invoke(null);
        capture.invoke(null, pixels);
        java.lang.reflect.Field rgba = flinger.getDeclaredField("sRgba");
        rgba.setAccessible(true);
        int[] colours = new int[size.width() * size.height()];
        for (int i = 0; i < colours.length; i++) {
            int a = pixels.get(i * 4) & 255, g = pixels.get(i * 4 + 1) & 255, b = pixels.get(i * 4 + 2) & 255;
            colours[i] = rgba.getBoolean(null) ? 255 << 24 | a << 16 | g << 8 | b : 255 << 24 | b << 16 | g << 8 | a;
        }
        return Bitmap.createBitmap(colours, size.width(), size.height(), Bitmap.Config.ARGB_8888);
    }

    void test() throws Exception {
        String upright = id.equals("1") ? Main.MIRRORED : Main.UPRIGHT;
        for (int held : new int[] {0, 90}) {
            app.turn(held);
            for (int how = 0; how < 4; how++) {
                String name = new String[] {"no size asked for", "1280 by 720", "larger than its box", "scaled by the app"}[how] + ", held at " + held;
                SurfaceView view = how == 0 ? show(400, 600, 1, 1, 0, 0) : how == 1 ? show(400, 600, 1, 1, 1280, 720) : how == 2 ? show(400, 600, 1, 1, 640, 480)
                    : show(1280, 720, 400 / 1280f, 600 / 720f, 1280, 720);
                CameraDevice device = app.open(id);
                app.repeat(device, List.of(view.getHolder().getSurface()));
                SystemClock.sleep(700);
                look(name, upright);
                device.close();
                SystemClock.sleep(100);
            }
            // The old interface, whose apps mostly have a SurfaceView
            SurfaceView view = show(400, 600, 1, 1, held == 0 ? 0 : 1280, 720);
            Old old = new Old(app, id.charAt(0) - '0');
            old.view(view.getHolder(), held);
            look("old interface, held at " + held, upright);
            old.close();
        }
        // The app gets its surface back with the size that it asked for
        SurfaceView view = show(400, 600, 1, 1, 320, 240);
        CameraDevice device = app.open(id);
        app.repeat(device, List.of(view.getHolder().getSurface()));
        SystemClock.sleep(400);
        device.close();
        SystemClock.sleep(200);
        Surface surface = view.getHolder().getSurface();
        android.graphics.Canvas canvas = surface.lockHardwareCanvas();
        check("its own size after the camera", canvas.getWidth() + "x" + canvas.getHeight(), "320x240");
        surface.unlockCanvasAndPost(canvas);
    }
}
