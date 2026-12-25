package dev.apkbox.bridge;

import android.app.ActivityOptions;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Parcel;
import android.service.notification.StatusBarNotification;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Tells capdroid which notifications this app shows, for the notification tray, and does what is chosen there.
 * NAME.notes in the bus folder lists them. NAME.tray is a socket that takes requests, with tabs between the words:
 * "open KEY", "dismiss KEY", "action KEY NUMBER TEXT" (the text is a reply, or empty), "volume PERCENT", "launch",
 * "screen on", "screen off", "holes" (they changed: see Cutout), and "background 1", "background 0" (the user did not choose to leave), "pip" and "foreground": see Life. "press NUMBER": a button of the small picture, see Pip.
 *
 * Notifications stay when the app's process ends, as on Android. NAME.kept has what the next process needs to act on
 * them, and NAME.gone the keys of those dismissed in between.
 */
final class Notes {
    private static final Semaphore changed = new Semaphore(0);
    private static File folder;
    private static String name, written = "";

    /** Before the app runs. */
    static void watch(String bus, String instance) {
        folder = new File(bus);
        name = instance;
        try {
            restore();
        } catch (Exception e) {
            Bridge.log("cannot restore the notifications", e);
        }
        Hooks.service("notification", "android.app.INotificationManager", (method, args) -> {
            // Whatever the app does, look at the result a moment later.
            String what = method.getName();
            if (what.startsWith("enqueue") || what.startsWith("cancel") || what.startsWith("delete")) changed.release();
            if (what.startsWith("createNotificationChannel") || what.startsWith("enqueue")) Permits.channel();
            if (what.equals("cancelAllNotifications")) keep(it -> false);
            if (what.equals("cancelNotificationWithTag")) keep(it -> !it.is((String) args[2], (Integer) args[3]));
            return null;
        });
        thread("apkbox-notes", () -> {
            while (Hidden.app() == null) Thread.sleep(20);
            tellLate();
            while (true) {
                changed.tryAcquire(3, TimeUnit.SECONDS); // services in the foreground post theirs another way
                Thread.sleep(60);
                changed.drainPermits();
                write();
            }
        });
        thread("apkbox-tray", () -> {
            int door = Sockets.listen(new File(folder, name + ".tray").getPath());
            if (door < 0) throw new IOException("cannot listen: error " + -door);
            for (int fd; (fd = Sockets.accept(door)) >= 0; ) {
                if (fd > 0) serve(fd);
            }
        });
    }

    interface Work { void run() throws Exception; }

    static void thread(String name, Work work) {
        Thread thread = new Thread(() -> {
            try {
                work.run();
            } catch (Exception e) {
                Bridge.log(name + " stopped", e);
            }
        }, name);
        thread.setDaemon(true);
        thread.start();
    }

    private static StatusBarNotification[] active() {
        Application app = Hidden.app();
        return app == null ? new StatusBarNotification[0] : app.getSystemService(NotificationManager.class).getActiveNotifications();
    }

    private static String text(Notification n, String key) {
        CharSequence text = n.extras.getCharSequence(key);
        return text == null ? "" : text.toString();
    }

    private static void write() {
        try {
            JSONArray all = new JSONArray();
            StatusBarNotification[] active = active();
            List<Kept> live = new ArrayList<>();
            for (StatusBarNotification each : active) {
                Notification n = each.getNotification();
                boolean hidden = false; // the summary of a group stands for the others where they do not fit
                if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
                    for (StatusBarNotification other : active) hidden |= other != each && n.getGroup() != null && n.getGroup().equals(other.getNotification().getGroup());
                }
                if (hidden) continue;
                NotificationChannel channel = Hidden.app().getSystemService(NotificationManager.class).getNotificationChannel(n.getChannelId());
                String title = text(n, Notification.EXTRA_TITLE), more = text(n, Notification.EXTRA_BIG_TEXT);
                JSONObject shown = new JSONObject().put("key", each.getKey()).put("title", title)
                        .put("text", more.isEmpty() ? text(n, Notification.EXTRA_TEXT) : more)
                        .put("when", n.when > 0 ? n.when : each.getPostTime()).put("icon", picture(n.getSmallIcon()))
                        .put("ongoing", !each.isClearable())
                        .put("silent", channel != null && channel.getImportance() <= NotificationManager.IMPORTANCE_LOW)
                        .put("alert", channel != null && channel.getImportance() >= NotificationManager.IMPORTANCE_HIGH ? alert(each) : 0)
                        .put("actions", actions(n)).put("progress", progress(n)).put("picture", picture(each))
                        .put("service", (n.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0);
                all.put(shown);
                live.add(new Kept(each, shown));
            }
            keep(old -> live.stream().noneMatch(one -> one.is(old.tag, old.id))); // it was posted again
            synchronized (kept) {
                for (Kept each : kept) all.put(each.shown);
                live.addAll(kept);
            }
            String now = all.toString();
            if (now.equals(written)) return;
            replace(new File(folder, name + ".kept"), save(live));
            replace(new File(folder, name + ".notes"), now.getBytes(StandardCharsets.UTF_8));
            written = now;
        } catch (Exception e) {
            Bridge.log("cannot list the notifications", e);
        }
    }

    private static final Map<String, Long> alerts = new HashMap<>();

    /** When it last asked for attention: a new number makes it pop up. */
    private static long alert(StatusBarNotification each) {
        boolean once = (each.getNotification().flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0;
        if (!once || !alerts.containsKey(each.getKey())) alerts.put(each.getKey(), each.getPostTime());
        return alerts.get(each.getKey());
    }

    /** The first input of an action that takes any text, or null. */
    private static RemoteInput input(RemoteInput[] all) {
        if (all != null) {
            for (RemoteInput input : all) if (input.getAllowFreeFormInput()) return input;
        }
        return null;
    }

    private static JSONArray actions(Notification n) throws Exception {
        JSONArray all = new JSONArray();
        for (int i = 0; n.actions != null && i < n.actions.length; i++) {
            Notification.Action action = n.actions[i];
            all.put(new JSONObject().put("title", String.valueOf(action.title)).put("reply", input(action.getRemoteInputs()) != null)
                    .put("screen", action.actionIntent != null && action.actionIntent.isActivity()));
        }
        return all;
    }

    private static Object progress(Notification n) throws Exception {
        int max = n.extras.getInt(Notification.EXTRA_PROGRESS_MAX);
        boolean busy = n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE);
        if (max <= 0 && !busy) return JSONObject.NULL;
        return new JSONObject().put("max", max).put("now", n.extras.getInt(Notification.EXTRA_PROGRESS)).put("busy", busy);
    }

    private static final Map<String, String> pictures = new HashMap<>(); // key and time -> file

    /** The big picture, or else the large icon, as a file. */
    private static String picture(StatusBarNotification each) {
        String id = each.getKey() + " " + each.getPostTime(), known = pictures.get(id);
        if (known != null) return known;
        pictures.keySet().removeIf(old -> old.startsWith(each.getKey() + " "));
        String path = "";
        try {
            Bundle extras = each.getNotification().extras;
            Object picture = extras.get(Notification.EXTRA_PICTURE);
            if (picture == null) picture = extras.get(Notification.EXTRA_PICTURE_ICON);
            if (picture == null) picture = each.getNotification().getLargeIcon();
            Drawable drawable = picture instanceof Bitmap ? new BitmapDrawable(Hidden.app().getResources(), (Bitmap) picture)
                    : picture instanceof Icon ? ((Icon) picture).loadDrawable(Hidden.app()) : null;
            if (drawable != null && drawable.getIntrinsicWidth() > 0 && drawable.getIntrinsicHeight() > 0) {
                float scale = Math.min(1, 1000f / Math.max(drawable.getIntrinsicWidth(), drawable.getIntrinsicHeight()));
                // One file for each notification, under a new name when it changes.
                String file = name + "-p" + Integer.toHexString(each.getKey().hashCode());
                File[] before = folder.listFiles((f, other) -> other.startsWith(file + "-"));
                path = save(drawable, Math.max(1, Math.round(drawable.getIntrinsicWidth() * scale)),
                        Math.max(1, Math.round(drawable.getIntrinsicHeight() * scale)), new File(folder, file + "-" + each.getPostTime() + ".png"));
                for (File old : before) if (!old.getPath().equals(path)) old.delete();
            }
        } catch (IOException | RuntimeException e) {
            Bridge.log("cannot save a picture", e);
        }
        pictures.put(id, path);
        return path;
    }

    private static String save(Drawable drawable, int width, int height, File file) throws IOException {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        drawable.setBounds(0, 0, width, height);
        drawable.draw(new Canvas(bitmap));
        File part = new File(file.getPath() + ".part");
        try (FileOutputStream out = new FileOutputStream(part)) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        return part.renameTo(file) ? file.getPath() : "";
    }

    static void replace(File file, byte[] bytes) throws IOException {
        File part = new File(file.getPath() + ".part");
        Files.write(part.toPath(), bytes);
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    /** The small icon as a file, which is made once. */
    private static String picture(Icon icon) {
        if (icon == null) return "";
        String id = icon.getType() == Icon.TYPE_RESOURCE ? "r" + icon.getResId() : "h" + Integer.toHexString(icon.toString().hashCode());
        File file = new File(folder, name + "-" + id + ".png");
        if (file.exists()) return file.getPath();
        try {
            Drawable drawable = icon.loadDrawable(Hidden.app());
            return drawable == null ? "" : save(drawable, 72, 72, file);
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }

    /** One request: its length in 4 bytes, then its text. */
    private static void serve(int fd) {
        byte[] size = new byte[4];
        if (Sockets.read(fd, size, 4)) {
            int n = ByteBuffer.wrap(size).getInt();
            byte[] bytes = new byte[Math.max(0, Math.min(n, 65536))];
            if (Sockets.read(fd, bytes, bytes.length)) {
                String[] words = new String(bytes, StandardCharsets.UTF_8).split("\t", 4);
                try {
                    act(words);
                } catch (Exception e) {
                    Bridge.log("cannot do: " + words[0], e);
                }
                changed.release();
            }
        }
        Sockets.shut(fd);
        Sockets.close(fd);
    }

    private static void act(String[] words) throws Exception {
        String what = words[0];
        while (Hidden.app() == null) Thread.sleep(20); // it was just started for this
        if (what.equals("press")) { Pip.press(Integer.parseInt(words[1])); return; }
        if (what.equals("background") || what.equals("foreground") || what.equals("pip")) {
            boolean done = what.equals("background") ? Life.background(words[1].equals("1")) : what.equals("pip") ? Life.pip()
                    : Life.foreground(words.length > 1 ? Integer.parseInt(words[1]) : -1);
            if (!done) throw new IOException("not done");
            return;
        }
        if (what.equals("screen")) {
            boolean on = words[1].equals("on");
            Broadcasts.system(on ? Intent.ACTION_SCREEN_ON : Intent.ACTION_SCREEN_OFF);
            if (on) Broadcasts.system(Intent.ACTION_USER_PRESENT);
            return;
        }
        if (what.equals("holes")) { Cutout.changed(); return; }
        if (what.equals("volume")) {
            AudioManager audio = Hidden.app().getSystemService(AudioManager.class);
            int most = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            Bars.quietly(() -> audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(Integer.parseInt(words[1]) * most / 100f), 0));
            return;
        }
        if (what.equals("launch")) { // from the home screen, while it runs without a screen
            Application app = Hidden.app();
            Intent first = app.getPackageManager().getLaunchIntentForPackage(app.getPackageName());
            send(PendingIntent.getActivity(app, 0, first, PendingIntent.FLAG_IMMUTABLE), null); // allowed from the background
            return;
        }
        for (StatusBarNotification each : active()) {
            if (!each.getKey().equals(words[1])) continue;
            Kept it = new Kept(each, null);
            if (it.leaves(what)) Hidden.app().getSystemService(NotificationManager.class).cancel(each.getTag(), each.getId());
            it.act(words);
            return;
        }
        List<Kept> all;
        synchronized (kept) {
            all = new ArrayList<>(kept);
        }
        for (Kept each : all) {
            if (!each.shown.getString("key").equals(words[1])) continue;
            if (each.leaves(what)) keep(it -> it != each);
            each.act(words);
            return;
        }
    }

    private static void send(PendingIntent intent, Intent more) throws PendingIntent.CanceledException {
        ActivityOptions options = ActivityOptions.makeBasic();
        options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
        intent.send(Hidden.app(), 0, more, null, null, null, options.toBundle());
    }

    // Notifications of earlier processes of this app

    private static final List<Kept> kept = new ArrayList<>();

    private static void keep(Predicate<Kept> which) {
        synchronized (kept) {
            kept.removeIf(which.negate());
        }
    }

    /** What is needed to act on a notification. */
    private static final class Kept {
        final JSONObject shown;
        final String tag;
        final int id, flags;
        final PendingIntent content, delete;
        final List<PendingIntent> actions = new ArrayList<>();
        final List<RemoteInput[]> inputs = new ArrayList<>();

        Kept(StatusBarNotification it, JSONObject shown) {
            this.shown = shown;
            tag = it.getTag();
            id = it.getId();
            Notification n = it.getNotification();
            flags = n.flags;
            content = n.contentIntent;
            delete = n.deleteIntent;
            for (int i = 0; n.actions != null && i < n.actions.length; i++) {
                actions.add(n.actions[i].actionIntent);
                inputs.add(n.actions[i].getRemoteInputs());
            }
        }

        Kept(Parcel from) throws Exception {
            shown = new JSONObject(from.readString());
            tag = from.readString();
            id = from.readInt();
            flags = from.readInt();
            content = Later.read(from);
            delete = Later.read(from);
            for (int n = from.readInt(); n > 0; n--) {
                actions.add(Later.read(from));
                inputs.add(from.createTypedArray(RemoteInput.CREATOR));
            }
        }

        void write(Parcel to) {
            to.writeString(shown.toString());
            to.writeString(tag);
            to.writeInt(id);
            to.writeInt(flags);
            Later.write(to, content);
            Later.write(to, delete);
            to.writeInt(actions.size());
            for (int i = 0; i < actions.size(); i++) {
                Later.write(to, actions.get(i));
                to.writeTypedArray(inputs.get(i), 0);
            }
        }

        boolean is(String tag, int id) { return this.id == id && Objects.equals(this.tag, tag); }

        /** Whether it goes away with what was chosen. */
        boolean leaves(String what) {
            return what.equals("open") ? (flags & Notification.FLAG_AUTO_CANCEL) != 0
                    : what.equals("dismiss") && (flags & (Notification.FLAG_ONGOING_EVENT | Notification.FLAG_NO_CLEAR)) == 0;
        }

        void act(String[] words) throws Exception {
            Intent more = null;
            PendingIntent intent = words[0].equals("open") ? content : delete;
            if (words[0].equals("action")) {
                int which = Integer.parseInt(words[2]);
                intent = actions.get(which);
                RemoteInput input = input(inputs.get(which));
                if (input != null) {
                    Bundle reply = new Bundle();
                    reply.putCharSequence(input.getResultKey(), words[3]);
                    RemoteInput.addResultsToIntent(inputs.get(which), more = new Intent(), reply);
                }
            }
            if (intent != null) send(intent, more);
        }
    }

    private static byte[] save(List<Kept> all) {
        Parcel parcel = Parcel.obtain();
        try {
            for (Kept each : all) {
                if ((each.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0) continue; // goes with its service
                int start = parcel.dataPosition();
                parcel.writeInt(1);
                each.write(parcel);
                if (!Hidden.hasBinders(parcel, start, parcel.dataPosition() - start)) continue;
                parcel.setDataSize(start);
                parcel.setDataPosition(start);
            }
            parcel.writeInt(0);
            return parcel.marshall();
        } finally {
            parcel.recycle();
        }
    }

    private static void restore() throws Exception {
        File file = new File(folder, name + ".kept"), gone = new File(folder, name + ".gone");
        if (!file.exists()) return;
        List<String> dismissed = gone.exists() ? Files.readAllLines(gone.toPath()) : new ArrayList<>();
        byte[] bytes = Files.readAllBytes(file.toPath());
        Parcel parcel = Parcel.obtain();
        try {
            parcel.unmarshall(bytes, 0, bytes.length);
            parcel.setDataPosition(0);
            while (parcel.readInt() == 1) {
                Kept each = new Kept(parcel);
                if (!dismissed.contains(each.shown.getString("key"))) kept.add(each);
                else if (each.delete != null) late.add(each);
            }
        } finally {
            parcel.recycle();
        }
        gone.delete();
    }

    private static final List<Kept> late = new ArrayList<>(); // dismissed while the app was closed, which it wants to know

    private static void tellLate() throws Exception {
        for (Kept each : late) each.act(new String[] {"dismiss"});
        late.clear();
    }
}
