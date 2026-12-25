package dev.apkbox.bridge;

import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** adb's `am start` and `am broadcast`, whose words arrive as {"am": "start", "words": [...]}: see Phone. */
final class Am {
    private static final int FROM_SHELL = 0x00400000;   // Intent.FLAG_RECEIVER_FROM_SHELL

    static void run(JSONObject wish, JSONObject answer) throws JSONException {
        List<String> words = new ArrayList<>();
        JSONArray given = wish.getJSONArray("words");
        for (int i = 0; i < given.length(); i++) words.add(given.getString(i));
        String[] permission = {null};
        Intent intent = parse(words.iterator(), permission);
        answer.put("intent", intent.toString());
        if (wish.getString("am").equals("broadcast")) {
            intent.addFlags(FROM_SHELL);
            Broadcasts.Result result = Broadcasts.fromShell(intent, permission[0] == null ? null : permission);
            answer.put("result", result.code);
            if (result.data != null) answer.put("data", result.data);
            if (result.extras != null) {
                result.extras.size(); // reads it, so that it can be printed
                answer.put("extras", result.extras.toString());
            }
            return;
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int how = Activities.start(Activities.SHELL, intent, null, null, null, -1, null);
        if (how < 0) {
            answer.put("error", intent.getComponent() == null ? "Activity not started, unable to resolve " + intent
                    : "Activity class {" + intent.getComponent().flattenToShortString() + "} does not exist.");
        }
    }

    /** As Android's Intent.parseCommandArgs. */
    private static Intent parse(Iterator<String> words, String[] permission) {
        Intent intent = new Intent();
        Uri data = null;
        String type = null;
        while (words.hasNext()) {
            String word = words.next();
            switch (word) {
                case "-a": intent.setAction(next(words, word)); break;
                case "-d": data = Uri.parse(next(words, word)); break;
                case "-t": type = next(words, word); break;
                case "-i": intent.setIdentifier(next(words, word)); break;
                case "-c": intent.addCategory(next(words, word)); break;
                case "-n": intent.setComponent(component(next(words, word))); break;
                case "-p": intent.setPackage(next(words, word)); break;
                case "-f": intent.setFlags(Integer.decode(next(words, word))); break;
                case "-e": case "--es": intent.putExtra(next(words, word), next(words, word)); break;
                case "--esn": intent.putExtra(next(words, word), (String) null); break;
                case "--ei": intent.putExtra(next(words, word), (int) Integer.decode(next(words, word))); break;
                case "--el": intent.putExtra(next(words, word), (long) Long.decode(next(words, word))); break;
                case "--ef": intent.putExtra(next(words, word), Float.parseFloat(next(words, word))); break;
                case "--ed": intent.putExtra(next(words, word), Double.parseDouble(next(words, word))); break;
                case "--ez": intent.putExtra(next(words, word), truth(next(words, word))); break;
                case "--eu": intent.putExtra(next(words, word), Uri.parse(next(words, word))); break;
                case "--ecn": intent.putExtra(next(words, word), component(next(words, word))); break;
                case "--esa": intent.putExtra(next(words, word), list(next(words, word))); break;
                case "--esal": intent.putExtra(next(words, word), new ArrayList<>(List.of(list(next(words, word))))); break;
                case "--eia": {
                    String key = next(words, word);
                    String[] each = next(words, word).split(",");
                    int[] all = new int[each.length];
                    for (int i = 0; i < all.length; i++) all[i] = Integer.decode(each[i].trim());
                    intent.putExtra(key, all);
                    break;
                }
                case "--grant-read-uri-permission": intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION); break;
                case "--grant-write-uri-permission": intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION); break;
                case "--include-stopped-packages": intent.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES); break;
                case "--exclude-stopped-packages": intent.addFlags(Intent.FLAG_EXCLUDE_STOPPED_PACKAGES); break;
                case "--activity-clear-top": intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP); break;
                case "--activity-single-top": intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP); break;
                case "--activity-clear-task": intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK); break;
                case "--activity-no-animation": intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION); break;
                case "--activity-no-history": intent.addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY); break;
                case "--activity-reorder-to-front": intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT); break;
                case "--receiver-foreground": intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND); break;
                case "--receiver-registered-only": intent.addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY); break;
                case "--receiver-no-abort": intent.addFlags(Intent.FLAG_RECEIVER_NO_ABORT); break;
                case "--receiver-permission": permission[0] = next(words, word); break;
                case "--user": case "--display": next(words, word); break;
                case "-W": case "--async": case "--splashscreen-show-icon": break;
                default:
                    if (word.startsWith("-")) throw new IllegalArgumentException("Unknown option: " + word);
                    // the last word alone: a link, a component or a package
                    if (word.indexOf(':') >= 0) data = Uri.parse(word);
                    else if (word.indexOf('/') >= 0) intent.setComponent(component(word));
                    else intent.setPackage(word);
                    if (intent.getAction() == null && data != null) intent.setAction(Intent.ACTION_VIEW);
            }
        }
        intent.setDataAndType(data, type);
        return intent;
    }

    private static String next(Iterator<String> words, String option) {
        if (!words.hasNext()) throw new IllegalArgumentException("Argument expected after \"" + option + "\"");
        return words.next();
    }

    private static ComponentName component(String text) {
        ComponentName it = ComponentName.unflattenFromString(text);
        if (it == null) throw new IllegalArgumentException("Bad component name: " + text);
        return it;
    }

    private static boolean truth(String text) {
        if (text.equals("true") || text.equals("t") || text.equals("1")) return true;
        if (text.equals("false") || text.equals("f") || text.equals("0")) return false;
        throw new IllegalArgumentException("Invalid boolean value: " + text);
    }

    /** Values between commas; a comma in a value has a backslash before it. */
    private static String[] list(String text) {
        String[] all = text.split("(?<!\\\\),");
        for (int i = 0; i < all.length; i++) all[i] = all[i].replace("\\,", ",");
        return all;
    }
}
