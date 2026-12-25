package dev.apkbox.videotest;

import static dev.apkbox.videotest.Main.*;

import android.net.Uri;
import android.view.*;
import androidx.media3.common.*;
import androidx.media3.exoplayer.*;
import java.util.concurrent.*;

/** Media3's ExoPlayer, which has its own extractors, and uses MediaCodec with callbacks. */
public class Exo implements Main.Group {
    Main app;

    private String play(View view, String from, int turned, boolean async) throws Exception {
        app.put(view, turned == 90 ? 270 : 480, turned == 90 ? 480 : 270);
        BlockingQueue<String> said = new LinkedBlockingQueue<>();
        String[] size = {""};
        ExoPlayer it = app.onMain(() -> {
            DefaultRenderersFactory renderers = new DefaultRenderersFactory(app);
            if (async) renderers.forceEnableMediaCodecAsynchronousQueueing(); else renderers.forceDisableMediaCodecAsynchronousQueueing();
            ExoPlayer p = new ExoPlayer.Builder(app, renderers).build();
            p.addListener(new Player.Listener() {
                @Override public void onPlaybackStateChanged(int state) { said.add(state == Player.STATE_READY ? "ready" : state == Player.STATE_ENDED ? "ended" : "state " + state); }
                @Override public void onPlayerError(PlaybackException e) { said.add("error " + e.getErrorCodeName() + " " + e.getCause()); }
                @Override public void onVideoSizeChanged(VideoSize s) { if (s.width > 0) size[0] = s.width + "x" + s.height; }
            });
            if (view instanceof TextureView) p.setVideoTextureView((TextureView) view); else p.setVideoSurfaceView((SurfaceView) view);
            p.setMediaItem(MediaItem.fromUri(from.startsWith("http") ? Uri.parse(from) : Uri.fromFile(new java.io.File(from))));
            p.prepare();
            return p;
        });
        try {
            wait(said, "ready");
            long duration = app.onMain(it::getDuration);
            must(Math.abs(duration - 3000) < 60, "duration " + duration);
            app.onMain(() -> { it.play(); return null; });
            Thread.sleep(500);
            int most = follow(it, view, turned, 5);
            app.onMain(() -> { it.pause(); it.setSeekParameters(SeekParameters.EXACT); it.seekTo(1500); return null; });
            Thread.sleep(700);
            if (app.onMain(it::isCurrentMediaItemSeekable)) same(Main.look(app.see(view), turned, 30), 45, "picture at 1.5 s");
            app.onMain(() -> { it.setPlaybackSpeed(1.5f); it.play(); return null; });
            Thread.sleep(400);
            follow(it, view, turned, 1);
            said.clear();
            wait(said, "ended");
            same(Main.look(app.see(view), turned, 30), 89, "last picture");
            same(size[0], turned == 90 ? "360x640" : "640x360", "size");
            androidx.media3.exoplayer.DecoderCounters count = app.onMain(it::getVideoDecoderCounters);
            return "at most " + most + " pictures off, " + count.droppedBufferCount + " left out";
        } finally { app.onMain(() -> { it.release(); return null; }); }
    }
    private static void wait(BlockingQueue<String> said, String what) throws Exception {
        for (String each; ; ) {
            each = said.poll(8, TimeUnit.SECONDS);
            must(each != null && !each.startsWith("error"), each + " instead of " + what);
            if (each.equals(what)) return;
        }
    }
    private int follow(ExoPlayer it, View view, int turned, int times) throws Exception {
        int most = 0;
        for (int i = 0; i < times; i++) {
            long before = app.onMain(it::getCurrentPosition);
            int n = Main.look(app.see(view), turned, 30);
            long after = app.onMain(it::getCurrentPosition);
            must(n >= (before - 100) * 30 / 1000 && n <= (after + 60) * 30 / 1000 + 1, "picture " + n + " from " + before + " to " + after + " ms");
            most = (int) Math.max(most, Math.max(before * 30 / 1000 - n, n - after * 30 / 1000));
            Thread.sleep(120);
        }
        return most;
    }

    @Override public void all(Main app) throws Exception {
        this.app = app;
        String server = app.getIntent().getStringExtra("server");
        check("Media3 into a SurfaceView", () -> play(new SurfaceView(app), dir + "a.mp4", 0, true));
        check("Media3 into a TextureView, without callbacks", () -> play(new TextureView(app), dir + "a.mp4", 0, false));
        check("Media3 with H.265", () -> play(new SurfaceView(app), dir + "hevc.mp4", 0, true));
        check("Media3 with a turned video", () -> play(new SurfaceView(app), dir + "turned.mp4", 90, true));
        check("Media3 with fragments", () -> play(new SurfaceView(app), dir + "fragments.mp4", 0, true));
        check("Media3 from a server", () -> play(new SurfaceView(app), server + "a.mp4", 0, true));
    }
}
