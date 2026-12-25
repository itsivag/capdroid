package dev.apkbox.bridge;

import android.R;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ComponentCallbacks;
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.util.Size;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Android's screen for choosing files: to open, to save, or a whole folder. It shows the phone's storage (Documents) and
 * what other apps offer in a DocumentsProvider of their own. It runs in the app that asks, over its activity. Only the
 * phone may look into those providers, so their apps answer this class through their Desk. What the user chose goes into Access.
 */
final class Picker {
    private static final ComponentName name = new ComponentName("com.android.documentsui", "com.android.documentsui.picker.PickActivity");

    // Which intents

    /** Whether an intent is for the file picker. Photos alone are for the gallery, if there is one. */
    static boolean takes(Intent intent, String type) {
        if (!Documents.on() || intent.getAction() == null || intent.getComponent() != null && !intent.getComponent().equals(name)) return false;
        String app = intent.getPackage();
        if (app != null && !app.equals(name.getPackageName()) && !app.equals("com.google.android.documentsui")) return false;
        switch (intent.getAction()) {
            case Intent.ACTION_OPEN_DOCUMENT:
            case Intent.ACTION_CREATE_DOCUMENT: return type != null;
            case Intent.ACTION_OPEN_DOCUMENT_TREE: return intent.getData() == null;
            case Intent.ACTION_GET_CONTENT:
                if (type == null) return false;
                if (intent.getComponent() != null || app != null) return true;
                for (String each : types(intent, type)) if (!each.startsWith("image/") && !each.startsWith("video/")) return true;
                return Apps.query(true, Apps.ACTIVITY, intent, type, Apps.DEFAULT).isEmpty();
            default: return false;
        }
    }

    private static String[] types(Intent intent, String type) {
        String[] types = intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES);
        return types != null && types.length > 0 ? types : new String[] {type == null ? "*/*" : type};
    }

    /** What apps see when they ask who opens it. */
    static ResolveInfo info() {
        ResolveInfo it = new ResolveInfo();
        it.activityInfo = new ActivityInfo() {      // it has no package with pictures: Android's own folder
            @Override public Drawable loadIcon(PackageManager packages) { return Hidden.app().getContentResolver().getTypeInfo(Document.MIME_TYPE_DIR).getIcon().loadDrawable(Hidden.app()); }
        };
        it.activityInfo.packageName = name.getPackageName();
        it.activityInfo.name = name.getClassName();
        it.activityInfo.exported = it.activityInfo.enabled = true;
        it.activityInfo.nonLocalizedLabel = "Files";
        ApplicationInfo app = it.activityInfo.applicationInfo = new ApplicationInfo();
        app.packageName = name.getPackageName();
        app.nonLocalizedLabel = "Files";
        app.flags = ApplicationInfo.FLAG_SYSTEM;
        app.enabled = true;
        it.isDefault = true;
        return it;
    }

    private static int asked;

    static int start(String from, Intent intent, String type, IBinder source, String who, int code) {
        String key;
        synchronized (Picker.class) {
            key = "files-" + ++asked;
        }
        Chooser.sheets.put(key, sheet -> new Picker(sheet, from, intent, type).show());
        Chooser.watch();
        return Activities.sheet(from, source, who, code, key, intent.getFlags() & Intent.FLAG_ACTIVITY_FORWARD_RESULT);
    }

    // Asking a provider

    private static boolean isProvider(ProviderInfo info) { return info != null && info.exported && info.grantUriPermissions && android.Manifest.permission.MANAGE_DOCUMENTS.equals(info.readPermission); }

    /** Asks for "roots", "children", "way", "picture" or "create". Every row is a Bundle with the columns. */
    private static Bundle ask(String authority, String what, String id, String... more) throws RemoteException {
        Bundle wish = new Bundle();
        wish.putString("authority", authority);
        wish.putString("what", what);
        wish.putString("id", id);
        wish.putStringArray("more", more);
        if (Documents.AUTHORITY.equals(authority)) return serve(wish, Documents.get());
        ProviderInfo info = Grants.provider(DocumentsContract.buildRootsUri(authority));
        if (!isProvider(info)) throw new RemoteException("no documents from " + authority);
        if (info.packageName.equals(Hidden.self())) return serve(wish, own(authority));
        return Phone.ask(Apps.get(info.packageName), Desk.DOCUMENTS, data -> data.writeBundle(wish), reply -> reply.readBundle(Picker.class.getClassLoader()));
    }

    /** Another app's picker asks about one of this app's providers. */
    static void answer(Parcel data, Parcel reply) {
        Bundle wish = data.readBundle(Picker.class.getClassLoader());
        ProviderInfo info = Desk.app().getPackageManager().resolveContentProvider(wish.getString("authority"), 0);
        if (!isProvider(info) || !info.packageName.equals(Hidden.self())) throw new SecurityException("no documents from " + wish.getString("authority"));
        Bundle answer = serve(wish, own(wish.getString("authority")));
        reply.writeNoException();
        reply.writeBundle(answer);
    }

    private static DocumentsProvider own(String authority) {
        Object it = Hidden.call(ContentResolver.class, "acquireProvider", Hidden.app().getContentResolver(), new Class<?>[] {String.class}, authority);
        return (DocumentsProvider) Hidden.run(ContentProvider.class, "coerceToLocalContentProvider", it);
    }

    private static Bundle serve(Bundle wish, DocumentsProvider provider) {
        String authority = wish.getString("authority"), id = wish.getString("id");
        String[] more = wish.getStringArray("more");
        ContentResolver resolver = ContentResolver.wrap(provider);
        Bundle answer = new Bundle();
        try {
            switch (wish.getString("what")) {
                case "roots": rows(resolver.query(DocumentsContract.buildRootsUri(authority), null, null, null), answer); break;
                case "children":
                    rows(resolver.query(DocumentsContract.buildDocumentUri(authority, id), null, null, null), answer);
                    List<Bundle> self = answer.getParcelableArrayList("rows", Bundle.class);
                    if (self == null || self.isEmpty()) throw new IOException("no folder " + id);
                    answer.putBundle("self", self.get(0));
                    rows(resolver.query(DocumentsContract.buildChildDocumentsUri(authority, id), null, null, null), answer);
                    break;
                case "way": {
                    ArrayList<Bundle> way = new ArrayList<>();
                    for (String each : provider.findDocumentPath(null, id).getPath()) {
                        rows(resolver.query(DocumentsContract.buildDocumentUri(authority, each), null, null, null), answer);
                        way.addAll(answer.getParcelableArrayList("rows", Bundle.class));
                    }
                    answer.putParcelableArrayList("rows", way);
                    break;
                }
                case "picture": {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    Bitmap picture = resolver.loadThumbnail(DocumentsContract.buildDocumentUri(authority, id), new Size(128, 128), null);
                    picture.compress(Bitmap.CompressFormat.PNG, 100, out);
                    answer.putByteArray("picture", out.toByteArray());
                    break;
                }
                case "create": {
                    Uri made = DocumentsContract.createDocument(resolver, DocumentsContract.buildDocumentUri(authority, id), more[0], more[1]);
                    if (made != null) answer.putString("id", DocumentsContract.getDocumentId(made));
                    break;
                }
                default: throw new IllegalArgumentException(wish.getString("what"));
            }
        } catch (IOException | RuntimeException e) {
            if (!"picture".equals(wish.getString("what"))) Bridge.log("no " + wish.getString("what") + " from " + authority, e);
            answer.putString(DocumentsContract.EXTRA_ERROR, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        return answer;
    }

    private static void rows(Cursor from, Bundle to) {
        ArrayList<Bundle> rows = new ArrayList<>();
        if (from == null) to.putString(DocumentsContract.EXTRA_ERROR, "no answer");
        else try (Cursor c = from) {
            while (c.moveToNext()) {
                Bundle row = new Bundle();
                for (int i = 0; i < c.getColumnCount(); i++) {
                    if (c.getType(i) == Cursor.FIELD_TYPE_INTEGER) row.putLong(c.getColumnName(i), c.getLong(i));
                    else if (c.getType(i) != Cursor.FIELD_TYPE_NULL && c.getType(i) != Cursor.FIELD_TYPE_BLOB) row.putString(c.getColumnName(i), c.getString(i));
                }
                rows.add(row);
            }
            Bundle extras = c.getExtras();
            to.putBoolean(DocumentsContract.EXTRA_LOADING, extras != null && extras.getBoolean(DocumentsContract.EXTRA_LOADING));
            for (String each : new String[] {DocumentsContract.EXTRA_INFO, DocumentsContract.EXTRA_ERROR}) if (extras != null && extras.getString(each) != null) to.putString(each, extras.getString(each));
        }
        to.putParcelableArrayList("rows", rows);
    }

    private static String text(Bundle row, String column) { return row.getString(column, ""); }
    private static String id(Bundle row) { return row.getString(Document.COLUMN_DOCUMENT_ID); }
    private static String title(Bundle row) { return text(row, Document.COLUMN_DISPLAY_NAME); }
    private static boolean folder(Bundle row) { return Document.MIME_TYPE_DIR.equals(row.getString(Document.COLUMN_MIME_TYPE)); }
    private static boolean has(Bundle row, int flag) { return (row.getLong(Document.COLUMN_FLAGS) & flag) != 0; }

    // The screen

    /** What the user can go to directly: a folder of the phone, a root of another app's provider, or an app that offers content itself. */
    private static final class Place {
        String authority, title;
        Bundle start;       // the document where it begins
        long flags;
        ResolveInfo app;    // whose it is
        boolean leaves;     // it opens the app
    }

    private static final ExecutorService work = Executors.newFixedThreadPool(4, run -> {
        Thread thread = new Thread(run, "apkbox-files");
        thread.setDaemon(true);
        return thread;
    });

    private final Activity activity;
    private final String from, type;
    private final Intent intent;
    private final String[] types;
    private final boolean saves, tree, gets, many;
    private final List<Place> places = new ArrayList<>();
    private Place place;
    private List<Bundle> way = new ArrayList<>();       // the folders from the place's start to where the user is
    private List<Bundle> rows = new ArrayList<>();
    private Bundle here = new Bundle();                 // the folder as its provider describes it now
    private final Map<String, Bundle> chosen = new LinkedHashMap<>();
    private final Map<String, Bitmap> pictures = new HashMap<>();
    private Bundle replaces;    // the file whose name the user took over
    private String named, said = "Loading…";
    private boolean over;
    private int turn;           // counts the folders, so that a late answer is not shown in the next one

    private Sheet look;
    private int text, quiet, card, accent;
    private LinearLayout shelf;
    private TextView heading, empty, done;
    private View make;
    private EditText field;
    private BaseAdapter list;

    private Picker(Activity activity, String from, Intent intent, String type) {
        this.activity = activity;
        this.from = from;
        this.intent = intent;
        this.type = type;
        types = types(intent, type);
        saves = Intent.ACTION_CREATE_DOCUMENT.equals(intent.getAction());
        tree = Intent.ACTION_OPEN_DOCUMENT_TREE.equals(intent.getAction());
        gets = Intent.ACTION_GET_CONTENT.equals(intent.getAction());
        many = !saves && !tree && intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false);
        named = saves ? intent.getStringExtra(Intent.EXTRA_TITLE) : null;
    }

    private void show() {
        activity.setResult(Activity.RESULT_CANCELED);
        for (String[] each : new String[][] {{"Downloads", "Download"}, {"Documents", "Documents"}, {"Pictures", "Pictures"}, {"Camera", "DCIM"}, {"Internal storage", ""}}) {
            Place it = new Place();
            it.authority = Documents.AUTHORITY;
            it.title = each[0];
            it.start = new Bundle();
            it.start.putString(Document.COLUMN_DOCUMENT_ID, Documents.ROOT + ":" + each[1]);
            it.start.putString(Document.COLUMN_DISPLAY_NAME, each[0]);
            it.flags = Root.FLAG_SUPPORTS_CREATE | Root.FLAG_SUPPORTS_IS_CHILD | Root.FLAG_LOCAL_ONLY;
            places.add(it);
        }
        // Where the app has said that it handles Back this way, no key comes. The sheet then has no other callback.
        activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        draw();
        Application app = activity.getApplication();
        app.registerComponentCallbacks(new ComponentCallbacks() {
            @Override public void onConfigurationChanged(Configuration now) {
                if (activity.isDestroyed()) app.unregisterComponentCallbacks(this);
                else activity.getMainExecutor().execute(Picker.this::draw);     // once the activity has the new sizes, too
            }
            @Override public void onLowMemory() {}
        });
        Uri first = intent.getParcelableExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.class);
        if (first == null) go(places.get(tree ? 1 : 0));
        else work.execute(() -> {
            Bundle there = null;
            String authority = first.getAuthority();
            try {
                String id = DocumentsContract.isTreeUri(first) && first.getPathSegments().size() < 4 ? DocumentsContract.getTreeDocumentId(first) : DocumentsContract.getDocumentId(first);
                there = ask(authority, "way", id);
            } catch (RemoteException | RuntimeException e) {
                Bridge.log("cannot begin at " + first, e);
            }
            List<Bundle> way = there == null || there.containsKey(DocumentsContract.EXTRA_ERROR) ? new ArrayList<>() : there.getParcelableArrayList("rows", Bundle.class);
            if (!way.isEmpty() && !folder(way.get(way.size() - 1))) way.remove(way.size() - 1);
            ui(() -> {
                if (place != null) return;     // the user was faster
                if (way.isEmpty()) go(places.get(tree ? 1 : 0));
                else begin(authority, way);
            });
        });
        others();
    }

    /** Starts inside a place: the one that has the folder, or else one of its own, until the provider's roots are here. */
    private void begin(String authority, List<Bundle> way) {
        Place best = null;
        int cut = 0;
        for (Place each : places) {
            for (int i = 0; !each.leaves && each.authority.equals(authority) && i < way.size(); i++) if (id(way.get(i)).equals(id(each.start)) && i >= cut) { best = each; cut = i; }
        }
        if (best == null) {
            best = new Place();
            best.authority = authority;
            best.start = way.get(0);
            best.title = title(way.get(0));
            best.flags = Root.FLAG_SUPPORTS_CREATE | Root.FLAG_SUPPORTS_IS_CHILD;
        }
        place = best;
        this.way = new ArrayList<>(way.subList(cut, way.size()));
        this.way.set(0, best.start);
        load();
    }

    /** The places of other apps come when they answer; an app that does not run starts for it. */
    private void others() {
        String self = Hidden.self();
        for (ResolveInfo app : Apps.query(true, 3, new Intent(DocumentsContract.PROVIDER_INTERFACE), null, Apps.MATCH)) {
            if (!isProvider(app.providerInfo) || app.providerInfo.packageName.equals(self) && intent.getBooleanExtra(DocumentsContract.EXTRA_EXCLUDE_SELF, false)) continue;
            String authority = app.providerInfo.authority.split(";")[0];
            work.execute(() -> {
                Bundle answer;
                try {
                    answer = ask(authority, "roots", null);
                } catch (RemoteException | RuntimeException e) {
                    Bridge.log("no files from " + app.providerInfo.packageName, e);
                    return;
                }
                List<Bundle> roots = answer.getParcelableArrayList("rows", Bundle.class);
                ui(() -> {
                    for (Bundle root : roots == null ? new ArrayList<Bundle>() : roots) {
                        Place it = new Place();
                        it.app = app;
                        it.authority = authority;
                        it.title = text(root, Root.COLUMN_TITLE);
                        if (it.title.isEmpty()) it.title = "" + app.loadLabel(activity.getPackageManager());
                        it.flags = root.getLong(Root.COLUMN_FLAGS);
                        it.start = new Bundle();
                        it.start.putString(Document.COLUMN_DOCUMENT_ID, root.getString(Root.COLUMN_DOCUMENT_ID));
                        it.start.putString(Document.COLUMN_DISPLAY_NAME, it.title);
                        if (id(it.start) != null && offers(it, root.getString(Root.COLUMN_MIME_TYPES))) places.add(it);
                    }
                    shelve();
                });
            });
        }
        if (!gets) return;
        Intent plain = new Intent(intent).setComponent(null).setPackage(null);
        for (ResolveInfo app : Activities.candidates(from, plain, type)) {
            Place it = new Place();
            it.app = app;
            it.title = "" + app.loadLabel(activity.getPackageManager());
            it.leaves = true;
            places.add(it);
        }
        shelve();
    }

    private boolean offers(Place it, String has) {
        if (saves && (it.flags & Root.FLAG_SUPPORTS_CREATE) == 0 || tree && (it.flags & Root.FLAG_SUPPORTS_IS_CHILD) == 0) return false;
        if (!saves && !tree && (it.flags & Root.FLAG_EMPTY) != 0) return false;
        if (intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false) && (it.flags & Root.FLAG_LOCAL_ONLY) == 0) return false;
        if (tree || TextUtils.isEmpty(has)) return true;
        for (String each : has.split("\n")) for (String type : types) if (ClipDescription.compareMimeTypes(each, type) || ClipDescription.compareMimeTypes(type, each)) return true;
        return false;
    }

    // Going about

    private void go(Place to) {
        if (to.leaves) {
            Intent own = new Intent(intent).setPackage(null).setComponent(Activities.name(to.app.activityInfo)).addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT);
            Activities.start(from, own, type, (IBinder) Hidden.run(activity, "getActivityToken"), null, -1, null);
            activity.finish();
            return;
        }
        place = to;
        way = new ArrayList<>(Collections.singletonList(to.start));
        load();
    }

    private void open(Bundle folder) {
        way.add(folder);
        load();
    }

    private void back() {
        if (way.size() > 1) {
            way.remove(way.size() - 1);
            load();
        } else {
            activity.finish();
        }
    }

    private void load() {
        rows = new ArrayList<>();
        here = new Bundle();
        said = "Loading…";
        replaces = null;
        pictures.clear();
        turn++;
        refresh();
        shelve();
        fetch(turn);
    }

    private void fetch(int turn) {
        Place place = this.place;
        String id = id(way.get(way.size() - 1));
        work.execute(() -> {
            Bundle answer;
            try {
                answer = ask(place.authority, "children", id);
            } catch (RemoteException | RuntimeException e) {
                Bridge.log("cannot show " + id, e);
                answer = new Bundle();
                answer.putString(DocumentsContract.EXTRA_ERROR, "This folder cannot be shown");
            }
            List<Bundle> in = answer.getParcelableArrayList("rows", Bundle.class);
            List<Bundle> sorted = in == null ? new ArrayList<>() : in;
            sorted.removeIf(each -> id(each) == null || title(each).startsWith("."));
            sorted.sort(Comparator.comparing((Bundle each) -> !folder(each)).thenComparing(Picker::title, String.CASE_INSENSITIVE_ORDER));
            Bundle got = answer;
            ui(() -> {
                if (turn != this.turn) return;
                boolean loads = got.getBoolean(DocumentsContract.EXTRA_LOADING);
                rows = sorted;
                here = got.getBundle("self") == null ? new Bundle() : got.getBundle("self");
                said = loads ? "Loading…" : got.containsKey(DocumentsContract.EXTRA_ERROR) ? got.getString(DocumentsContract.EXTRA_ERROR) : got.getString(DocumentsContract.EXTRA_INFO, "No items");
                refresh();
                if (loads) empty.postDelayed(() -> { if (turn == this.turn) fetch(turn); }, 700);  // a provider that is still fetching them
            });
        });
    }

    private void ui(Runnable what) {
        activity.runOnUiThread(() -> {
            if (!activity.isDestroyed() && !activity.isFinishing()) what.run();
        });
    }

    // Choosing

    private boolean fits(Bundle file) {
        if (folder(file)) return true;
        if (tree) return false;
        if (has(file, Document.FLAG_VIRTUAL_DOCUMENT) && intent.hasCategory(Intent.CATEGORY_OPENABLE)) return false;
        if (saves && !has(file, Document.FLAG_SUPPORTS_WRITE)) return false;
        for (String each : types) if (ClipDescription.compareMimeTypes(text(file, Document.COLUMN_MIME_TYPE), each)) return true;
        return false;
    }

    private Uri uri(String id) { return DocumentsContract.buildDocumentUri(place.authority, id); }

    private void tapped(Bundle row) {
        if (folder(row)) {
            open(row);
        } else if (saves) {
            field.setText(title(row));
            replaces = row;
        } else if (many) {
            String key = uri(id(row)).toString();
            if (chosen.remove(key) == null) chosen.put(key, row);
            refresh();
        } else {
            finish(Collections.singletonList(uri(id(row))));
        }
    }

    private void finish(List<Uri> uris) {
        if (over) return;
        over = true;
        int flags = gets ? Grants.READ : Grants.READ | Grants.WRITE | Grants.KEEP | (tree ? Grants.PREFIX : 0);
        Intent data = new Intent().addFlags(flags);
        if (uris.size() == 1) {
            data.setData(uris.get(0));
        } else {
            ClipData clip = new ClipData(null, types, new ClipData.Item(uris.get(0)));
            for (Uri each : uris.subList(1, uris.size())) clip.addItem(new ClipData.Item(each));
            data.setClipData(clip);
        }
        for (Uri each : uris) Access.give(Hidden.self(), each, flags);
        Grants.taken(data);
        activity.setResult(Activity.RESULT_OK, data);
        activity.finish();
    }

    private void done() {
        if (many) {
            List<Uri> uris = new ArrayList<>();
            for (String each : chosen.keySet()) uris.add(Uri.parse(each));
            finish(uris);
        } else if (tree) {
            String folder = title(way.get(way.size() - 1));
            Uri uri = DocumentsContract.buildTreeDocumentUri(place.authority, id(way.get(way.size() - 1)));
            dialog().setTitle("Allow " + app() + " to access files in " + folder + "?").setMessage("This will let " + app() + " access current and future content stored in " + folder + ".")
                    .setPositiveButton("Allow", (d, w) -> finish(Collections.singletonList(uri))).setNegativeButton("Cancel", null).show();
        } else if (replaces != null && title(replaces).equals(name())) {
            Uri uri = uri(id(replaces));
            dialog().setTitle("Overwrite " + name() + "?").setPositiveButton("OK", (d, w) -> finish(Collections.singletonList(uri))).setNegativeButton("Cancel", null).show();
        } else {
            create(type, name(), made -> finish(Collections.singletonList(uri(made))));
        }
    }

    private String name() { return field == null ? "" : field.getText().toString().trim(); }

    private void create(String type, String name, java.util.function.Consumer<String> then) {
        Place place = this.place;
        String in = id(way.get(way.size() - 1));
        done.setEnabled(false);     // not twice
        work.execute(() -> {
            String made = null;
            try {
                made = ask(place.authority, "create", in, type, name).getString("id");
            } catch (RemoteException | RuntimeException e) {
                Bridge.log("cannot create " + name, e);
            }
            String id = made;
            ui(() -> {
                refresh();
                if (id != null) then.accept(id);
                else Toast.makeText(activity.getApplicationContext(), Document.MIME_TYPE_DIR.equals(type) ? "Could not create the folder" : "Could not save the file", Toast.LENGTH_SHORT).show();
            });
        });
    }

    private void newFolder() {
        AlertDialog.Builder ask = dialog();
        EditText name = new EditText(ask.getContext());
        name.setSingleLine();
        name.setHint("Folder name");
        FrameLayout frame = new FrameLayout(ask.getContext());
        frame.setPadding(look.dp(20), look.dp(8), look.dp(20), 0);
        frame.addView(name);
        ask.setTitle("New folder").setView(frame).setNegativeButton("Cancel", null).setPositiveButton("Create", (d, w) -> {
            String wanted = name.getText().toString().trim();
            if (!wanted.isEmpty()) create(Document.MIME_TYPE_DIR, wanted, made -> {
                Bundle folder = new Bundle();
                folder.putString(Document.COLUMN_DOCUMENT_ID, made);
                folder.putString(Document.COLUMN_DISPLAY_NAME, wanted);
                open(folder);
            });
        }).show();
        name.requestFocus();
    }

    private AlertDialog.Builder dialog() { return new AlertDialog.Builder(activity, look.dark ? R.style.Theme_DeviceDefault_Dialog_Alert : R.style.Theme_DeviceDefault_Light_Dialog_Alert); }

    private CharSequence app() { return Hidden.info().loadLabel(Hidden.app().getPackageManager()); }

    // Drawing

    private void draw() {
        if (field != null) named = field.getText().toString();
        look = new Sheet(activity, null);
        text = look.color(R.color.system_on_surface_light, R.color.system_on_surface_dark);
        quiet = look.color(R.color.system_on_surface_variant_light, R.color.system_on_surface_variant_dark);
        card = look.color(R.color.system_surface_container_highest_light, R.color.system_surface_container_highest_dark);
        accent = look.color(R.color.system_primary_light, R.color.system_primary_dark);
        boolean wide = activity.getResources().getDisplayMetrics().widthPixels >= look.dp(600);

        Window window = activity.getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        window.setDecorFitsSystemWindows(false);
        window.setLayout(-1, -1);
        LinearLayout root = new LinearLayout(activity) {
            @Override public boolean dispatchKeyEvent(KeyEvent event) {
                if (super.dispatchKeyEvent(event)) return true;
                if (event.getKeyCode() != KeyEvent.KEYCODE_BACK) return false;
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) back();
                return true;
            }
        };
        root.setBackgroundColor(look.color(R.color.system_surface_light, R.color.system_surface_dark));
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()), keys = insets.getInsets(WindowInsets.Type.ime());
            root.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, keys.bottom));
            return WindowInsets.CONSUMED;
        });

        shelf = wide ? look.column() : new LinearLayout(activity);
        ViewGroup scroll = wide ? new ScrollView(activity) : new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(shelf);
        shelf.setPadding(look.dp(12), look.dp(wide ? 12 : 4), look.dp(12), look.dp(4));

        LinearLayout main = look.column();
        main.addView(bar(), new LinearLayout.LayoutParams(-1, look.dp(64)));
        if (wide) root.addView(scroll, new LinearLayout.LayoutParams(look.dp(232), -1));
        else main.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        FrameLayout middle = new FrameLayout(activity);
        ListView view = new ListView(activity);
        view.setDivider(null);
        view.setSelector(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
        view.setPadding(0, look.dp(4), 0, look.dp(8));
        view.setClipToPadding(false);
        view.setAdapter(list = new BaseAdapter() {
            @Override public int getCount() { return rows.size(); }
            @Override public Object getItem(int at) { return rows.get(at); }
            @Override public long getItemId(int at) { return at; }
            @Override public View getView(int at, View old, ViewGroup in) { return row(rows.get(at), (LinearLayout) old); }
        });
        middle.addView(view);
        empty = look.label("", 14, quiet);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(look.dp(32), 0, look.dp(32), 0);
        middle.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        main.addView(middle, new LinearLayout.LayoutParams(-1, 0, 1));
        if (saves || tree || many) main.addView(foot());
        root.addView(main, new LinearLayout.LayoutParams(0, -1, 1));

        activity.setContentView(root);
        activity.setTitle(heading());
        int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        window.getInsetsController().setSystemBarsAppearance(look.dark ? 0 : light, light);
        root.requestFocus();
        shelve();
        refresh();
    }

    private String heading() { return saves ? "Save to" : tree ? "Choose a folder" : many ? "Choose files" : "Choose a file"; }

    private View bar() {
        LinearLayout bar = new LinearLayout(activity);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(look.dp(4), 0, look.dp(8), 0);
        TextView back = look.label("←", 24, text);
        back.setGravity(Gravity.CENTER);
        Sheet.tap(back, "Back", this::back);
        bar.addView(back, new LinearLayout.LayoutParams(look.dp(48), look.dp(48)));
        LinearLayout both = look.column();
        heading = look.label("", 20, text);
        heading.setSingleLine();
        heading.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        CharSequence prompt = intent.getCharSequenceExtra(DocumentsContract.EXTRA_PROMPT);
        TextView what = look.label(prompt != null ? prompt : heading() + " · " + app(), 12, quiet);
        what.setSingleLine();
        what.setEllipsize(TextUtils.TruncateAt.END);
        both.addView(what);
        both.addView(heading);
        LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(0, -2, 1);
        at.setMargins(look.dp(4), 0, look.dp(8), 0);
        bar.addView(both, at);
        if (saves || tree) bar.addView(make = look.button("New folder", false, this::newFolder));
        return bar;
    }

    private View foot() {
        LinearLayout foot = new LinearLayout(activity);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.setPadding(look.dp(16), look.dp(8), look.dp(8), look.dp(8));
        foot.setBackgroundColor(look.color(R.color.system_surface_container_light, R.color.system_surface_container_dark));
        done = look.button(saves ? "Save" : tree ? "Use this folder" : "Open", true, this::done);
        if (saves) {
            field = new EditText(new ContextThemeWrapper(activity, look.dark ? R.style.Theme_DeviceDefault : R.style.Theme_DeviceDefault_Light));
            field.setSingleLine();
            field.setTextSize(16);
            field.setTextColor(text);
            field.setHint("File name");
            field.setContentDescription("File name");
            field.setText(named);
            field.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) { refresh(); }
            });
            foot.addView(field, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams at = (LinearLayout.LayoutParams) done.getLayoutParams();
            at.setMarginStart(look.dp(12));
        } else {
            foot.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        }
        foot.addView(done);
        return foot;
    }

    /** What depends on where the user is and what is chosen. */
    private void refresh() {
        boolean known = here.containsKey(Document.COLUMN_DOCUMENT_ID), creates = known && has(here, Document.FLAG_DIR_SUPPORTS_CREATE);
        heading.setText(way.isEmpty() ? "" : title(way.get(way.size() - 1)));
        // Since Android 11 an app cannot have the whole storage or all downloads.
        boolean blocked = tree && has(here, Document.FLAG_DIR_BLOCKS_OPEN_DOCUMENT_TREE) && Hidden.info().targetSdkVersion >= 30;
        empty.setText(rows.isEmpty() ? said : "");
        if (make != null) make.setVisibility(creates ? View.VISIBLE : View.INVISIBLE);
        if (done != null) {
            boolean ready = saves ? creates && !name().isEmpty() : tree ? known && !blocked : !chosen.isEmpty();
            done.setEnabled(ready);
            done.setAlpha(ready ? 1 : .4f);
            if (tree) done.setText(blocked ? "Can’t use this folder" : "Use this folder");
            if (many) done.setText(chosen.isEmpty() ? "Open" : "Open (" + chosen.size() + ")");
        }
        list.notifyDataSetChanged();
    }

    private void shelve() {
        shelf.removeAllViews();
        for (Place each : places) {
            LinearLayout it = new LinearLayout(activity);
            it.setGravity(Gravity.CENTER_VERTICAL);
            it.setPadding(look.dp(14), look.dp(9), look.dp(16), look.dp(9));
            it.setBackground(look.shape(each == place ? card : Color.TRANSPARENT, 20, 20, 20, 20));
            if (each.app != null) {
                ImageView icon = new ImageView(activity);
                PackageManager packages = activity.getPackageManager();
                work.execute(() -> {
                    Drawable drawn = each.app.loadIcon(packages);
                    ui(() -> icon.setImageDrawable(drawn));
                });
                LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(look.dp(20), look.dp(20));
                at.setMarginEnd(look.dp(8));
                it.addView(icon, at);
            }
            TextView title = look.label(each.title, 14, each == place ? text : quiet);
            title.setSingleLine();
            it.addView(title);
            it.setSelected(each == place);
            Sheet.tap(it, each.title, () -> go(each));
            shelf.addView(it, new LinearLayout.LayoutParams(shelf.getOrientation() == LinearLayout.VERTICAL ? -1 : -2, -2));
        }
    }

    private View row(Bundle file, LinearLayout old) {
        LinearLayout row = old;
        if (row == null) {
            row = new LinearLayout(activity);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(look.dp(16), look.dp(10), look.dp(16), look.dp(10));
            ImageView icon = new ImageView(activity);
            android.graphics.drawable.GradientDrawable corners = look.shape(card, 0, 0, 0, 0);
            corners.setCornerRadius(look.dp(10));   // the only kind that a picture can be cut to
            icon.setBackground(corners);
            icon.setClipToOutline(true);
            row.addView(icon, new LinearLayout.LayoutParams(look.dp(44), look.dp(44)));
            LinearLayout both = look.column();
            for (int size : new int[] {16, 12}) {
                TextView line = look.label("", size, size == 16 ? text : quiet);
                line.setSingleLine();
                line.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                both.addView(line);
            }
            LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(0, -2, 1);
            at.setMargins(look.dp(16), 0, look.dp(8), 0);
            row.addView(both, at);
            TextView mark = look.label("", 14, look.color(R.color.system_on_primary_light, R.color.system_on_primary_dark));
            mark.setGravity(Gravity.CENTER);
            row.addView(mark, new LinearLayout.LayoutParams(look.dp(24), look.dp(24)));
        }
        boolean fits = fits(file), marked = chosen.containsKey(uri(id(file)).toString());
        LinearLayout both = (LinearLayout) row.getChildAt(1);
        ((TextView) both.getChildAt(0)).setText(title(file));
        ((TextView) both.getChildAt(1)).setText(about(file));
        both.getChildAt(1).setVisibility(about(file).isEmpty() ? View.GONE : View.VISIBLE);
        TextView mark = (TextView) row.getChildAt(2);
        mark.setVisibility(many && !folder(file) ? View.VISIBLE : View.GONE);
        mark.setText(marked ? "✓" : "");
        android.graphics.drawable.GradientDrawable circle = look.shape(marked ? accent : Color.TRANSPARENT, 12, 12, 12, 12);
        if (!marked) circle.setStroke(look.dp(1.5f), quiet);
        mark.setBackground(circle);
        icon((ImageView) row.getChildAt(0), file);
        Sheet.tap(row, title(file), () -> tapped(file));
        row.setEnabled(fits);
        row.setSelected(marked);
        row.setAlpha(fits ? 1 : .38f);
        return row;
    }

    private String about(Bundle file) {
        if (!TextUtils.isEmpty(file.getString(Document.COLUMN_SUMMARY))) return file.getString(Document.COLUMN_SUMMARY);
        List<String> all = new ArrayList<>();
        if (!folder(file) && file.containsKey(Document.COLUMN_SIZE)) all.add(Formatter.formatShortFileSize(activity, file.getLong(Document.COLUMN_SIZE)));
        long date = file.getLong(Document.COLUMN_LAST_MODIFIED);
        if (date > 0) all.add(DateUtils.formatDateTime(activity, date, DateUtils.isToday(date) ? DateUtils.FORMAT_SHOW_TIME : DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH));
        return String.join(" · ", all);
    }

    /** The picture of a photo, or Android's symbol for the kind of file. */
    private void icon(ImageView view, Bundle file) {
        String id = id(file);
        view.setTag(id);
        Bitmap known = pictures.get(id);
        view.setScaleType(known != null ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.CENTER_INSIDE);
        view.setPadding(known != null ? 0 : look.dp(10), known != null ? 0 : look.dp(10), known != null ? 0 : look.dp(10), known != null ? 0 : look.dp(10));
        if (known != null) {
            view.setImageBitmap(known);
            return;
        }
        view.setImageIcon(activity.getContentResolver().getTypeInfo(folder(file) ? Document.MIME_TYPE_DIR : text(file, Document.COLUMN_MIME_TYPE)).getIcon());
        if (!has(file, Document.FLAG_SUPPORTS_THUMBNAIL) || pictures.containsKey(id)) return;
        pictures.put(id, null);     // asked for
        int turn = this.turn;
        String authority = place.authority;
        work.execute(() -> {
            byte[] bytes = null;
            try {
                bytes = ask(authority, "picture", id).getByteArray("picture");
            } catch (RemoteException | RuntimeException e) {
                // then it keeps its symbol
            }
            Bitmap picture = bytes == null ? null : BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            ui(() -> {
                if (turn != this.turn || picture == null) return;
                pictures.put(id, picture);
                list.notifyDataSetChanged();
            });
        });
    }
}
