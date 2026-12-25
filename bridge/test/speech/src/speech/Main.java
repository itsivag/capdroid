package speech;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.speech.SpeechRecognizer;
import android.speech.tts.*;
import android.util.Log;
import java.io.File;
import java.nio.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;

/** Speaks to files, and to a sound output that goes nowhere (--audio null). */
public class Main extends Activity {
    private TextToSpeech it;
    private final BlockingQueue<String> heard = new LinkedBlockingQueue<>();
    private final CompletableFuture<String> data = new CompletableFuture<>();

    private static void say(String what) { Log.i("SPEECH", ": " + what); }
    private static void check(String what, Object expected, Object got) { say(("" + expected).equals("" + got) ? "pass " + what : "FAIL " + what + " | expected " + expected + " | got " + got); }
    private void hear(String what, String... expected) throws InterruptedException {
        List<String> got = new ArrayList<>();
        for (String each : expected) got.add(heard.poll(20, TimeUnit.SECONDS));
        check(what, Arrays.asList(expected), got);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        startActivityForResult(new Intent(TextToSpeech.Engine.ACTION_CHECK_TTS_DATA), 3);
        CompletableFuture<Integer> ready = new CompletableFuture<>();
        it = new TextToSpeech(this, ready::complete);
        new Thread(() -> {
            try {
                check("starts", TextToSpeech.SUCCESS, ready.get(15, TimeUnit.SECONDS));
                test();
            } catch (Throwable e) {
                say("FAIL threw " + Log.getStackTraceString(e));
            }
            say("done");
        }).start();
    }

    @Override protected void onActivityResult(int request, int result, Intent back) {
        List<String> all = back == null ? null : back.getStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES);
        data.complete(result + " " + (all != null && all.contains("eng-USA")));
    }

    /** Milliseconds of sound in a file, and how often it crosses the middle per second: higher voices do so more often. */
    private static int[] sound(File file) throws Exception {
        byte[] all = Files.readAllBytes(file.toPath());
        ShortBuffer in = ByteBuffer.wrap(all, 44, all.length - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        int n = in.remaining(), loud = 0;
        for (int i = 0; i < n; i++) loud = Math.max(loud, Math.abs(in.get(i)));
        return new int[] {n * 10 / 221, loud, (int) ("RIFF".equals(new String(all, 0, 4)) ? 1 : 0)};
    }

    private int[] file(String id, String text) throws Exception {
        File file = new File(getFilesDir(), id + ".wav");
        check(id + " is taken", TextToSpeech.SUCCESS, it.synthesizeToFile(text, new Bundle(), file, id));
        hear(id + " tells its progress", "start " + id, "done " + id);
        return sound(file);
    }

    private void test() throws Exception {
        check("engine", "dev.apkbox.speech", it.getDefaultEngine());
        check("engines", "Mac voices", it.getEngines().get(0).label);
        check("data", TextToSpeech.Engine.CHECK_VOICE_DATA_PASS + " true", data.get(5, TimeUnit.SECONDS));
        check("languages", TextToSpeech.LANG_COUNTRY_AVAILABLE + " " + TextToSpeech.LANG_COUNTRY_AVAILABLE + " " + TextToSpeech.LANG_AVAILABLE + " " + TextToSpeech.LANG_NOT_SUPPORTED,
                it.isLanguageAvailable(Locale.US) + " " + it.isLanguageAvailable(Locale.GERMANY) + " " + it.isLanguageAvailable(Locale.ENGLISH) + " " + it.isLanguageAvailable(new Locale("tlh")));
        it.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { heard.add("start " + id); }
            @Override public void onDone(String id) { heard.add("done " + id); }
            @Override public void onError(String id) { heard.add("error " + id); }
            @Override public void onError(String id, int code) { heard.add("error " + id + " " + code); }
            @Override public void onStop(String id, boolean interrupted) { heard.add("stop " + id + " " + interrupted); }
        });
        check("a language", TextToSpeech.LANG_COUNTRY_AVAILABLE, it.setLanguage(Locale.US));
        check("its voice", "en_US true", it.getVoice().getLocale() + " " + it.getVoice().getName().startsWith("Samantha"));
        String text = "The quick brown fox jumps over the lazy dog. It does so every day.";
        int[] plain = file("plain", text);
        check("a sound file", "true true 1", (plain[0] > 2000 && plain[0] < 9000) + " " + (plain[1] > 1000) + " " + plain[2]);
        it.setSpeechRate(2);
        int[] fast = file("fast", text);
        check("twice as fast", true, fast[0] < plain[0] * .75);
        it.setSpeechRate(1);
        it.setPitch(1.6f);
        file("high", text);
        check("another pitch", false, Arrays.equals(Files.readAllBytes(new File(getFilesDir(), "plain.wav").toPath()), Files.readAllBytes(new File(getFilesDir(), "high.wav").toPath())));
        it.setPitch(1);
        file("again", text);
        check("and back", plain[0], sound(new File(getFilesDir(), "again.wav"))[0]);
        check("no commands for the Mac", true, file("commands", "one [[slnc 9000]] two")[0] < 7000);
        check("a language by its voice", "de_DE", language());
        check("a German sound", true, file("german", "Grüße aus München")[1] > 1000);
        it.setLanguage(Locale.US);
        it.speak("One.", TextToSpeech.QUEUE_FLUSH, null, "a");
        it.speak("Two.", TextToSpeech.QUEUE_ADD, null, "b");
        hear("one after the other", "start a", "done a", "start b", "done b");
        it.speak(text, TextToSpeech.QUEUE_FLUSH, null, "long");
        it.speak("Never.", TextToSpeech.QUEUE_ADD, null, "never");
        hear("a long one begins", "start long");
        check("is speaking", true, it.isSpeaking());
        it.stop();
        Set<String> both = new TreeSet<>(Arrays.asList("" + heard.poll(5, TimeUnit.SECONDS), "" + heard.poll(5, TimeUnit.SECONDS)));
        check("stops, with what waits", "[stop long true, stop never false]", both);
        SystemClock.sleep(300);
        check("is quiet", false, it.isSpeaking());
        it.speak("Good bye.", TextToSpeech.QUEUE_FLUSH, null, "end");
        hear("speaks again", "start end", "done end");
        it.shutdown();
        check("no dictation", false, SpeechRecognizer.isRecognitionAvailable(this));
        File home = new File(System.getenv("HOME"));
        check("nothing left in the app's home", false, new File(home, "Library").exists());
    }

    private String language() {
        for (Voice each : it.getVoices()) if (each.getName().equals("Anna")) it.setVoice(each);
        return "" + it.getVoice().getLocale();
    }
}
