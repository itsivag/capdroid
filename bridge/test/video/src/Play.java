package dev.apkbox.videotest;

import static dev.apkbox.videotest.Main.*;

import android.graphics.*;
import android.media.*;
import android.net.Uri;
import android.view.*;
import android.widget.VideoView;
import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

/** MediaPlayer and VideoView. The position goes by what is heard, so pictures that fit the position are in step with the sound. */
public class Play implements Main.Group {
    Main app;

    /** A player that writes down what it is told. */
    private final class Player {
        final MediaPlayer it;
        final BlockingQueue<String> said = new LinkedBlockingQueue<>();
        Player() throws Exception {
            it = app.onMain(MediaPlayer::new); // so that it tells the main thread
            it.setOnPreparedListener(p -> said.add("prepared"));
            it.setOnCompletionListener(p -> said.add("complete"));
            it.setOnSeekCompleteListener(p -> said.add("sought"));
            it.setOnVideoSizeChangedListener((p, w, h) -> said.add(w + "x" + h));
            it.setOnInfoListener((p, a, b) -> said.add("info " + a));
            it.setOnErrorListener((p, a, b) -> said.add("error " + a + " " + b));
        }
        void expect(String what, int seconds) throws Exception { same(said.poll(seconds, TimeUnit.SECONDS), what, "what it says"); }
        /** Compares what is seen with the position, a few times. */
        int follow(View view, int turned, int times) throws Exception {
            int most = 0;
            for (int i = 0; i < times; i++) {
                int before = it.getCurrentPosition(), n = Main.look(app.see(view), turned, 30), after = it.getCurrentPosition();
                must(n >= (before - 100) * 30 / 1000 && n <= (after + 40) * 30 / 1000 + 1, "picture " + n + " from " + before + " to " + after + " ms");
                most = Math.max(most, Math.max(before * 30 / 1000 - n, n - after * 30 / 1000));
                Thread.sleep(170);
            }
            return most;
        }
    }

    private String whole(View view, String file, int turned) throws Exception {
        app.put(view, turned == 90 ? 270 : 480, turned == 90 ? 480 : 270);
        Player p = new Player();
        p.it.setDataSource(dir + file);
        if (view instanceof SurfaceView) p.it.setDisplay(((SurfaceView) view).getHolder());
        else p.it.setSurface(new Surface(((TextureView) view).getSurfaceTexture()));
        p.it.prepareAsync();
        p.expect(turned == 90 ? "360x640" : "640x360", 5);
        p.expect("prepared", 5);
        must(Math.abs(p.it.getDuration() - 3000) < 40, "duration " + p.it.getDuration());
        same(p.it.getVideoWidth(), turned == 90 ? 360 : 640, "width");
        same(p.it.isPlaying(), false, "playing");
        long start = System.nanoTime();
        p.it.start();
        p.expect("info 3", 3);
        Thread.sleep(100);
        int most = p.follow(view, turned, 10);
        p.expect("complete", 5);
        long took = (System.nanoTime() - start) / 1_000_000;
        must(took > 2900 && took < 3700, "it took " + took + " ms");
        same(Main.look(app.see(view), turned, 30), 89, "last picture");
        same(p.it.isPlaying(), false, "playing at the end");
        must(p.it.getCurrentPosition() >= 2950, "position at the end " + p.it.getCurrentPosition());
        p.it.start(); // from the beginning
        Thread.sleep(500);
        must(p.it.getCurrentPosition() < 700, "again, position " + p.it.getCurrentPosition());
        p.follow(view, turned, 2);
        p.it.release();
        return took + " ms, at most " + most + " pictures off";
    }

    private String seek() throws Exception {
        TextureView view = app.put(new TextureView(app), 480, 270);
        Player p = new Player();
        p.it.setDataSource(dir + "a.mp4");
        p.it.setSurface(new Surface(view.getSurfaceTexture()));
        p.it.prepare();
        p.expect("640x360", 2);
        p.expect("prepared", 2);
        p.it.seekTo(1500, MediaPlayer.SEEK_CLOSEST);
        p.expect("sought", 3);
        Thread.sleep(150);
        same(Main.look(app.see(view), 0, 30), 45, "picture at 1.5 s");
        must(Math.abs(p.it.getCurrentPosition() - 1500) < 5, "position " + p.it.getCurrentPosition());
        p.it.seekTo(1500);
        p.expect("sought", 3);
        Thread.sleep(150);
        int key = Main.look(app.see(view), 0, 30);
        must(key >= 27 && key <= 32, "key picture " + key);
        p.it.start();
        p.expect("info 3", 3);
        Thread.sleep(300);
        p.follow(view, 0, 2);
        p.it.pause();
        Thread.sleep(150);
        int at = p.it.getCurrentPosition(), n = Main.look(app.see(view), 0, 30);
        Thread.sleep(300);
        same(p.it.getCurrentPosition(), at, "position in the pause");
        same(Main.look(app.see(view), 0, 30), n, "picture in the pause");
        must(Math.abs(n - at * 30 / 1000) <= 2, "picture " + n + " at " + at);
        p.it.seekTo(200, MediaPlayer.SEEK_CLOSEST); // back, while it waits
        p.expect("sought", 3);
        Thread.sleep(150);
        same(Main.look(app.see(view), 0, 30), 6, "picture at 0.2 s");
        p.it.start();
        Thread.sleep(400);
        p.it.seekTo(2000, MediaPlayer.SEEK_CLOSEST); // while it plays
        p.expect("sought", 3);
        Thread.sleep(300);
        must(p.it.getCurrentPosition() > 2100 && p.it.getCurrentPosition() < 2500, "after seeking to 2 s, position " + p.it.getCurrentPosition());
        p.follow(view, 0, 2);
        p.it.stop();
        p.it.prepare();
        p.expect("640x360", 2);
        p.expect("prepared", 2);
        same(p.it.getCurrentPosition(), 0, "position after stop()");
        p.it.release();
        return null;
    }

    private String speed() throws Exception {
        TextureView view = app.put(new TextureView(app), 480, 270);
        Player p = new Player();
        p.it.setDataSource(dir + "a.mp4");
        p.it.setSurface(new Surface(view.getSurfaceTexture()));
        p.it.prepare();
        p.it.setPlaybackParams(new PlaybackParams().setSpeed(2f)); // this starts it as well
        same(p.it.isPlaying(), true, "playing");
        same(p.it.getPlaybackParams().getSpeed(), 2f, "speed");
        Thread.sleep(400);
        long time = System.nanoTime();
        int at = p.it.getCurrentPosition();
        Thread.sleep(600);
        double is = (p.it.getCurrentPosition() - at) * 1e6 / (System.nanoTime() - time);
        p.follow(view, 0, 1);
        must(is > 1.7 && is < 2.3, "it is " + is + " times as fast");
        p.it.release();
        return "" + is;
    }

    private String loop() throws Exception {
        TextureView view = app.put(new TextureView(app), 480, 270);
        Player p = new Player();
        p.it.setDataSource(dir + "small.mp4"); // a second without sound
        p.it.setSurface(new Surface(view.getSurfaceTexture()));
        p.it.setLooping(true);
        p.it.prepare();
        p.it.start();
        Thread.sleep(2500);
        same(p.it.isPlaying(), true, "playing");
        p.follow(view, 0, 1);
        p.it.setLooping(false);
        p.said.removeIf(x -> !x.equals("complete"));
        same(p.said.size(), 0, "ends so far");
        p.expect("complete", 3);
        p.it.release();
        return null;
    }

    private String surfaces() throws Exception {
        TextureView view = app.put(new TextureView(app), 480, 270);
        Surface surface = new Surface(view.getSurfaceTexture());
        Player p = new Player();
        p.it.setDataSource(dir + "a.mp4");
        p.it.prepare();
        p.it.start(); // nothing to see yet, but it plays
        Thread.sleep(700);
        must(p.it.getCurrentPosition() > 350, "without a surface, position " + p.it.getCurrentPosition());
        p.it.setSurface(surface);
        Thread.sleep(400);
        p.follow(view, 0, 2);
        p.it.setSurface(null);
        surface.release();
        Thread.sleep(100);
        must(p.it.isPlaying(), "it stopped without a surface");
        SurfaceView other = app.put(new SurfaceView(app), 480, 270);
        p.it.pause();
        p.it.setDisplay(other.getHolder());
        Thread.sleep(400);
        int n = Main.look(app.see(other), 0, 30), at = p.it.getCurrentPosition();
        must(Math.abs(n - at * 30 / 1000) <= 1, "picture " + n + " at " + at);
        // The view gets another size, and the picture with it
        app.onMain(() -> { ViewGroup.LayoutParams l = other.getLayoutParams(); l.width = 320; l.height = 180; other.setLayoutParams(l); return null; });
        Thread.sleep(500);
        Bitmap b = app.see(other);
        same(b.getWidth() + "x" + b.getHeight(), "320x180", "size");
        same(Main.look(b, 0, 30), n, "picture in another size");
        p.it.release();
        return null;
    }

    private String video(String from) throws Exception {
        VideoView view = app.onMain(() -> new VideoView(app));
        BlockingQueue<String> said = new LinkedBlockingQueue<>();
        app.onMain(() -> {
            app.root.removeAllViews();
            app.root.addView(view, new android.widget.FrameLayout.LayoutParams(400, 400, Gravity.CENTER));
            view.setOnPreparedListener(p -> { said.add("prepared"); view.start(); });
            view.setOnCompletionListener(p -> said.add("complete"));
            view.setOnErrorListener((p, a, b) -> { said.add("error " + a + " " + b); return true; });
            if (from.startsWith("http")) view.setVideoURI(Uri.parse(from)); else view.setVideoPath(from);
            return null;
        });
        same(said.poll(8, TimeUnit.SECONDS), "prepared", "what it says");
        Thread.sleep(1200);
        same(view.getWidth() + "x" + view.getHeight(), "400x225", "size"); // its shape is the video's
        int before = view.getCurrentPosition(), n = Main.look(app.see(view), 0, 30);
        must(Math.abs(n - before * 30 / 1000) < 5, "picture " + n + " at " + before);
        same(said.poll(8, TimeUnit.SECONDS), "complete", "what it says");
        app.onMain(() -> { view.stopPlayback(); return null; });
        return "picture " + n + " at " + before + " ms";
    }

    private String wrong(String file, String... wanted) throws Exception {
        Player p = new Player();
        try {
            p.it.setDataSource(file);
            p.it.prepareAsync();
            p.expect(wanted[0], 10);
            p.it.reset();
            p.said.clear();
            p.it.setDataSource(dir + "small.mp4"); // and it can be used again
            p.it.prepare();
            p.expect("320x240", 2);
        } finally { p.it.release(); }
        return null;
    }

    private String states() throws Exception {
        Player p = new Player();
        p.it.setDataSource(dir + "a.mp4");
        try {
            p.it.setDataSource(dir + "a.mp4");
            must(false, "two files");
        } catch (IllegalStateException e) { }
        p.it.start(); // not prepared
        p.expect("error -38 0", 3);
        p.it.reset();
        p.said.clear();
        try (android.os.ParcelFileDescriptor fd = android.os.ParcelFileDescriptor.open(new File(dir + "a.mp4"), android.os.ParcelFileDescriptor.MODE_READ_ONLY)) { p.it.setDataSource(fd.getFileDescriptor()); }
        p.it.prepare();
        MediaPlayer.TrackInfo[] tracks = p.it.getTrackInfo();
        same(tracks.length, 2, "number of tracks");
        same(tracks[0].getTrackType() + tracks[1].getTrackType(), MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO + MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO, "types");
        same(p.it.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO) + p.it.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO), 1, "the ones that play");
        p.it.setVolume(0.5f, 0.5f);
        p.it.start();
        Thread.sleep(200);
        Player second = new Player();
        second.it.setDataSource(dir + "small.mp4");
        second.it.prepare();
        p.it.setNextMediaPlayer(second.it);
        p.it.seekTo(2900, MediaPlayer.SEEK_CLOSEST);
        Thread.sleep(700);
        must(second.it.isPlaying(), "the next one does not play");
        p.it.release();
        second.it.release();
        return null;
    }

    /** What apksim plays by itself has to go on working. */
    private String wave() throws Exception {
        File file = new File(app.getCacheDir(), "tone.wav");
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(44 + 44100).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes()).putInt(36 + 44100).put("WAVEfmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 1).putInt(44100).putInt(88200).putShort((short) 2).putShort((short) 16).put("data".getBytes()).putInt(44100);
        java.nio.file.Files.write(file.toPath(), b.array());
        Player p = new Player();
        p.it.setDisplay(null);
        p.it.setDataSource(file.getPath());
        p.it.prepare();
        same(p.it.getDuration(), 500, "duration");
        p.it.start();
        String said;
        do { said = p.said.poll(3, TimeUnit.SECONDS); } while (said != null && !said.equals("complete"));
        same(said, "complete", "what it says");
        p.it.release();
        return null;
    }

    @Override public void all(Main app) throws Exception {
        this.app = app;
        String server = app.getIntent().getStringExtra("server");
        check("MediaPlayer into a TextureView", () -> whole(new TextureView(app), "a.mp4", 0));
        check("MediaPlayer into a SurfaceView", () -> whole(new SurfaceView(app), "a.mp4", 0));
        check("MediaPlayer with a turned video", () -> whole(new SurfaceView(app), "turned.mp4", 90));
        check("seeking and pauses", this::seek);
        check("twice as fast", this::speed);
        check("again and again", this::loop);
        check("surfaces that come and go", this::surfaces);
        check("VideoView", () -> video(dir + "a.mp4"));
        check("VideoView from a server", () -> video(server + "a.mp4"));
        check("calls at the wrong time, tracks, the next player", this::states);
        check("a file that is cut off", () -> wrong(dir + "cut.mp4", "error 1 -2147483648"));
        check("a file that is not there", () -> wrong(server + "none.mp4", "error 1 -1004"));
        check("a file of text from a server", () -> wrong(server + "text.mp4", "error 1 -1010"));
        check("a sound file", this::wave);
    }
}
