package guest;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.util.Log;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Does what the test asks, and says how it went. */
public class Main extends Activity {
    static void say(String what) { Log.i("GUESTTEST", what); }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        say("main created");
        work(getIntent());
    }
    @Override protected void onNewIntent(Intent intent) { work(intent); }
    @Override protected void onResume() { super.onResume(); say("resumed main"); }

    ShortcutInfo.Builder one(String id, int rank) {
        PersistableBundle more = new PersistableBundle();
        more.putString("more", "é");
        return new ShortcutInfo.Builder(this, id).setShortLabel("Short " + id).setLongLabel("Chat with " + id).setRank(rank).setExtras(more)
                .setIntents(new Intent[] {new Intent("under", null, this, Under.class), new Intent("chat", null, this, Page.class).putExtra("to", id).putExtra("n", 7L)});
    }

    static Icon picture(int colour, boolean adaptive) {
        Bitmap b = Bitmap.createBitmap(500, 500, Bitmap.Config.ARGB_8888);
        b.eraseColor(colour);
        return adaptive ? Icon.createWithAdaptiveBitmap(b) : Icon.createWithBitmap(b);
    }

    private void work(Intent intent) {
        String what = intent.getStringExtra("do");
        if (what == null) return;
        ShortcutManager all = getSystemService(ShortcutManager.class);
        try {
            switch (what) {
                case "set": say("set " + all.setDynamicShortcuts(Arrays.asList(one("ann", 1).setIcon(picture(0xff188038, true)).build(), one("bob", 0).setIcon(picture(0xfff9ab00, false)).setLongLived(true).build()))); break;
                case "add": say("add " + all.addDynamicShortcuts(Arrays.asList(one("cat", 1).build()))); break;
                case "push": all.pushDynamicShortcut(one("dan", 0).build()); break;
                case "full":
                    for (int i = 0; i < 20; i++) all.pushDynamicShortcut(one("p" + i, 0).build());
                    try { List<ShortcutInfo> many = new ArrayList<>(); for (int i = 0; i < 15; i++) many.add(one("m" + i, i).build()); all.setDynamicShortcuts(many); say("too many accepted"); }
                    catch (IllegalArgumentException e) { say("too many " + e.getMessage()); }
                    all.removeAllDynamicShortcuts();
                    break;
                case "update": say("update " + all.updateShortcuts(Arrays.asList(new ShortcutInfo.Builder(this, "ann").setShortLabel("Anna").setLongLabel("Chat with Anna").build(), one("nobody", 0).build()))); break;
                case "remove": all.removeDynamicShortcuts(Arrays.asList("bob", "cat")); break;
                case "disable": all.disableShortcuts(Arrays.asList("ann"), "Anna has left"); break;
                case "off": all.disableShortcuts(Arrays.asList("eve"), "Eve has left"); break;
                case "enable": all.enableShortcuts(Arrays.asList("ann")); break;
                case "clear": all.removeAllDynamicShortcuts(); break;
                case "bad":
                    try { all.updateShortcuts(Arrays.asList(one("compose", 0).build())); say("manifest changed"); } catch (IllegalArgumentException e) { say("bad " + e.getMessage()); }
                    try { all.setDynamicShortcuts(Arrays.asList(new ShortcutInfo.Builder(this, "x").setShortLabel("x").build())); say("accepted"); } catch (RuntimeException e) { say("bad " + e.getMessage()); }
                    break;
                case "list": break;
                case "home": startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); break;
                default: More.work(this, what, intent);
            }
        } catch (RuntimeException e) {
            say("threw " + e);
            Log.w("GUESTTEST", e);
        }
        list("dynamic", all.getDynamicShortcuts());
        list("manifest", all.getManifestShortcuts());
        list("pinned", all.getPinnedShortcuts());
        say("did " + what);
    }

    private static void list(String kind, List<ShortcutInfo> all) {
        StringBuilder text = new StringBuilder(kind);
        all.stream().sorted((a, b) -> a.getRank() != b.getRank() ? a.getRank() - b.getRank() : a.getId().compareTo(b.getId())).forEach(it -> text.append(" [").append(it.getId()).append(' ').append(it.getRank()).append(' ').append(it.getShortLabel())
                .append(it.isEnabled() ? "" : " off: " + it.getDisabledMessage()).append(it.getExtras() == null ? "" : " " + it.getExtras().getString("more")).append(']'));
        say(text.toString());
    }
}
