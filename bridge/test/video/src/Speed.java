package dev.apkbox.videotest;

import static dev.apkbox.videotest.Main.*;

import android.media.*;
import android.os.*;
import android.view.*;
import java.io.File;
import java.util.*;

/** How fast it is, and whether it gives back what it takes. */
public class Speed implements Main.Group {
    Main app;

    /** The best of three, as other programs may keep the Mac busy. */
    private String fast(String file, boolean shown) throws Exception {
        double best = 0;
        for (int i = 0; i < 3; i++) best = Math.max(best, once(file, shown));
        must(best > 90, "only " + best + " pictures a second");
        return Math.round(best) + " pictures a second";
    }
    private double once(String file, boolean shown) throws Exception {
        SurfaceView view = app.put(new SurfaceView(app), ViewGroup.LayoutParams.MATCH_PARENT, 608);
        MediaExtractor x = open(file, "video/");
        MediaCodec codec = Codec.start(x, view.getHolder().getSurface(), 0);
        long start = System.nanoTime();
        int n = Codec.decode(codec, x, (c, index, info, i) -> {
            if (!shown) return true;
            c.releaseOutputBuffer(index, true);
            return false;
        });
        codec.release();
        return n * 1e9 / (System.nanoTime() - start);
    }

    /** Each picture at its time, as a player does it: how many are too late or left out. */
    private String steady(String file, int fps) throws Exception {
        SurfaceView view = app.put(new SurfaceView(app), ViewGroup.LayoutParams.MATCH_PARENT, 608);
        MediaExtractor x = open(file, "video/");
        MediaCodec codec = Codec.start(x, view.getHolder().getSurface(), 0);
        HandlerThread thread = new HandlerThread("rendered");
        thread.start();
        List<Long> off = Collections.synchronizedList(new ArrayList<>());
        long[] start = {0};
        codec.setOnFrameRenderedListener((c, time, nano) -> off.add((nano - start[0] - time * 1000) / 1000), new Handler(thread.getLooper()));
        long cpu = android.os.Process.getElapsedCpuTime();
        int n = Codec.decode(codec, x, (c, index, info, i) -> {
            if (i == 0) start[0] = System.nanoTime() + 200_000_000;
            long at = start[0] + info.presentationTimeUs * 1000, wait = at - System.nanoTime() - 40_000_000;
            if (wait > 0) Thread.sleep(wait / 1_000_000);
            c.releaseOutputBuffer(index, at);
            return false;
        });
        cpu = android.os.Process.getElapsedCpuTime() - cpu;
        codec.release();
        thread.quitSafely();
        thread.join();
        int late = 0;
        for (long each : off) if (each > 1_000_000 / fps) late++;
        Collections.sort(off);
        must(n - off.size() <= n / 50 && late <= n / 50, (n - off.size()) + " left out and " + late + " late, of " + n);
        return n + " pictures, " + (n - off.size()) + " left out, " + late + " late by a picture, half of them within " + off.get(off.size() / 2) + " us; " + cpu * fps / n / 10 + "% of a processor";
    }

    private static int weights;
    /** Megabytes. The script answers. */
    static double weigh() throws Exception {
        Thread.sleep(300);
        File answer = new File(dir, "weight" + ++weights);
        android.util.Log.i("VIDEOTEST", "weigh " + answer);
        for (int i = 0; i < 100 && !answer.exists(); i++) Thread.sleep(100);
        String[] said = new String(java.nio.file.Files.readAllBytes(answer.toPath())).trim().split(" ");
        return Double.parseDouble(said[0]) * (said[1].equals("KB") ? 1 / 1024.0 : said[1].equals("GB") ? 1024 : 1);
    }

    private String memory(int rounds, Main.Check once) throws Exception {
        for (int i = 0; i < 3; i++) once.run();
        System.gc();
        double before = weigh();
        for (int i = 0; i < rounds; i++) once.run();
        System.gc();
        double after = weigh();
        must(after - before < 60, "from " + before + " to " + after + " MB");
        return "from " + Math.round(before) + " to " + Math.round(after) + " MB in " + rounds + " rounds";
    }

    @Override public void all(Main app) throws Exception {
        this.app = app;
        check("1080p, decoded only", () -> fast("hd60.mp4", false));
        check("1080p, all shown", () -> fast("hd60.mp4", true));
        check("1080p at 30", () -> steady("hd30.mp4", 30));
        check("1080p at 60", () -> steady("hd60.mp4", 60));
        check("memory of a codec", () -> memory(12, () -> "" + once("hd60.mp4", true)));
        check("memory of pictures", () -> memory(25, () -> {
            try (MediaMetadataRetriever r = new MediaMetadataRetriever()) {
                r.setDataSource(dir + "hd30.mp4");
                r.getFrameAtTime(500_000, MediaMetadataRetriever.OPTION_CLOSEST).recycle();
            }
            return null;
        }));
        check("memory of a player", () -> memory(12, () -> {
            MediaPlayer p = new MediaPlayer();
            p.setDataSource(dir + "hd60.mp4");
            p.setDisplay(((SurfaceView) app.root.getChildAt(0)).getHolder());
            p.prepare();
            p.start();
            Thread.sleep(250);
            p.release();
            return null;
        }));
        check("codecs that nobody gives back", () -> {
            for (int i = 0; i < 24; i++) {
                MediaCodec c = Codec.start(open("a.mp4", "video/"), null, 0);
                c.dequeueInputBuffer(1000);
            }
            System.gc();
            return null; // the script sees whether the process is still there
        });
    }
}
