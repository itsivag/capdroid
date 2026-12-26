package dev.apkbox.bridge;

import android.content.Intent;
import android.net.Uri;
import android.os.DeadObjectException;
import android.os.RemoteException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The way to capdroid, which starts apps and shows one of them: see switchboard.py for what can be asked. Requests go to
 * apkbox.sock in the bus folder, one line of JSON each. capdroid asks this app at INSTANCE.phone in the same way.
 */
final class Phone {
    /** What the phone answers, or null if there is no phone or it refuses. */
    static JSONObject ask(String what, Object value) { return ask(what, value, Bridge.instance); }

    /** An app has finished what another one asked it, which is shown again. */
    static void back(String instance, String from) { ask("back", instance, from); }

    private static JSONObject ask(String what, Object value, String from) {
        try {
            return ask(new JSONObject().put(what, value).put("for", from));
        } catch (JSONException e) {
            throw new AssertionError(e);
        }
    }

    static void tapped(String app) { ask("tapped", app, Bridge.instance); }

    static JSONObject ask(JSONObject wish) {
        int fd = Sockets.connect(Bridge.bus.file("apkbox.sock").getPath());
        if (fd < 0) return null;
        try {
            if (!wish.has("for")) wish.put("for", Bridge.instance);
            write(fd, wish);
            String line = line(fd);
            JSONObject answer = line == null ? null : new JSONObject(line);
            if (answer != null && !answer.has("error")) return answer;
            Bridge.log("the phone did not do " + wish + ": " + (answer == null ? "no answer" : answer.getString("error")), null);
        } catch (JSONException e) {
            Bridge.log("the phone's answer is not understood", e);
        } finally {
            Sockets.close(fd);
        }
        return null;
    }

    private static void write(int fd, JSONObject it) {
        byte[] bytes = (it + "\n").getBytes(StandardCharsets.UTF_8);
        Sockets.write(fd, bytes, bytes.length);
    }

    private static String line(int fd) {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        for (byte[] one = new byte[1]; Sockets.read(fd, one, 1); line.write(one[0])) {
            if (one[0] == '\n') return new String(line.toByteArray(), StandardCharsets.UTF_8);
            if (line.size() > 1 << 16) break;
        }
        return null;
    }

    /** A link to an app, which the phone starts first if it is not running; null if that fails. */
    static Link reach(Apps.App app) {
        Link link = Bridge.bus.to(app.name);
        if (link != null || ask("open", app.id) == null) return link;
        return Bridge.bus.to(app.name);
    }

    /** Asks an app something, which starts it if necessary. An app may be about to end just now; then it starts again. */
    static <T> T ask(Apps.App app, int what, Hooks.Fill fill, Hooks.Read<T> read) throws RemoteException {
        for (int tries = 2; ; tries--) {
            Link link = reach(app);
            if (link == null) throw new RemoteException(app.name + " does not start");
            try {
                return Hooks.ask(link, what, fill, read);
            } catch (DeadObjectException e) {
                if (tries == 0) throw e;
            }
        }
    }

    static void listen() throws IOException {
        int door = Sockets.listen(Bridge.bus.file(Bridge.instance + ".phone").getPath());
        if (door < 0) throw new IOException("cannot listen to the phone: error " + -door);
        Thread thread = new Thread(() -> {
            for (int fd; (fd = Sockets.accept(door)) >= 0; ) {
                if (fd == 0) continue;
                String line = line(fd);
                if (line != null) write(fd, answer(line));
                Sockets.close(fd);
            }
        }, "apkbox-phone");
        thread.setDaemon(true);
        thread.start();
    }

    private static JSONObject answer(String line) {
        JSONObject answer = new JSONObject();
        try {
            JSONObject wish = new JSONObject(line);
            if (wish.has("view")) { // a link from outside, as `am start -a VIEW -d` opens it
                Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(wish.getString("view"))).addCategory(Intent.CATEGORY_BROWSABLE)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (wish.has("package")) view.setPackage(wish.getString("package"));
                int how = Activities.start(Activities.SHELL, view, null, null, null, -1, null);
                if (how < 0) return answer.put("error", "no app opens " + view.getDataString());
            } else if (wish.has("am")) {
                Am.run(wish, answer);
                if (answer.has("error")) return answer;
            } else if (wish.has("news")) {
                Installer.news(wish.getString("news"), wish.getString("package"));
            } else if (wish.has("receives")) {
                answer.put("receives", Installer.receives(wish.getString("receives"), wish.getString("package")));
            } else if (wish.has("system")) {
                Events.hear(wish.getJSONArray("system"), wish.optLong("step"));
            } else if (wish.has("takers")) {
                answer.put("takers", Events.takers(wish.getJSONArray("takers")));
            } else if (wish.has("permissions")) {
                Permits.reload();
            } else if (wish.has("shortcut")) {
                Shortcuts.open(wish.getString("shortcut"));
            } else if (wish.has("nodes")) {
                answer.put("nodes", Nodes.read());
            } else if (wish.has("secure")) {
                answer.put("secure", Nodes.secure());
            } else if (wish.has("main")) {
                Activities.main();
            } else if (wish.has("inspect")) {
                Inspect.answer(answer);
                if (answer.has("error")) return answer;
            } else {
                return answer.put("error", "unknown request");
            }
            return answer.put("ok", true);
        } catch (Exception e) {
            Bridge.log("cannot do what the phone asks: " + line, e);
            try {
                return answer.put("error", "" + e.getMessage());
            } catch (JSONException impossible) {
                throw new AssertionError(impossible);
            }
        }
    }
}
