package dev.apkbox.bridge;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.slice.Slice;
import android.app.slice.SliceItem;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.XmlResourceParser;
import android.credentials.CredentialOption;
import android.credentials.GetCredentialException;
import android.credentials.GetCredentialRequest;
import android.credentials.GetCredentialResponse;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.IBinder;
import android.os.ICancellationSignal;
import android.os.Parcel;
import android.service.credentials.BeginGetCredentialOption;
import android.service.credentials.BeginGetCredentialRequest;
import android.service.credentials.BeginGetCredentialResponse;
import android.service.credentials.CallingAppInfo;
import android.service.credentials.CredentialEntry;
import android.service.credentials.CredentialProviderService;
import android.service.credentials.IBeginGetCredentialCallback;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.xmlpull.v1.XmlPullParser;

/** The phone's installed microG Google-ID provider. Query candidates, let the user choose,
 *  and return only a credential produced by the real provider. The Desk never exposes its
 *  protected service binder or provider-issued PendingIntent to the requesting application. */
final class Credentials {
    private static final String GMS = "com.google.android.gms";
    private static final String GOOGLE_ID = "com.google.android.libraries.identity.googleid.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL";
    private static final String ACTION = "android.service.credentials.system.CredentialProviderService";
    private static final String PERMISSION = "android.permission.BIND_CREDENTIAL_PROVIDER_SERVICE";
    private static final ComponentName PROVIDER = new ComponentName(GMS, "com.google.android.gms.auth.api.credentials.credman.service.GoogleIdService");
    private static final long LIFETIME = TimeUnit.MINUTES.toMillis(3);
    private static final Map<String, Session> sessions = new ConcurrentHashMap<>();

    // Log stages only. Never print credential bundles, labels, account names,
    // token values, provider exception messages, or opaque selection handles.
    private static void stage(String step) { android.util.Log.i("apkbox-credential", step); }

    private static Object unavailable(String step) { stage(step); return null; }

    private static boolean trusted() {
        if (Bridge.bus == null) return false;
        PackageInfo info = Apps.info(GMS, PackageManager.GET_SIGNING_CERTIFICATES);
        return info != null && GMS.equals(info.packageName) && MicroG.wants(info);
    }

    private static boolean eligible(CredentialOption option) {
        return GOOGLE_ID.equals(option.getType()) && (option.getAllowedProviders().isEmpty() || option.getAllowedProviders().contains(PROVIDER));
    }

    // Caller side: no full retrieval bundle goes to the provider before selection.
    static Object get(GetCredentialRequest request, Object callback, String caller) {
        if (Bridge.bus == null) return unavailable("request unavailable: phone IPC not ready");
        if (Hidden.app() == null || !Hidden.self().equals(caller) || request.getOrigin() != null)
            return unavailable("request rejected: caller or origin not eligible");
        if (request.getCredentialOptions().stream().noneMatch(Credentials::eligible))
            return unavailable("request unavailable: no eligible Google-ID option");
        if (Apps.get(GMS) == null || !trusted()) return unavailable("request unavailable: trusted provider not installed");
        stage("request accepted: querying provider");
        Object transport = Hidden.run(CancellationSignal.class, "createTransport");
        CancellationSignal signal = (CancellationSignal) Hidden.run(CancellationSignal.class, "fromTransport", transport);
        Query operation = new Query(request, callback, signal);
        signal.setOnCancelListener(() -> operation.error(GetCredentialException.TYPE_USER_CANCELED));
        operation.start();
        return transport;
    }

    private static final class Choice {
        final int index, option;
        final String label;
        Choice(int index, int option, String label) { this.index = index; this.option = option; this.label = label; }
    }

    private static final class Offers {
        final String session;
        final List<Choice> choices = new ArrayList<>();
        Offers(Parcel reply) {
            session = reply.readString();
            int count = reply.readInt();
            if (count < 0 || count > 100) throw new IllegalArgumentException("invalid credential offers");
            for (int i = 0; i < count; i++) choices.add(new Choice(reply.readInt(), reply.readInt(), reply.readString()));
        }
    }

    private static final class Query {
        final GetCredentialRequest request;
        final Object callback;
        final CancellationSignal signal;
        final AtomicBoolean done = new AtomicBoolean();
        final List<CredentialOption> options = new ArrayList<>();
        volatile Activity sheet;
        volatile boolean selecting;
        int authenticationRounds;
        Query(GetCredentialRequest request, Object callback, CancellationSignal signal) {
            this.request = request;
            this.callback = callback;
            this.signal = signal;
            for (CredentialOption option : request.getCredentialOptions()) if (eligible(option)) options.add(option);
        }
        void start() {
            Thread worker = new Thread(() -> {
                try {
                    Link link = Phone.reach(Apps.get(GMS));
                    if (link == null) { stage("query unavailable: provider IPC not connected"); error(GetCredentialException.TYPE_NO_CREDENTIAL); return; }
                    Offers offers = Hooks.ask(link, Desk.CREDENTIAL_QUERY, out -> {
                        out.writeInt(request.alwaysSendAppInfoToProvider() ? 1 : 0);
                        out.writeInt(options.size());
                        for (CredentialOption option : options) {
                            out.writeString(option.getType());
                            out.writeBundle(option.getCandidateQueryData());
                        }
                    }, Offers::new);
                    if (offers.session == null || offers.choices.isEmpty()) { stage("query completed: no credential offers"); error(GetCredentialException.TYPE_NO_CREDENTIAL); return; }
                    stage("query completed: credential offers available");
                    Hidden.app().getMainExecutor().execute(() -> show(link, offers));
                } catch (Exception | LinkageError | AssertionError e) {
                    stage("query failed: " + e.getClass().getSimpleName());
                    error(GetCredentialException.TYPE_UNKNOWN);
                }
            }, "apkbox-credentials");
            worker.setDaemon(true);
            worker.start();
        }
        void show(Link link, Offers offers) {
            if (done.get() || signal.isCanceled()) return;
            String key = "credential-" + UUID.randomUUID();
            Chooser.sheets.put(key, activity -> {
                if (done.get()) { activity.finish(); return; }
                sheet = activity;
                CharSequence[] labels = offers.choices.stream().map(c -> c.label).toArray(CharSequence[]::new);
                AlertDialog dialog = new AlertDialog.Builder(activity)
                        .setTitle("Choose a Google credential")
                        .setItems(labels, (d, n) -> select(link, offers, offers.choices.get(n)))
                        .setNegativeButton("Cancel", (d, n) -> error(GetCredentialException.TYPE_USER_CANCELED))
                        .setOnCancelListener(d -> error(GetCredentialException.TYPE_USER_CANCELED)).create();
                dialog.show();
                stage("chooser displayed");
            });
            Chooser.watch();
            if (Activities.sheet(Hidden.self(), null, null, -1, key) < 0) {
                Chooser.sheets.remove(key);
                error(GetCredentialException.TYPE_UNKNOWN);
            }
        }
        void select(Link link, Offers offers, Choice choice) {
            if (done.get() || selecting || sheet == null) return;
            if (choice.option < -1 || choice.option >= options.size()) { error(GetCredentialException.TYPE_UNKNOWN); return; }
            selecting = true;
            stage("chooser selection received");
            Activity activity = sheet;
            IBinder source = (IBinder) Hidden.run(activity, "getActivityToken");
            Thread worker = new Thread(() -> {
                try {
                    int how = Activities.credentialPending(link, source, out -> {
                        out.writeString(offers.session);
                        out.writeInt(choice.index);
                        out.writeTypedObject(choice.option < 0 ? null : options.get(choice.option), 0);
                    }, this::result);
                    if (how < 0) { stage("selection failed: provider activity not started"); error(GetCredentialException.TYPE_UNKNOWN); }
                } catch (RuntimeException | LinkageError | AssertionError e) {
                    error(GetCredentialException.TYPE_UNKNOWN);
                }
            }, "apkbox-credential-selection");
            worker.setDaemon(true);
            worker.start();
        }
        void result(int code, Intent result) {
            if (done.get()) return;
            if (code != Activity.RESULT_OK || result == null) { stage("provider activity returned without a result"); error(GetCredentialException.TYPE_USER_CANCELED); return; }
            GetCredentialResponse response = result.getParcelableExtra(CredentialProviderService.EXTRA_GET_CREDENTIAL_RESPONSE, GetCredentialResponse.class);
            if (response != null && response.getCredential() != null && options.stream().anyMatch(o -> o.getType().equals(response.getCredential().getType()))) {
                if (done.compareAndSet(false, true)) {
                    finish();
                    stage(CredentialDiagnostics.describe(response.getCredential(), options));
                    Hidden.run(callback, "onResponse", response);
                    stage("provider credential delivered to requesting application");
                }
                return;
            }
            // An authentication action unlocks the provider; ask it for the newly available entries.
            if (result.hasExtra(CredentialProviderService.EXTRA_BEGIN_GET_CREDENTIAL_RESPONSE) && ++authenticationRounds <= 3) {
                stage("provider authentication completed: querying credentials again");
                finish();
                sheet = null;
                selecting = false;
                start();
                return;
            }
            GetCredentialException exception = result.getSerializableExtra(CredentialProviderService.EXTRA_GET_CREDENTIAL_EXCEPTION, GetCredentialException.class);
            stage("provider activity returned no usable credential");
            error(exception == null ? GetCredentialException.TYPE_NO_CREDENTIAL : exception.getType());
        }
        void finish() {
            Activity activity = sheet;
            if (activity != null) activity.runOnUiThread(activity::finish);
        }
        void error(String type) {
            if (!done.compareAndSet(false, true)) return;
            finish();
            Hidden.run(callback, "onError", type, "Google credential request did not complete");
        }
    }

    // Provider side: the remote link, not the parcel, supplies the caller's identity.
    private static CallingAppInfo identity(Link caller) {
        if (!caller.peer.equals(Bridge.bus.appOf(caller.uid))) throw new SecurityException("unknown credential caller");
        PackageInfo info = Apps.info(caller.peer, PackageManager.GET_SIGNING_CERTIFICATES);
        if (info == null || !caller.peer.equals(info.packageName) || info.signingInfo == null || info.signingInfo.getApkContentsSigners().length == 0)
            throw new SecurityException("credential caller is not signed");
        return new CallingAppInfo(caller.peer, info.signingInfo);
    }

    private static boolean localProvider() {
        if (!GMS.equals(Hidden.self()) || !trusted()) return false;
        List<android.content.pm.ResolveInfo> services = Desk.app().getPackageManager().queryIntentServices(
                new Intent(ACTION).setPackage(GMS), PackageManager.GET_META_DATA);
        for (android.content.pm.ResolveInfo resolved : services) {
            ServiceInfo service = resolved.serviceInfo;
            if (service == null || !PROVIDER.equals(new ComponentName(service.packageName, service.name)) || !service.enabled || !service.exported
                    || !PERMISSION.equals(service.permission)) continue;
            try (XmlResourceParser xml = service.loadXmlMetaData(Desk.app().getPackageManager(), "android.credentials.provider")) {
                if (xml == null) return false;
                for (int event = xml.next(); event != XmlPullParser.END_DOCUMENT; event = xml.next())
                    if (event == XmlPullParser.START_TAG && "capability".equals(xml.getName()) && GOOGLE_ID.equals(xml.getAttributeValue(null, "name"))) return true;
            } catch (Exception e) { return false; }
        }
        return false;
    }

    private static BeginGetCredentialResponse begin(BeginGetCredentialRequest request) throws Exception {
        CompletableFuture<IBinder> bound = new CompletableFuture<>();
        ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) { bound.complete(binder); }
            @Override public void onServiceDisconnected(ComponentName name) { bound.complete(null); }
            @Override public void onNullBinding(ComponentName name) { bound.complete(null); }
        };
        Context context = Desk.app();
        if (!context.bindService(new Intent(CredentialProviderService.SERVICE_INTERFACE).setComponent(PROVIDER), connection, Context.BIND_AUTO_CREATE)) return null;
        try {
            IBinder binder = bound.get(15, TimeUnit.SECONDS);
            if (binder == null) return null;
            Object service = Pending.stub("android.service.credentials.ICredentialProviderService", binder);
            CompletableFuture<BeginGetCredentialResponse> response = new CompletableFuture<>();
            java.util.concurrent.atomic.AtomicReference<ICancellationSignal> cancel = new java.util.concurrent.atomic.AtomicReference<>();
            Hidden.run(service, "onBeginGetCredential", request, new IBeginGetCredentialCallback.Stub() {
                @Override public void onSuccess(BeginGetCredentialResponse result) { response.complete(result); }
                @Override public void onFailure(String type, CharSequence message) { response.complete(null); }
                @Override public void onCancellable(ICancellationSignal signal) { cancel.set(signal); }
            });
            try { return response.get(15, TimeUnit.SECONDS); }
            finally { if (!response.isDone() && cancel.get() != null) cancel.get().cancel(); }
        } finally { context.unbindService(connection); }
    }

    private static final class Entry {
        final int option;
        final PendingIntent pending;
        final String label;
        Entry(int option, PendingIntent pending, String label) { this.option = option; this.pending = pending; this.label = label; }
    }
    private static final class Session {
        final Link caller;
        final CallingAppInfo identity;
        final BeginGetCredentialRequest query;
        final List<Entry> entries = new ArrayList<>();
        final long deadline = android.os.SystemClock.elapsedRealtime() + LIFETIME;
        Session(Link caller, CallingAppInfo identity, BeginGetCredentialRequest query) { this.caller = caller; this.identity = identity; this.query = query; }
    }
    private static void entry(Session session, Slice slice, int option) {
        PendingIntent pending = action(slice, 0);
        if (pending == null || pending.isImmutable() || !GMS.equals(pending.getCreatorPackage())) return;
        String label = title(slice, 0);
        if (label == null || label.isBlank()) label = option < 0 ? "Sign in to Google" : "Continue with Google";
        if (session.entries.size() < 100) session.entries.add(new Entry(option, pending, label));
    }
    private static PendingIntent action(Slice slice, int depth) {
        if (slice == null || depth > 8) return null;
        for (SliceItem item : slice.getItems()) {
            if ("action".equals(item.getFormat())) return item.getAction();
            if ("slice".equals(item.getFormat())) { PendingIntent found = action(item.getSlice(), depth + 1); if (found != null) return found; }
        }
        return null;
    }
    private static String title(Slice slice, int depth) {
        if (slice == null || depth > 8) return null;
        for (SliceItem item : slice.getItems()) {
            if ("text".equals(item.getFormat()) && (item.getHints().contains("title") || item.getHints().contains("androidx.credentials.provider.credentialEntry.SLICE_HINT_USER_NAME") || item.getHints().contains("androidx.credentials.provider.authenticationAction.SLICE_HINT_TITLE")) && item.getText() != null) return item.getText().toString();
            if ("slice".equals(item.getFormat()) || "action".equals(item.getFormat())) { String found = title(item.getSlice(), depth + 1); if (found != null) return found; }
        }
        return null;
    }

    static void query(Link caller, Parcel data, Parcel reply) {
        Session session = null;
        try {
            if (!localProvider()) throw new SecurityException("no trusted credential provider");
            CallingAppInfo identity = identity(caller);
            boolean always = data.readInt() != 0;
            int count = data.readInt();
            if (count <= 0 || count > 64) throw new IllegalArgumentException("invalid credential options");
            BeginGetCredentialRequest.Builder builder = new BeginGetCredentialRequest.Builder();
            if (always) builder.setCallingAppInfo(identity);
            for (int i = 0; i < count; i++) {
                String type = data.readString();
                Bundle candidate = data.readBundle();
                if (!GOOGLE_ID.equals(type) || candidate == null || candidate.hasFileDescriptors()) throw new SecurityException("invalid credential type");
                builder.addBeginGetCredentialOption(new BeginGetCredentialOption(Integer.toString(i), type, candidate));
            }
            BeginGetCredentialRequest request = builder.build();
            BeginGetCredentialResponse response = begin(request);
            if (response != null) {
                session = new Session(caller, identity, request);
                for (CredentialEntry entry : response.getCredentialEntries()) {
                    String id = entry.getBeginGetCredentialOptionId();
                    if (id == null) continue;
                    int index;
                    try { index = Integer.parseInt(id); } catch (NumberFormatException invalid) { continue; }
                    if (index >= 0 && index < count && GOOGLE_ID.equals(entry.getType())) entry(session, entry.getSlice(), index);
                }
                for (android.service.credentials.Action auth : response.getAuthenticationActions()) entry(session, auth.getSlice(), -1);
            }
        } catch (Exception | LinkageError | AssertionError e) {
            stage("provider query failed: " + e.getClass().getSimpleName());
            session = null;
        }
        sessions.entrySet().removeIf(e -> e.getValue().deadline < android.os.SystemClock.elapsedRealtime() || !e.getValue().caller.alive());
        reply.writeNoException();
        if (session == null || session.entries.isEmpty() || sessions.size() >= 64) {
            reply.writeString(null);
            reply.writeInt(0);
            return;
        }
        String id = UUID.randomUUID().toString();
        sessions.put(id, session);
        reply.writeString(id);
        reply.writeInt(session.entries.size());
        for (int i = 0; i < session.entries.size(); i++) {
            reply.writeInt(i);
            reply.writeInt(session.entries.get(i).option);
            reply.writeString(session.entries.get(i).label);
        }
    }

    static int select(Link caller, Parcel data) {
        ComponentName asking = data.readTypedObject(ComponentName.CREATOR);
        IBinder result = data.readStrongBinder();
        int task = data.readInt();
        String id = data.readString();
        int choice = data.readInt();
        Session session = id == null ? null : sessions.get(id);
        if (session == null || session.caller != caller || session.deadline < android.os.SystemClock.elapsedRealtime()
                || choice < 0 || choice >= session.entries.size() || !sessions.remove(id, session)) return Pending.CANCELED;
        CredentialOption option = data.readTypedObject(CredentialOption.CREATOR);
        Entry entry = session.entries.get(choice);
        Intent fill = new Intent();
        if (entry.option < 0) {
            if (option != null) return Pending.CANCELED;
            fill.putExtra(CredentialProviderService.EXTRA_BEGIN_GET_CREDENTIAL_REQUEST, session.query);
        } else {
            if (option == null || !eligible(option) || option.getCredentialRetrievalData().hasFileDescriptors()) return Pending.CANCELED;
            fill.putExtra(CredentialProviderService.EXTRA_GET_CREDENTIAL_REQUEST,
                    new android.service.credentials.GetCredentialRequest(identity(caller), java.util.Collections.singletonList(option)));
        }
        return Pending.sendCredential(entry.pending, fill, caller, asking, result, task, option);
    }
}
