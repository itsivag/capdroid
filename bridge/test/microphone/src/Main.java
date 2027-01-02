package dev.apkbox.mictest;

import android.app.Activity;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;
import java.util.Locale;

/** Records for a moment in several ways, and says how loud it was and which tone it heard. It keeps no sound. */
public class Main extends Activity {
    static final int SECONDS = 1;
    static final float[] room = new float[48000 * SECONDS];
    static int tone;
    private TextView text;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(text = new TextView(this));
        onNewIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent it) {
        String ways = it.getStringExtra("ways"), number = it.getStringExtra("number");
        if (ways == null) return;
        for (Class<?> each : new Class<?>[] {Recorder.class, Other.class}) {
            Intent service = new Intent(this, each);
            if (each.getSimpleName().equals(it.getStringExtra("service"))) startForegroundService(service); else stopService(service);
        }
        tone = it.getIntExtra("tone", 1234);
        new Thread(() -> {
            for (String way : ways.split(",")) {
                String said;
                try { said = record(way); } catch (Throwable e) { said = "failed " + e; }
                say(number + " " + way + " " + said);
            }
            say(number + " done");
        }).start();
    }

    private void say(String what) {
        Log.i("MICTEST", what);
        runOnUiThread(() -> text.append(what + "\n"));
    }

    private static String record(String way) {
        long began = System.nanoTime();
        int got, rate = 48000;
        String how = "";
        if (way.startsWith("java")) {
            rate = way.length() > 4 ? Integer.parseInt(way.substring(4)) : 48000;
            int least = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord it = new AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(least, 4096) * 2);
            if (it.getState() != AudioRecord.STATE_INITIALIZED) { it.release(); return "refused"; }
            it.startRecording();
            how = " state " + it.getRecordingState();
            short[] some = new short[960];
            got = 0;
            while (got < rate * SECONDS) {
                int n = it.read(some, 0, Math.min(some.length, rate * SECONDS - got));
                if (n <= 0) { how += " read " + n; break; }
                for (int i = 0; i < n; i++) room[got++] = some[i] / 32768f;
            }
            it.stop();
            it.release();
        } else {
            int[] facts = new int[8];
            got = Native.record(way, room, facts);
            if (got < 0) return "refused " + got;
            rate = facts[0];
            how = " channels " + facts[1] + " sharing " + facts[2] + " mode " + facts[3] + " burst " + facts[4] + " device " + facts[5] + " error " + facts[6] + " xruns " + facts[7];
        }
        return hear(room, got, rate) + String.format(Locale.ROOT, " in %.2f s", (System.nanoTime() - began) / 1e9) + how;
    }

    /** The first quarter is left out: a microphone needs a moment. */
    private static String hear(float[] all, int count, int rate) {
        int from = count / 4, n = count - from, zeros = 0;
        double sum = 0, peak = 0;
        for (int i = from; i < count; i++) {
            sum += all[i] * all[i];
            peak = Math.max(peak, Math.abs(all[i]));
            if (all[i] == 0) zeros++;
        }
        int size = Integer.highestOneBit(Math.max(n, 2));
        double[] re = new double[size], im = new double[size];
        for (int i = 0; i < size && i < n; i++) re[i] = all[from + i] * (0.5 - 0.5 * Math.cos(2 * Math.PI * i / size));
        transform(re, im);
        // How much louder the tone is than what is around it, and the loudest tone there.
        int low = tone / 2 * size / rate, high = tone * 2 * size / rate, best = low;
        double most = 0, around = 0;
        for (int i = low; i < high; i++) {
            double power = re[i] * re[i] + im[i] * im[i];
            around += power;
            if (power > most) { most = power; best = i; }
        }
        return String.format(Locale.ROOT, "frames %d rate %d level %.1f peak %.1f zeros %.0f%% tone %.0f above %.0f dB", count, rate,
                10 * Math.log10(sum / Math.max(1, n) + 1e-20), 20 * Math.log10(peak + 1e-10), 100.0 * zeros / Math.max(1, n),
                most > 0 ? best * (double) rate / size : 0, most > 0 ? 10 * Math.log10(most / (around / (high - low))) : 0);
    }

    private static void transform(double[] re, double[] im) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) { double t = re[i]; re[i] = re[j]; re[j] = t; }
        }
        for (int size = 2; size <= n; size *= 2)
            for (int start = 0; start < n; start += size)
                for (int k = 0; k < size / 2; k++) {
                    double angle = -2 * Math.PI * k / size, c = Math.cos(angle), s = Math.sin(angle);
                    int a = start + k, b = a + size / 2;
                    double x = re[b] * c - im[b] * s, y = re[b] * s + im[b] * c;
                    re[b] = re[a] - x; im[b] = im[a] - y; re[a] += x; im[a] += y;
                }
    }
}
