package dev.apkbox.bridge;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.media.AudioFormat;
import android.os.Binder;
import android.os.IBinder;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import android.speech.tts.TextToSpeech;
import android.speech.tts.TextToSpeechService;
import android.speech.tts.Voice;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The phone's text-to-speech engine, with the Mac's own voices. Android's TextToSpeechService does the queue, the callbacks and
 * the playing; the Mac's `say` writes each piece of text to a sound file, which makes no sound itself. The engine lives in the
 * app that speaks. Engines that are apps on the phone work as well.
 */
final class Speech {
    private static final String ENGINE = "dev.apkbox.speech";
    private static final int RATE = 22050;
    private static File folder;
    private static Engine engine;
    private static final ExecutorService work = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "apkbox-speech");
        thread.setDaemon(true);
        return thread;
    });

    static void install(File bus) {
        Hooks.service("texttospeech", "android.speech.tts.ITextToSpeechManager", (method, args) -> {
            if (!method.getName().equals("createSession")) return null;
            work.execute(() -> connect((String) args[0], args[1]));
            return Bars.DONE;
        });
        folder = bus;
    }

    /** Adds the engine to the services that an intent finds. */
    static List<ResolveInfo> add(List<ResolveInfo> found, Intent intent) {
        if (folder == null || !TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE.equals(intent.getAction()) || intent.getComponent() != null || intent.getPackage() != null && !intent.getPackage().equals(ENGINE)) return found;
        ResolveInfo it = new ResolveInfo();
        it.serviceInfo = new ServiceInfo();
        it.serviceInfo.packageName = ENGINE;
        it.serviceInfo.name = Engine.class.getName();
        it.serviceInfo.nonLocalizedLabel = "Mac voices";
        it.serviceInfo.exported = true;
        it.serviceInfo.applicationInfo = new ApplicationInfo();
        it.serviceInfo.applicationInfo.packageName = ENGINE;
        it.serviceInfo.applicationInfo.flags = ApplicationInfo.FLAG_SYSTEM; // so it is the first choice
        List<ResolveInfo> all = new ArrayList<>(found);
        all.add(0, it);
        return all;
    }

    private static void connect(String name, Object client) {
        try {
            if (!ENGINE.equals(name)) {
                bind(name, client);
                return;
            }
            if (engine == null) {
                if (Voices.all().isEmpty()) throw new IOException("the Mac has no voices");
                Engine it = new Engine();
                Hidden.run(it, "attachBaseContext", Hidden.app());
                it.onCreate();
                engine = it;
            }
            Hidden.run(client, "onConnected", session(() -> {}), engine.onBind(new Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)));
        } catch (IOException | RuntimeException | AssertionError e) {
            Bridge.log("no text-to-speech", e);
            Hidden.run(client, "onError", "" + e.getMessage());
        }
    }

    /** An engine that is an app. */
    private static void bind(String name, Object client) {
        Context app = Hidden.app();
        ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName of, IBinder service) { Hidden.run(client, "onConnected", session(() -> app.unbindService(this)), service); }
            @Override public void onServiceDisconnected(ComponentName of) { Hidden.run(client, "onDisconnected"); }
        };
        if (!app.bindService(new Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage(name), connection, Context.BIND_AUTO_CREATE)) Hidden.run(client, "onError", "Failed to bind to " + name);
    }

    private static Object session(Runnable end) {
        IBinder binder = new Binder();
        boolean[] over = {false};
        return Hooks.front("android.speech.tts.ITextToSpeechSession", (method, args) -> {
            if (method.getName().equals("asBinder")) return binder;
            if (method.getName().equals("disconnect") && !over[0]) {
                over[0] = true;
                end.run();
            }
            return null;
        });
    }

    /** What apps start to see which languages are there: the answer to TextToSpeech.Engine.ACTION_CHECK_TTS_DATA, else null. */
    static Intent check(Intent intent) {
        if (folder == null || !TextToSpeech.Engine.ACTION_CHECK_TTS_DATA.equals(intent.getAction()) || intent.getPackage() != null && !intent.getPackage().equals(ENGINE)) return null;
        HashSet<String> all = new HashSet<>();
        for (Voices.One each : Voices.all().values()) all.add(each.country.isEmpty() ? each.language : each.language + "-" + each.country);
        return new Intent().putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES, new ArrayList<>(all)).putStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES, new ArrayList<>());
    }

    private static Process say(String... args) throws IOException {
        List<String> all = new ArrayList<>(Arrays.asList(args));
        all.add(0, "/usr/bin/say");
        ProcessBuilder it = new ProcessBuilder(all);
        it.environment().keySet().removeIf(name -> name.startsWith("DYLD_") || name.startsWith("LD_"));
        it.environment().put("LANG", "en_US.UTF-8");
        return it.redirectError(ProcessBuilder.Redirect.to(new File("/dev/null"))).start();
    }

    private static final class Voices {
        static final class One {
            final String name, language, country;    // these with three letters, as Android's engines have them
            final Locale locale;
            One(String name, Locale locale) {
                this.name = name;
                this.locale = locale;
                language = locale.getISO3Language();
                country = locale.getISO3Country();
            }
        }

        // Voices that nobody wants without asking for them: jokes and instruments, and those that every language has.
        private static final List<String> odd = Arrays.asList("Albert", "Bad News", "Bahh", "Bells", "Boing", "Bubbles", "Cellos", "Good News", "Jester", "Organ", "Superstar", "Trinoids", "Whisper", "Wobble", "Zarvox",
                "Fred", "Junior", "Kathy", "Ralph", "Eddy", "Flo", "Grandma", "Grandpa", "Reed", "Rocko", "Sandy", "Shelley");
        private static final List<String> homes = Arrays.asList("USA", "ESP", "FRA", "BRA", "CHN", "NLD", "DEU", "ITA"); // of languages with more than one country
        private static Map<String, One> all;

        /** Every voice by its name. */
        static synchronized Map<String, One> all() {
            if (all != null) return all;
            Map<String, One> found = new LinkedHashMap<>();
            try {
                Process it = say("-v", "?");
                String list = new String(read(it.getInputStream()), StandardCharsets.UTF_8);
                java.util.regex.Matcher line = java.util.regex.Pattern.compile("(?m)^(.+?) +([a-z]{2,3})_([A-Z]{2}|[0-9]{3}) +#").matcher(list);
                while (line.find()) {
                    try {
                        String name = line.group(1), one = name.replaceAll(" \\([^()]*\\([^()]*\\)\\)$", "");
                        if (!odd.contains(one)) name = one;     // macOS says "Anna" now and "Anna (German (Germany))" then
                        found.putIfAbsent(name, new One(name, new Locale(line.group(2), line.group(3).length() == 2 ? line.group(3) : "")));
                    } catch (MissingResourceException e) {
                        // a language without a code of three letters
                    }
                }
            } catch (IOException e) {
                Bridge.log("the Mac's voices are not known", e);
            }
            return all = found;
        }

        /** The best voice for a language, and for a country if one of its voices is there. */
        static One best(String language, String country) {
            String here = Locale.getDefault().getLanguage().equals(short2(language)) ? iso(Locale.getDefault()) : "";
            One best = null;
            int most = -1;
            for (One each : all().values()) {
                if (!same(each.language, each.locale.getLanguage(), language)) continue;
                boolean plain = !odd.contains(each.name.replaceAll(" \\(.*", ""));
                int points = (country != null && !country.isEmpty() && same(each.country, each.locale.getCountry(), country) ? 8 : 0) + (each.country.equals(here) ? 4 : 0) + (homes.contains(each.country) ? 2 : 0) + (plain ? 1 : 0);
                if (points > most) {
                    most = points;
                    best = each;
                }
            }
            return best;
        }

        private static String short2(String language) {
            for (One each : all().values()) if (each.language.equalsIgnoreCase(language)) return each.locale.getLanguage();
            return language;
        }

        private static String iso(Locale of) {
            try {
                return of.getISO3Country();
            } catch (MissingResourceException e) {
                return "";
            }
        }

        static boolean same(String three, String two, String wanted) { return three.equalsIgnoreCase(wanted) || two.equalsIgnoreCase(wanted); }
    }

    private static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        byte[] part = new byte[8192];
        for (int n; (n = in.read(part)) > 0; ) all.write(part, 0, n);
        return all.toByteArray();
    }

    public static final class Engine extends TextToSpeechService {
        private volatile String[] now = {"eng", "USA", ""};
        private volatile boolean stopped;
        private Process saying;

        @Override protected int onIsLanguageAvailable(String language, String country, String variant) {
            Voices.One it = language == null || language.isEmpty() ? null : Voices.best(language, country);
            if (it == null) return TextToSpeech.LANG_NOT_SUPPORTED;
            return country != null && !country.isEmpty() && Voices.same(it.country, it.locale.getCountry(), country) ? TextToSpeech.LANG_COUNTRY_AVAILABLE : TextToSpeech.LANG_AVAILABLE;
        }

        @Override protected String[] onGetLanguage() { return now; }

        @Override protected int onLoadLanguage(String language, String country, String variant) {
            int how = onIsLanguageAvailable(language, country, variant);
            if (how >= TextToSpeech.LANG_AVAILABLE) now = new String[] {language, how == TextToSpeech.LANG_AVAILABLE ? "" : country, ""};
            return how;
        }

        @Override public List<Voice> onGetVoices() {
            List<Voice> all = new ArrayList<>();
            for (Voices.One each : Voices.all().values()) all.add(new Voice(each.name, each.locale, Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, false, Collections.emptySet()));
            return all;
        }

        @Override public String onGetDefaultVoiceNameFor(String language, String country, String variant) {
            Voices.One it = Voices.best(language, country);
            return it == null ? null : it.name;
        }

        @Override public int onIsValidVoiceName(String name) { return Voices.all().containsKey(name) ? TextToSpeech.SUCCESS : TextToSpeech.ERROR; }
        @Override public int onLoadVoice(String name) { return onIsValidVoiceName(name); }

        @Override protected void onStop() {
            stopped = true;
            synchronized (this) {
                if (saying != null) saying.destroy();
            }
        }

        @Override protected void onSynthesizeText(SynthesisRequest request, SynthesisCallback callback) {
            stopped = false;
            Voices.One voice = Voices.all().get("" + request.getVoiceName());
            if (voice == null) voice = Voices.best(request.getLanguage(), request.getCountry());
            if (voice == null) {
                callback.error(TextToSpeech.ERROR_NOT_INSTALLED_YET);
                return;
            }
            if (callback.start(RATE, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) return;
            String how = request.getPitch() == 100 ? "" : String.format(Locale.ROOT, "[[pbas %+.1f]] ", 12 * Math.log(Math.max(25, Math.min(400, request.getPitch())) / 100.0) / Math.log(2)); // in semitones
            try {
                for (String part : parts(request.getCharSequenceText().toString(), voice.locale)) {
                    byte[] sound = sound(voice, request.getSpeechRate(), how + part.replace("[[", "[ [")); // the Mac takes these for commands
                    if (stopped) return;
                    for (int at = 0, most = callback.getMaxBufferSize() & ~1; at < sound.length; at += most) {
                        if (callback.audioAvailable(sound, at, Math.min(most, sound.length - at)) != TextToSpeech.SUCCESS) return;
                    }
                }
                callback.done();
            } catch (IOException e) {
                if (stopped) return;
                Bridge.log("could not say it", e);
                callback.error(TextToSpeech.ERROR_SYNTHESIS);
            }
        }

        /** Whole sentences, the first alone: it is heard while the others are made. */
        private static List<String> parts(String text, Locale locale) {
            List<String> all = new ArrayList<>();
            BreakIterator ends = BreakIterator.getSentenceInstance(locale);
            ends.setText(text);
            StringBuilder part = new StringBuilder();
            for (int from = ends.first(), to = ends.next(); to != BreakIterator.DONE; from = to, to = ends.next()) {
                part.append(text, from, to);
                if (part.length() < 300 && !all.isEmpty() || part.toString().trim().isEmpty()) continue;
                all.add(part.toString());
                part.setLength(0);
            }
            if (!part.toString().trim().isEmpty()) all.add(part.toString());
            return all;
        }

        private byte[] sound(Voices.One voice, int rate, String text) throws IOException {
            folder.mkdirs();
            File file = File.createTempFile("speech", ".wav", folder);
            try {
                Process it = say("-v", voice.name, "-r", "" + Math.max(40, Math.min(700, 175 * rate / 100)), "--file-format=WAVE", "--data-format=LEI16@" + RATE, "-o", file.getPath(), "-f", "-");
                synchronized (this) {
                    saying = it;
                    if (stopped) it.destroy();
                }
                try (OutputStream in = it.getOutputStream()) {
                    in.write(text.getBytes(StandardCharsets.UTF_8));
                }
                int end = it.waitFor();
                if (end != 0) throw new IOException("say ended with " + end);
                return samples(Files.readAllBytes(file.toPath()));
            } catch (InterruptedException e) {
                throw new IOException(e);
            } finally {
                synchronized (this) {
                    saying = null;
                }
                file.delete();
            }
        }

        /** What is in the "data" part of a WAVE file. */
        private static byte[] samples(byte[] file) throws IOException {
            ByteBuffer in = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
            for (int at = 12; at + 8 <= file.length; ) {
                int size = in.getInt(at + 4);
                if (in.getInt(at) == 0x61746164) return Arrays.copyOfRange(file, at + 8, Math.min(file.length, at + 8 + size) & ~1);
                at += 8 + size + (size & 1);
            }
            throw new IOException("no sound in the file");
        }
    }
}
