package dev.apkbox.bridge;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What Android's package installer does for apps, which apksim does not have: PackageInstaller with its sessions, and the
 * intents that open an APK or ask to remove an app. The files of a session are in the sessions folder next to the bus.
 * capdroid asks the user, on a sheet that no app draws, and does the work: see installer.py.
 */
final class Installer {
    static final String APK = "application/vnd.android.package-archive", CONFIRM = "android.content.pm.action.CONFIRM_INSTALL";
    private static final String REMOVAL = "apkbox.removal", META = "session.json";
    private static final ComponentName name = new ComponentName("com.android.packageinstaller", "com.android.packageinstaller.InstallStart");
    private static final ExecutorService asking = Executors.newCachedThreadPool(work -> {
        Thread thread = new Thread(work, "apkbox-install");
        thread.setDaemon(true);
        return thread;
    });

    private static boolean declares(String permission) {
        try {
            String[] all = Hidden.app().getPackageManager().getPackageInfo(Hidden.self(), PackageManager.GET_PERMISSIONS).requestedPermissions;
            for (String each : all == null ? new String[0] : all) if (each.equals(permission)) return true;
        } catch (PackageManager.NameNotFoundException e) {
            // cannot be: this is the app itself
        }
        return false;
    }

    /** As PackageManager.canRequestPackageInstalls. There is no switch for every app: the phone asks each time. */
    static boolean mayInstall() { return !Permits.refused(android.Manifest.permission.REQUEST_INSTALL_PACKAGES) && (declares(android.Manifest.permission.REQUEST_INSTALL_PACKAGES) || Hidden.info().targetSdkVersion < 26); }

    static boolean mayRemove() {
        return Hidden.info().targetSdkVersion < 28 || declares(android.Manifest.permission.REQUEST_DELETE_PACKAGES) || declares("android.permission.DELETE_PACKAGES");
    }

    // Intents

    /** Whether an intent is for the package installer. */
    static boolean takes(Intent intent, String type) {
        if (intent.getAction() == null || intent.getComponent() != null && !intent.getComponent().equals(name)) return false;
        String wanted = intent.getPackage(), scheme = intent.getScheme();
        if (wanted != null && !wanted.equals(name.getPackageName()) && !wanted.equals("com.google.android.packageinstaller")) return false;
        boolean file = "content".equals(scheme) || "file".equals(scheme);
        switch (intent.getAction()) {
            case Intent.ACTION_VIEW: return file && APK.equals(type);
            case Intent.ACTION_INSTALL_PACKAGE: return file && (type == null || APK.equals(type));
            case Intent.ACTION_DELETE:
            case Intent.ACTION_UNINSTALL_PACKAGE: return "package".equals(scheme);
            case Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES: return "package".equals(scheme) && Apps.get(Permits.SETTINGS) == null; // which has a page for it
            case CONFIRM: return true;
            default: return false;
        }
    }

    /** For apps that look for it before they open an APK. */
    static ResolveInfo info() {
        ResolveInfo it = new ResolveInfo();
        it.activityInfo = new ActivityInfo();
        it.activityInfo.packageName = name.getPackageName();
        it.activityInfo.name = name.getClassName();
        it.activityInfo.exported = it.activityInfo.enabled = true;
        it.activityInfo.nonLocalizedLabel = "Package installer";
        ApplicationInfo app = it.activityInfo.applicationInfo = new ApplicationInfo();
        app.packageName = name.getPackageName();
        app.nonLocalizedLabel = "Package installer";
        app.flags = ApplicationInfo.FLAG_SYSTEM;
        app.enabled = true;
        it.isDefault = true;
        return it;
    }

    /** An app starts one of those intents. */
    static void start(Intent intent, IBinder source, String who, int code) {
        Activities.Request request = Activities.waiting(intent, source, who, code);
        boolean says = intent.getBooleanExtra(Intent.EXTRA_RETURN_RESULT, false);
        asking.execute(() -> {
            JSONObject answer = null;
            try {
                switch (intent.getAction()) {
                    case Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES:    // nothing to choose there
                        request.answer(mayInstall() ? Activity.RESULT_OK : Activity.RESULT_CANCELED, null);
                        return;
                    case CONFIRM:
                        answer = confirm(intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, 0));
                        break;
                    case Intent.ACTION_DELETE:
                    case Intent.ACTION_UNINSTALL_PACKAGE:
                        answer = remove(intent.getData().getSchemeSpecificPart(), intent.getIntExtra(REMOVAL, 0));
                        break;
                    default:
                        answer = open(intent.getData());
                }
            } catch (IOException | RuntimeException e) {
                Bridge.log("could not do " + intent, e);
            }
            int status = answer == null ? PackageInstaller.STATUS_FAILURE_ABORTED : answer.optInt("status");
            if (!says || status == PackageInstaller.STATUS_FAILURE_ABORTED) request.answer(Activity.RESULT_CANCELED, null);
            else request.answer(status == 0 ? Activity.RESULT_OK : Activity.RESULT_FIRST_USER, new Intent().putExtra("android.intent.extra.INSTALL_RESULT", answer.optInt("code")));
            Activities.again();
        });
    }

    private static JSONObject ask(String what, Object value, boolean closed) {
        try {
            JSONObject wish = new JSONObject().put(what, value);
            return Phone.ask(closed ? wish.put("closed", true) : wish);   // answers when the user has closed the sheet, or when it is done
        } catch (JSONException e) {
            throw new AssertionError(e);
        }
    }

    /** An APK at an address that this app may open. It is copied here: the phone cannot ask the app that has it. */
    private static JSONObject open(Uri uri) throws IOException {
        if (!mayInstall()) {
            Bridge.log(Hidden.self() + " needs android.permission.REQUEST_INSTALL_PACKAGES to install apps", null);
            return null;
        }
        File folder = new File(folder(), "open-" + new SecureRandom().nextInt(Integer.MAX_VALUE));
        folder.mkdirs();
        String last = uri.getLastPathSegment() == null ? "" : new File(uri.getLastPathSegment()).getName();
        File copy = new File(folder, last.isEmpty() || last.length() > 100 ? "app.apk" : last);
        try {
            try (InputStream in = Hidden.app().getContentResolver().openInputStream(uri)) {
                Files.copy(in, copy.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException | RuntimeException e) {
                Bridge.log("cannot read " + uri, e);
                Files.write(copy.toPath(), new byte[0]);    // so that the user hears about it
            }
            return ask("install", new JSONArray().put(copy.getPath()), true);
        } finally {
            delete(folder);
        }
    }

    // Removing

    private static final Map<Integer, IntentSender> removals = new ConcurrentHashMap<>();

    private static JSONObject remove(String app, int number) {
        JSONObject answer = null;
        if (mayRemove()) answer = ask("uninstall", app, number == 0);
        else Bridge.log(Hidden.self() + " needs android.permission.REQUEST_DELETE_PACKAGES to remove apps", null);
        IntentSender to = removals.remove(number);
        if (to != null) send(to, new Intent().putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, app), answer);
        return answer;
    }

    private static void uninstall(String app, IntentSender to) {
        int number = new SecureRandom().nextInt(Integer.MAX_VALUE - 1) + 1;
        if (to == null) return;
        removals.put(number, to);
        Intent ask = new Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.fromParts("package", app, null)).setPackage(name.getPackageName()).putExtra(REMOVAL, number);
        send(to, new Intent().putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, app).putExtra(Intent.EXTRA_INTENT, ask), PackageInstaller.STATUS_PENDING_USER_ACTION, null, 0);
    }

    /** Tells the app how it went. Without an answer, the phone did not ask. */
    private static void send(IntentSender to, Intent about, JSONObject answer) {
        if (answer == null) {
            send(to, about, PackageInstaller.STATUS_FAILURE_ABORTED, "INSTALL_FAILED_ABORTED: the phone did not ask the user", -115);
            return;
        }
        int status = answer.optInt("status", PackageInstaller.STATUS_FAILURE);
        String app = answer.optString("package"), message = answer.optString("message");
        if (!app.isEmpty() && !app.equals("null")) about.putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, app);
        send(to, about, status, message.equals("INSTALL_FAILED_ABORTED") ? message + ": User rejected permissions" : message, answer.optInt("code"));
    }

    private static void send(IntentSender to, Intent about, int status, String message, int code) {
        about.putExtra(PackageInstaller.EXTRA_STATUS, status);
        if (message != null) about.putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, message).putExtra("android.content.pm.extra.LEGACY_STATUS", code);
        try {
            to.sendIntent(Hidden.app(), 0, about, null, null);
        } catch (IntentSender.SendIntentException e) {
            Bridge.log("the app no longer waits for its installer", null);
        }
    }

    // PackageInstaller

    private static final Object service = Hooks.front("android.content.pm.IPackageInstaller", Installer::handle);
    private static final List<Object> callbacks = new CopyOnWriteArrayList<>();
    private static Map<Integer, Session> sessions;

    static Object service() { return service; }

    private static Object handle(Method method, Object[] args) throws Throwable {
        switch (method.getName()) {
            case "createSession": return create((PackageInstaller.SessionParams) args[0]);
            case "openSession": return get((Integer) args[0]).open();
            case "abandonSession": get((Integer) args[0]).end(false); return null;
            case "updateSessionAppIcon": get((Integer) args[0]).icon = (Bitmap) args[1]; return null;
            case "updateSessionAppLabel": {
                Session it = get((Integer) args[0]);
                it.label = (String) args[1];
                it.save();
                return null;
            }
            case "getSessionInfo": {
                Session it = sessions().get((Integer) args[0]);
                return it == null ? null : it.info();
            }
            case "getAllSessions":
            case "getMySessions": {
                List<Object> all = new ArrayList<>();
                for (Session each : new ArrayList<>(sessions().values())) all.add(each.info());
                return slice(all);
            }
            case "getStagedSessions": return slice(new ArrayList<>());
            case "registerCallback": callbacks.add(args[0]); return null;
            case "unregisterCallback": callbacks.removeIf(each -> binder(each) == binder(args[0])); return null;
            case "uninstall":           // versioned package, caller, flags, receiver, user
            case "uninstallExistingPackage": {
                String app = (String) Hidden.run(args[0], "getPackageName");
                uninstall(app, (IntentSender) args[method.getName().equals("uninstall") ? 3 : 2]);
                return null;
            }
            case "installExistingPackage":  // there is one user
                if (args[3] != null) send((IntentSender) args[3], new Intent().putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, (String) args[0]),
                        Apps.sees((String) args[0]) ? 0 : PackageInstaller.STATUS_FAILURE_INVALID, "", Apps.sees((String) args[0]) ? 1 : -3);
                return null;
            case "requestArchive":
            case "requestUnarchive":
            case "installPackageArchived": throw new UnsupportedOperationException("this phone does not archive apps");
            default: return nothing(method);
        }
    }

    private static IBinder binder(Object callback) { return ((android.os.IInterface) callback).asBinder(); }
    private static Object slice(List<?> all) { return Hidden.make(Hidden.type("android.content.pm.ParceledListSlice"), all); }

    private static Object nothing(Method method) {
        Class<?> type = method.getReturnType();
        return type == boolean.class ? (Object) false : type == int.class ? (Object) 0 : null;
    }

    private static void tell(String what, Object... args) {
        for (Object each : callbacks) {
            try {
                Hidden.run(each, what, args);
            } catch (RuntimeException e) {
                callbacks.remove(each);
            }
        }
    }

    // Sessions

    /** All apps' sessions. capdroid empties it when the phone starts. */
    private static File folder() {
        return new File(Bridge.bus.file("").getAbsoluteFile().getParentFile(), "sessions/" + Hidden.self());
    }

    private static synchronized Map<Integer, Session> sessions() {
        if (sessions != null) return sessions;
        sessions = Collections.synchronizedMap(new TreeMap<>());
        File[] all = folder().listFiles();
        for (File each : all == null ? new File[0] : all) {     // of an earlier process of this app
            try {
                Session it = new Session(Integer.parseInt(each.getName()), new JSONObject(Bus.read(new File(each, META))));
                if (it.committed) delete(each);     // the app was closed while it was being installed, as when it updates itself
                else sessions.put(it.id, it);
            } catch (NumberFormatException | JSONException e) {
                delete(each);
            }
        }
        return sessions;
    }

    private static Session get(int id) {
        Session it = sessions().get(id);
        if (it == null) throw new SecurityException("Caller has no access to session " + id);
        return it;
    }

    private static int create(PackageInstaller.SessionParams params) throws IOException {
        if ((Boolean) Hidden.get(params.getClass(), "isMultiPackage", params)) throw new IllegalArgumentException("this phone installs one app per session");
        if ((Boolean) Hidden.get(params.getClass(), "isStaged", params)) throw new SecurityException("this phone does not install at a restart");
        int id;
        do id = new SecureRandom().nextInt(Integer.MAX_VALUE - 1) + 1; while (sessions().containsKey(id));
        Session it = new Session(id, new JSONObject());
        it.mode = (Integer) Hidden.get(params.getClass(), "mode", params);
        it.reason = (Integer) Hidden.get(params.getClass(), "installReason", params);
        it.size = (Long) Hidden.get(params.getClass(), "sizeBytes", params);
        it.app = (String) Hidden.get(params.getClass(), "appPackageName", params);
        it.label = (String) Hidden.get(params.getClass(), "appLabel", params);
        it.icon = (Bitmap) Hidden.get(params.getClass(), "appIcon", params);
        it.created = System.currentTimeMillis();
        Files.createDirectories(it.folder.toPath());
        it.save();
        sessions().put(id, it);
        tell("onSessionCreated", id);
        return id;
    }

    private static final class Session {
        final int id;
        final File folder;
        int mode = 1, reason, opened;
        long size, created;
        float progress;
        String app, label;
        Bitmap icon;
        boolean sealed, committed;
        IntentSender receiver;
        final List<String> removed = new ArrayList<>(); // parts of the installed app that the new one does without

        Session(int id, JSONObject from) {
            this.id = id;
            folder = new File(folder(), "" + id);
            mode = from.optInt("mode", 1);
            size = from.optLong("size", -1);
            created = from.optLong("created");
            app = from.has("app") ? from.optString("app") : null;
            label = from.has("label") ? from.optString("label") : null;
            committed = from.optBoolean("committed");
        }

        void save() {
            try {
                JSONObject to = new JSONObject().put("mode", mode).put("size", size).put("created", created).put("app", app).put("label", label).put("committed", committed);
                Files.write(new File(folder, META).toPath(), to.toString().getBytes(StandardCharsets.UTF_8));
            } catch (JSONException | IOException e) {
                Bridge.log("cannot keep an install session", e);
            }
        }

        Object info() {
            Class<?> type = PackageInstaller.SessionInfo.class;
            Object it = Hidden.make(type);
            Object[] values = {"sessionId", id, "installerPackageName", Hidden.self(), "progress", progress * 0.8f, "sealed", sealed, "active", opened > 0, "mode", mode,
                    "installReason", reason, "sizeBytes", size, "appPackageName", app, "appIcon", icon, "appLabel", label, "installerUid", android.os.Process.myUid(),
                    "createdMillis", created, "updatedMillis", created, "parentSessionId", -1, "childSessionIds", new int[0], "isCommitted", committed};
            for (int i = 0; i < values.length; i += 2) Hidden.set(type, (String) values[i], it, values[i + 1]);
            return it;
        }

        synchronized Object open() {
            if (opened++ == 0) tell("onSessionActiveChanged", id, true);
            boolean[] closed = {false};
            return Hooks.front("android.content.pm.IPackageInstallerSession", (method, args) -> {
                if (!method.getName().equals("close")) return handle(method, args);
                synchronized (this) {
                    if (!closed[0] && --opened == 0) tell("onSessionActiveChanged", id, false);
                    closed[0] = true;
                }
                return null;
            });
        }

        private Object handle(Method method, Object[] args) throws IOException {
            switch (method.getName()) {
                case "setClientProgress": progress((Float) args[0]); return null;
                case "addClientProgress": progress(progress + (Float) args[0]); return null;
                case "getNames": return names();
                case "openWrite": return write(file((String) args[0]), (Long) args[1]);
                case "openWriteAppMetadata": return write(File.createTempFile("metadata", ".tmp", folder().getParentFile()), 0);
                case "openRead": return ParcelFileDescriptor.open(existing((String) args[0]), ParcelFileDescriptor.MODE_READ_ONLY);
                case "write": {         // name, offset, length, from
                    try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream((ParcelFileDescriptor) args[3])) {
                        Files.copy(in, file((String) args[0]).toPath(), StandardCopyOption.REPLACE_EXISTING);
                    }
                    return null;
                }
                case "stageViaHardLink": {
                    File from = new File((String) args[0]);
                    Files.copy(from.toPath(), file(from.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);
                    return null;
                }
                case "removeSplit":
                    if (mode != 2 || app == null) throw new IllegalStateException("Must specify package name to remove a split");
                    removed.add((String) args[0]);
                    return null;
                case "commit":
                    if (args[0] == null) throw new NullPointerException("statusReceiver");
                    commit((IntentSender) args[0]);
                    return null;
                case "abandon": end(false); return null;
                case "seal": sealed = true; return null;
                case "requestUserPreapproval":  // apps go on without it where a phone does not have it
                    Installer.send((IntentSender) args[1], new Intent().putExtra(PackageInstaller.EXTRA_SESSION_ID, id).putExtra("android.content.pm.extra.PRE_APPROVAL", true),
                            PackageInstaller.STATUS_FAILURE_BLOCKED, "INSTALL_FAILED_PRE_APPROVAL_NOT_AVAILABLE", -29);
                    return null;
                case "transfer": throw new SecurityException("only the app that made a session can use it here");
                case "addChildSessionId": throw new IllegalStateException("Single-session " + id + " cannot have a child");
                case "getParentSessionId": return -1;
                case "getChildSessionIds": return new int[0];
                case "fetchPackageNames": return app == null ? new ArrayList<String>() : new ArrayList<>(Collections.singletonList(app));
                default: return nothing(method);
            }
        }

        private void progress(float now) {
            progress = Math.max(0, Math.min(1, now));
            tell("onSessionProgressChanged", id, progress * 0.8f);
        }

        private String[] names() {
            String[] all = folder.list((in, name) -> !name.equals(META));
            return all == null ? new String[0] : all;
        }

        private File file(String name) {
            if (committed || sealed) throw new SecurityException("a sealed session cannot be changed");
            if (name.isEmpty() || name.indexOf('/') >= 0 || name.equals(".") || name.equals("..") || name.equals(META)) throw new IllegalArgumentException("Invalid name: " + name);
            return new File(folder, name);
        }

        private File existing(String name) throws IOException {
            File file = new File(folder, new File(name).getName());
            if (!file.exists()) throw new java.io.FileNotFoundException(name);
            return file;
        }

        /** The other end of what PackageInstaller.Session.openWrite gives to the app: it writes through a socket. */
        private Object write(File to, long offset) throws IOException {
            try {
                java.io.FileDescriptor file = Os.open(to.getPath(), OsConstants.O_CREAT | OsConstants.O_WRONLY, 0644);
                if (offset > 0) Os.lseek(file, offset, OsConstants.SEEK_SET);
                Object pipe = Hidden.make(Hidden.type("android.os.FileBridge"));
                Object target = Hidden.make(ParcelFileDescriptor.class, file);
                Method set = null;
                for (Method each : pipe.getClass().getDeclaredMethods()) if (each.getName().equals("setTargetFile")) set = each;
                set.setAccessible(true);
                Hidden.invoke(set, pipe, set.getParameterTypes()[0] == ParcelFileDescriptor.class ? target : file);
                ((Thread) pipe).start();
                return Hidden.run(pipe, "getClientSocket");
            } catch (ErrnoException e) {
                throw new IOException(e);
            }
        }

        private void commit(IntentSender to) {
            if (committed) throw new SecurityException("session " + id + " was committed already");
            sealed = true;
            receiver = to;
            progress(1);
            Intent ask = new Intent(CONFIRM).setPackage(name.getPackageName()).putExtra(PackageInstaller.EXTRA_SESSION_ID, id);
            Installer.send(to, new Intent().putExtra(PackageInstaller.EXTRA_SESSION_ID, id).putExtra(Intent.EXTRA_INTENT, ask), PackageInstaller.STATUS_PENDING_USER_ACTION, null, 0);
        }

        /** The user is asked now. Without an answer the phone could not ask, and the app may try again. */
        JSONObject install() throws IOException {
            List<File> files = new ArrayList<>();
            for (String each : names()) if (!each.matches(".*\\.(dm|sdm|prof|fsv_sig|idsig|tmp)")) files.add(new File(folder, each));
            if (mode == 2) files.addAll(installed());   // new parts for an app that is there
            JSONArray paths = new JSONArray();
            for (File each : files) paths.put(each.getPath());
            synchronized (this) {
                if (committed || !sealed) return null;
                committed = true;
                save();
            }
            JSONObject answer;
            if (!mayInstall()) {
                Bridge.log(Hidden.self() + " needs android.permission.REQUEST_INSTALL_PACKAGES to install apps", null);
                answer = new JSONObject();
                try {
                    answer.put("status", PackageInstaller.STATUS_FAILURE_ABORTED).put("code", -115).put("message", "INSTALL_FAILED_ABORTED");
                } catch (JSONException e) {
                    throw new AssertionError(e);
                }
            } else if (files.isEmpty()) {
                throw new IOException("the session has no files");
            } else answer = ask("install", paths, false);
            if (answer == null) {
                committed = false;
                save();
                return null;
            }
            if (receiver != null) Installer.send(receiver, new Intent().putExtra(PackageInstaller.EXTRA_SESSION_ID, id), answer);
            end(answer.optInt("status", 1) == 0);
            return answer;
        }

        private List<File> installed() {
            String apk = app == null ? null : app.equals(Hidden.self()) ? Hidden.info().sourceDir : Apps.apk(app);
            File[] all = apk == null ? null : new File(apk).getParentFile().listFiles((in, name) -> name.endsWith(".apk"));
            List<File> out = new ArrayList<>();
            for (File each : all == null ? new File[0] : all) if (!removed.contains(each.getName().replaceAll("^split_|\\.apk$", ""))) out.add(each);
            return out;
        }

        void end(boolean good) {
            if (sessions().remove(id) == null) return;
            delete(folder);
            tell("onSessionFinished", id, good);
        }
    }

    private static JSONObject confirm(int id) throws IOException {
        Session it = sessions().get(id);
        return it == null ? null : it.install();
    }

    private static void delete(File it) {
        File[] inside = it.listFiles();
        for (File each : inside == null ? new File[0] : inside) delete(each);
        it.delete();
    }

    // News of other apps

    private static volatile String leaving;     // an app that this one may see and that is being removed

    static void news(String what, String app) {
        Desk.app();
        Widgets.news(what, app);
        if (what.equals("removing")) { leaving = Apps.sees(app) ? app : null; return; }
        if (what.equals("myself")) { Broadcasts.system(new Intent(Intent.ACTION_MY_PACKAGE_REPLACED).setPackage(Hidden.self())); return; }
        Permits.others();   // it may define a permission
        boolean replaced = what.equals("replaced"), removed = what.equals("removed");
        if (removed ? !app.equals(leaving) : !Apps.sees(app)) return;
        if (!removed || replaced) Apps.others();
        if (replaced || removed) say(Intent.ACTION_PACKAGE_REMOVED, app, replaced);
        if (removed) say(Intent.ACTION_PACKAGE_FULLY_REMOVED, app, false);
        if (!removed) say(Intent.ACTION_PACKAGE_ADDED, app, replaced);
        if (replaced) say(Intent.ACTION_PACKAGE_REPLACED, app, true);
    }

    private static void say(String action, String app, boolean replacing) {
        Intent intent = new Intent(action, Uri.fromParts("package", app, null)).putExtra(Intent.EXTRA_UID, Bridge.bus.uidOf(app)).putExtra(Intent.EXTRA_REPLACING, replacing)
                .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY);
        if (action.equals(Intent.ACTION_PACKAGE_REMOVED)) intent.putExtra(Intent.EXTRA_DATA_REMOVED, !replacing);
        Broadcasts.system(intent);
    }

    static boolean receives(String action, String app) {
        return !Apps.query(true, Apps.RECEIVER, new Intent(action).setPackage(app), null, Apps.MATCH).isEmpty();
    }
}
