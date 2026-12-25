package dev.apkbox.bridge;

import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PathPermission;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.os.Parcel;
import android.os.PatternMatcher;
import android.os.Process;
import android.os.RemoteException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Who may open which content:// address of this app's providers: an app passes an address to another one in an intent
 * with FLAG_GRANT_READ_URI_PERMISSION. The app whose provider it is keeps the list, and Android's ContentProvider asks
 * it on every use. The list is also in UID.grants in the bus folder, so that it outlives the process.
 */
final class Grants {
    static final int READ = Intent.FLAG_GRANT_READ_URI_PERMISSION, WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            KEEP = Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION, PREFIX = Intent.FLAG_GRANT_PREFIX_URI_PERMISSION;

    static final class Grant {
        final String to;
        final Uri uri;
        final int flags;
        Grant(String to, Uri uri, int flags) { this.to = to; this.uri = uri; this.flags = flags; }

        boolean covers(Uri wanted) {
            return (flags & PREFIX) == 0 ? wanted.equals(uri) : under(wanted, uri);
        }
    }

    static boolean under(Uri uri, Uri prefix) { return (Boolean) Hidden.run(uri, "isPathPrefixMatch", prefix); }

    private static final List<Grant> all = new CopyOnWriteArrayList<>();

    static void load() {
        String text = Bus.read(Bridge.bus.file(Bridge.bus.uid() + ".grants"));
        try {
            JSONArray list = new JSONArray(text.isEmpty() ? "[]" : text);
            for (int i = 0; i < list.length(); i++) {
                JSONObject each = list.getJSONObject(i);
                all.add(new Grant(each.getString("to"), Uri.parse(each.getString("uri")), each.getInt("flags")));
            }
        } catch (JSONException e) {
            Bridge.log("the list of grants is damaged", e);
        }
    }

    private static synchronized void save() {
        JSONArray list = new JSONArray();
        try {
            for (Grant each : all) list.put(new JSONObject().put("to", each.to).put("uri", each.uri.toString()).put("flags", each.flags));
            Files.write(Bridge.bus.file(Bridge.bus.uid() + ".grants").toPath(), list.toString().getBytes(StandardCharsets.UTF_8));
        } catch (JSONException | IOException e) {
            Bridge.log("cannot keep the list of grants", e);
        }
    }

    // Giving

    /** Gives what an intent grants. The grants of this app's own addresses are returned, to end() with the activity. */
    static List<Grant> give(Intent intent, String to) {
        List<Grant> given = new ArrayList<>();
        int flags = intent.getFlags() & (READ | WRITE | KEEP | PREFIX);
        if ((flags & (READ | WRITE)) == 0 || to.equals(Hidden.self())) return given;
        for (Uri uri : addresses(intent)) {
            Grant grant = give(uri, to, flags);
            if (grant != null) given.add(grant);
        }
        return given;
    }

    private static List<Uri> addresses(Intent intent) {
        List<Uri> all = new ArrayList<>();
        all.add(intent.getData());
        ClipData clip = intent.getClipData();
        for (int i = 0; clip != null && i < clip.getItemCount(); i++) all.add(clip.getItemAt(i).getUri());
        all.removeIf(uri -> uri == null || !"content".equals(uri.getScheme()));
        all.replaceAll(Grants::plain);
        return all;
    }

    /** This app got an intent with addresses, so it may see the apps whose they are. */
    static void taken(Intent intent) {
        if (intent == null) return;
        for (Uri uri : addresses(intent)) {
            ProviderInfo info = provider(uri);
            if (info != null) Apps.met(info.packageName);
        }
    }

    /** The address without the user's number that Android may put in front of the authority. */
    private static Uri plain(Uri uri) { return (Uri) Hidden.run(android.content.ContentProvider.class, "getUriWithoutUserId", uri); }

    static ProviderInfo provider(Uri uri) { return (ProviderInfo) Hidden.run(Apps.view(true), "providerForAuthority", uri.getAuthority(), Apps.MATCH); }

    /** Lets an app open an address. For one of another app's provider, that app decides. */
    static Grant give(Uri uri, String to, int flags) {
        if (Photos.AUTHORITY.equals(uri.getAuthority())) {
            Photos.grant(uri, to, flags);
            return null;
        }
        if (Documents.AUTHORITY.equals(uri.getAuthority())) {
            Documents.grant(uri, to, flags);
            return null;
        }
        ProviderInfo info = provider(uri);
        if (info == null || info.packageName.equals(to)) return null;
        if (!info.packageName.equals(Hidden.self())) {
            passOn(info, uri, to, flags, true);
            return null;
        }
        return give(Hidden.self(), info, uri, to, flags);
    }

    private static Grant give(String from, ProviderInfo info, Uri uri, String to, int flags) {
        if (open(info, uri, to, flags)) return null;
        if (!grantable(info, uri)) throw new SecurityException("Provider " + info.packageName + "/" + info.name + " does not allow granting of Uri permissions (uri " + uri + ")");
        if (!from.equals(Hidden.self()) && !may(from, uri, flags)) throw new SecurityException(from + " does not have permission to " + uri);
        Grant grant = new Grant(to, uri, flags);
        all.add(grant);
        if ((flags & KEEP) != 0) Access.give(to, uri, flags);
        save();
        return grant;
    }

    private static boolean grantable(ProviderInfo info, Uri uri) {
        if (!info.grantUriPermissions) return false;
        if (info.uriPermissionPatterns == null) return true;
        for (PatternMatcher each : info.uriPermissionPatterns) if (each != null && each.match(uri.getPath())) return true;
        return false;
    }

    static void end(List<Grant> grants) {
        if (grants != null && all.removeIf(each -> grants.contains(each) && (each.flags & KEEP) == 0)) save();
    }

    /** Takes back every grant of an address, or those of one app. */
    static void revoke(Uri wanted, String from, int flags) {
        Uri uri = plain(wanted);
        if (Photos.AUTHORITY.equals(uri.getAuthority())) Photos.revoke(uri, from);
        Access.revoke(uri, from, flags);
        ProviderInfo info = provider(uri);
        if (info == null) return;
        if (!info.packageName.equals(Hidden.self())) passOn(info, uri, from, flags, false);
        else if (all.removeIf(each -> (from == null || from.equals(each.to)) && under(each.uri, uri) && (each.flags & flags) != 0)) save();
    }

    private static void passOn(ProviderInfo info, Uri uri, String app, int flags, boolean give) {
        Link link = Phone.reach(Apps.get(info.packageName));
        if (link == null) return;
        try {
            Hooks.ask(link, Desk.GRANT, data -> {
                uri.writeToParcel(data, 0);
                data.writeString(app);
                data.writeInt(flags);
                data.writeInt(give ? 1 : 0);
            }, reply -> null);
        } catch (RemoteException e) {
            Bridge.log("could not change who may open " + uri, e);
        }
    }

    /** Another app passes on an address of this one, or takes back what it passed on: only its own access. */
    static void change(Link caller, Parcel data) {
        Uri uri = Uri.CREATOR.createFromParcel(data);
        String app = data.readString();
        int flags = data.readInt();
        ProviderInfo info = provider(uri);
        if (info == null || !info.packageName.equals(Hidden.self())) return;
        if (data.readInt() == 1) give(caller.peer, info, uri, app, flags);
        else if (all.removeIf(each -> caller.peer.equals(each.to) && caller.peer.equals(app) && each.uri.equals(uri))) save();
    }

    // Asking

    /** Whether the manifest lets an app use this address. */
    private static boolean open(ProviderInfo info, Uri uri, String app, int flags) {
        if (!info.exported) return false;
        return ((flags & READ) == 0 || holds(app, info, uri, true)) && ((flags & WRITE) == 0 || holds(app, info, uri, false));
    }

    private static boolean holds(String app, ProviderInfo info, Uri uri, boolean read) {
        String all = read ? info.readPermission : info.writePermission;
        if (all != null && Apps.holds(app, all)) return true;
        boolean free = all == null;
        for (PathPermission each : info.pathPermissions == null ? new PathPermission[0] : info.pathPermissions) {
            String one = read ? each.getReadPermission() : each.getWritePermission();
            if (one == null || uri != null && !each.match(uri.getPath())) continue;
            if (Apps.holds(app, one)) return true;
            if (uri != null) free = false;
        }
        return free;
    }

    /** Whether an app may open an address of this app's providers. */
    static boolean may(String app, Uri uri, int flags) {
        ProviderInfo info = provider(uri);
        if (info == null) return false;
        if (app.equals(info.packageName) || open(info, uri, app, flags)) return true;
        int left = flags & (READ | WRITE | KEEP);
        for (Grant each : all) if (each.to.equals(app) && each.covers(uri)) left &= ~each.flags;
        return left == 0 || Access.may(app, uri, left);
    }

    /** Whether an app may get hold of a provider at all; ContentProvider then checks every address. */
    static boolean reaches(String app, ProviderInfo info) {
        if (info.exported && (holds(app, info, null, true) || holds(app, info, null, false))) return true;
        for (Grant each : all) if (each.to.equals(app) && info.authority.contains(each.uri.getAuthority())) return true;
        return Access.reaches(app, info.authority);
    }

    /** As ActivityManager.checkUriPermission; null for what is not an app's address, which apksim knows about. */
    static Integer check(Uri wanted, int uid, int flags) throws RemoteException {
        Uri uri = plain(wanted);
        if (Documents.on() && Documents.AUTHORITY.equals(uri.getAuthority())) return Access.may(uid == Process.myUid() ? Hidden.self() : Bridge.bus.appOf(uid), uri, flags) ? 0 : -1;
        ProviderInfo info = provider(uri);
        if (info == null) return null;
        String app = uid == Process.myUid() ? Hidden.self() : Bridge.bus.appOf(uid);
        boolean may;
        if (info.packageName.equals(Hidden.self())) {
            may = may(app, uri, flags);
        } else {
            Link link = Phone.reach(Apps.get(info.packageName));
            may = link != null && Hooks.ask(link, Desk.MAY_OPEN, data -> {
                uri.writeToParcel(data, 0);
                data.writeString(app);
                data.writeInt(flags);
            }, Parcel::readInt) == 1;
        }
        return may ? 0 : -1;
    }
}
