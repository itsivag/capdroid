package dev.apkbox.home;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The way to capdroid: bridge/settings.py says what can be asked. The user's choices for each app are files, see permissions.py. */
final class Board {
  static final String SELF = "dev.apkbox.settings", BATTERY = "battery";
  private static final ExecutorService work = Executors.newSingleThreadExecutor();
  private static final Handler main = new Handler(Looper.getMainLooper());
  private static final String bus = System.getenv("APKBOX_BUS"), permissions = System.getenv("APKBOX_PERMISSIONS");

  /** Asks, and gives the answer to the main thread; null if there is none. */
  static void ask(JSONObject wish, Consumer<JSONObject> then) {
    work.execute(() -> {
      JSONObject answer = ask(wish);
      main.post(() -> then.accept(answer));
    });
  }

  static JSONObject wish(Object... pairs) {
    JSONObject it = new JSONObject();
    try {
      for (int i = 0; i < pairs.length; i += 2) it.put((String) pairs[i], pairs[i + 1]);
      return it;
    } catch (JSONException e) {
      throw new IllegalArgumentException(e);
    }
  }

  private static JSONObject ask(JSONObject wish) {
    try (LocalSocket door = new LocalSocket(LocalSocket.SOCKET_STREAM)) {
      door.connect(new LocalSocketAddress(bus + "/apkbox.sock", LocalSocketAddress.Namespace.FILESYSTEM));
      door.getOutputStream().write((wish.put("for", SELF) + "\n").getBytes(StandardCharsets.UTF_8));
      String line = new BufferedReader(new InputStreamReader(door.getInputStream(), StandardCharsets.UTF_8)).readLine();
      JSONObject answer = line == null ? null : new JSONObject(line);
      if (answer != null && !answer.has("error")) return answer;
      Log.w("ApkboxSettings", "apkbox did not do " + wish + ": " + answer);
    } catch (IOException | JSONException e) {
      Log.w("ApkboxSettings", "apkbox did not answer to " + wish, e);
    }
    return null;
  }

  /** The apps on the phone: package -> id. Of one that is installed several times, the one that its package name leads to. */
  static Map<String, String> apps() {
    Map<String, String> all = new HashMap<>();
    try {
      JSONArray list = new JSONArray(read(new File(bus, "apps.json")));
      for (int i = 0; i < list.length(); i++) {
        JSONObject each = list.getJSONObject(i);
        String name = each.getString("package"), in = each.getString("instance");
        if (!name.equals(SELF) && (!all.containsKey(name) || in.equals(name))) all.put(name, each.getString("id"));
      }
    } catch (IOException | JSONException e) {
      Log.w("ApkboxSettings", "cannot read the list of apps", e);
    }
    return all;
  }

  /** What the user chose for an app. */
  static Map<String, String> choices(String id) {
    Map<String, String> all = new HashMap<>();
    try {
      JSONObject state = new JSONObject(read(new File(permissions, id.replace('/', '_') + ".json"))).getJSONObject("state");
      for (Iterator<String> each = state.keys(); each.hasNext(); ) {
        String name = each.next();
        all.put(name, state.getString(name));
      }
    } catch (IOException | JSONException e) {
      // nothing yet
    }
    return all;
  }

  private static String read(File file) throws IOException { return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8); }

  static List<String> strings(JSONArray from) {
    List<String> all = new ArrayList<>();
    for (int i = 0; from != null && i < from.length(); i++) all.add(from.optString(i));
    return all;
  }
}
