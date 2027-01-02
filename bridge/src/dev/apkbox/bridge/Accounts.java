package dev.apkbox.bridge;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.accounts.AuthenticatorDescription;
import android.accounts.IAccountAuthenticatorResponse;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.res.XmlResourceParser;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.xmlpull.v1.XmlPullParser;

/** AccountManager for authenticators, with explicit account visibility and private secrets.
 *  Passwords, cached tokens and user data stay with the owner. The signed microG companion
 *  may request a scoped Play token from the authenticator, subject to its approval. */
final class Accounts {
    private static final String GMS = "com.google.android.gms", GOOGLE = "com.google";
    private static final String AUTH = "android.accounts.AccountAuthenticator";
    private static final String NS = "http://schemas.android.com/apk/res/android";
    private static final Account[] EMPTY = new Account[0];
    private static volatile AccountStore store;

    static void install() { Hooks.service("account", "android.accounts.IAccountManager", Accounts::handle); }

    private static boolean googleTrusted() {
        PackageInfo info = Apps.info(GMS, PackageManager.GET_SIGNING_CERTIFICATES);
        return info != null && MicroG.wants(info);
    }

    private static final class Authenticator {
        final ComponentName service;
        final AuthenticatorDescription description;
        Authenticator(ComponentName service, AuthenticatorDescription description) { this.service = service; this.description = description; }
    }

    private static Map<String, Authenticator> authenticators() {
        Map<String, Authenticator> result = new LinkedHashMap<>();
        Context context = Hidden.app();
        if (context == null || Hidden.self() == null) return result;
        PackageManager pm = context.getPackageManager();
        for (ResolveInfo resolved : pm.queryIntentServices(new Intent(AUTH).setPackage(Hidden.self()), PackageManager.GET_META_DATA)) {
            ServiceInfo service = resolved.serviceInfo;
            if (service == null || !Hidden.self().equals(service.packageName) || !service.enabled) continue;
            try (XmlResourceParser xml = service.loadXmlMetaData(pm, AUTH)) {
                if (xml == null) continue;
                int event;
                do { event = xml.next(); } while (event != XmlPullParser.START_TAG && event != XmlPullParser.END_DOCUMENT);
                if (event != XmlPullParser.START_TAG || !"account-authenticator".equals(xml.getName())) continue;
                int resource = xml.getAttributeResourceValue(NS, "accountType", 0);
                String type = resource == 0 ? xml.getAttributeValue(NS, "accountType") : context.getString(resource);
                if (type == null || type.isBlank() || GOOGLE.equals(type) && (!GMS.equals(Hidden.self()) || !googleTrusted())) continue;
                AuthenticatorDescription description = new AuthenticatorDescription(type, service.packageName,
                        xml.getAttributeResourceValue(NS, "label", 0), xml.getAttributeResourceValue(NS, "icon", 0),
                        xml.getAttributeResourceValue(NS, "smallIcon", 0), xml.getAttributeResourceValue(NS, "accountPreferences", 0),
                        xml.getAttributeBooleanValue(NS, "customTokens", false));
                result.putIfAbsent(type, new Authenticator(new ComponentName(service.packageName, service.name), description));
            } catch (Exception ignored) { /* An invalid declaration owns no account type. */ }
        }
        return result;
    }

    private static Authenticator own(String type) {
        Authenticator auth = authenticators().get(type);
        if (auth == null) throw new SecurityException("caller does not own account type");
        return auth;
    }

    private static AccountStore database() {
        AccountStore db = store;
        if (db != null) return db;
        synchronized (Accounts.class) {
            if (store == null) {
                try { store = new AccountStore(Hidden.app()); }
                catch (Exception e) { throw new IllegalStateException("account storage unavailable: " + e.getClass().getSimpleName() + " (" + e.getMessage() + ")"); }
            }
            return store;
        }
    }

    private static AccountStore owner(Account account) {
        if (account == null) throw new IllegalArgumentException("missing account");
        own(account.type);
        return database();
    }

    private static void caller(String name) {
        if (!Hidden.self().equals(name)) throw new SecurityException("invalid account caller");
    }

    private static boolean paired(String app) {
        if (!CompanionAccess.STORE.equals(app) || !GMS.equals(Hidden.self())) return false;
        PackageInfo info = Apps.info(app, PackageManager.GET_SIGNING_CERTIFICATES);
        return CompanionAccess.paired(Hidden.self(), app, googleTrusted(),
                info != null && app.equals(info.packageName) && MicroG.wants(info));
    }

    private static int visibility(Account account, String app, boolean companion) {
        int value = database().declaredVisibility(account, app);
        if (value != AccountManager.VISIBILITY_UNDEFINED) return value;
        return CompanionAccess.visible(account.type, companion, value)
                ? AccountManager.VISIBILITY_VISIBLE : AccountManager.VISIBILITY_NOT_VISIBLE;
    }

    private static Account[] visibleAccounts(String type, String app) {
        boolean companion = paired(app);
        List<Account> result = new ArrayList<>();
        for (Account account : database().list(type)) {
            int value = visibility(account, app, companion);
            if (value == AccountManager.VISIBILITY_VISIBLE || value == AccountManager.VISIBILITY_USER_MANAGED_VISIBLE)
                result.add(account);
        }
        return result.toArray(EMPTY);
    }

    private static Account[] accounts(String type, String app) {
        List<Account> result = new ArrayList<>();
        Map<String, Authenticator> own = authenticators();
        if (!own.isEmpty()) {
            if (Hidden.self().equals(app)) {
                for (Account a : database().list(type)) if (own.containsKey(a.type)) result.add(a);
            } else {
                for (Account a : visibleAccounts(type, app)) if (own.containsKey(a.type)) result.add(a);
            }
        }
        if (Hidden.self().equals(app) && !GMS.equals(app) && (type == null || GOOGLE.equals(type))
                && Bridge.bus != null && Apps.get(GMS) != null && googleTrusted()) {
            // The provider alone determines visibility. This returns names, never account secrets.
            try {
                Link link = Bridge.bus.to(GMS);
                if (link != null) result.addAll(Arrays.asList(Hooks.ask(link, Desk.ACCOUNT_LIST, p -> p.writeString(type), p -> p.createTypedArray(Account.CREATOR))));
            } catch (Exception ignored) { /* Not running, or no access. */ }
        }
        return result.toArray(EMPTY);
    }

    static void list(Link caller, Parcel data, Parcel reply) {
        String type = data.readString();
        if (!GMS.equals(Hidden.self()) || !googleTrusted() || !caller.peer.equals(Bridge.bus.appOf(caller.uid)))
            throw new SecurityException("invalid account list request");
        boolean store = CompanionAccess.STORE.equals(caller.peer);
        if (store && (!Bridge.bus.isMainPeer(caller) || !paired(caller.peer))) {
            android.util.Log.w("apkbox-account", "companion identity unavailable");
            throw new SecurityException("unverified companion");
        }
        Account[] visible = type == null || GOOGLE.equals(type) ? visibleAccounts(GOOGLE, caller.peer) : EMPTY;
        if (store) android.util.Log.i("apkbox-account", visible.length == 0 ? "no visible account" : "companion account available");
        reply.writeNoException();
        reply.writeTypedArray(visible, 0);
    }

    private static Object done(Object callback, Bundle data) {
        Hidden.run(callback, "onResult", data);
        return Bars.DONE;
    }

    private static Object error(Object callback, int code) {
        Hidden.run(callback, "onError", code, "Account operation did not complete");
        return Bars.DONE;
    }

    private static Bundle value(String key, boolean value) { Bundle data = new Bundle(); data.putBoolean(key, value); return data; }
    private static Bundle account(Account account) {
        Bundle data = new Bundle();
        data.putString(AccountManager.KEY_ACCOUNT_NAME, account.name);
        data.putString(AccountManager.KEY_ACCOUNT_TYPE, account.type);
        return data;
    }

    private static void changed() {
        try { Hidden.run(AccountManager.class, "invalidateLocalAccountsDataCaches"); Hidden.run(AccountManager.class, "invalidateLocalAccountUserDataCaches"); }
        catch (RuntimeException | AssertionError ignored) {}
        try { Hidden.app().sendBroadcast(new Intent(AccountManager.LOGIN_ACCOUNTS_CHANGED_ACTION).setPackage(Hidden.self())); }
        catch (RuntimeException ignored) {}
    }

    private static Object handle(Method method, Object[] a) {
        String name = method.getName();
        switch (name) {
            case "getAuthenticatorTypes":
                if ((Integer) a[0] != 0) return new AuthenticatorDescription[0];
                return authenticators().values().stream().map(it -> it.description).toArray(AuthenticatorDescription[]::new);
            case "getAccountsAsUser":
                caller((String) a[2]); return (Integer) a[1] == 0 ? accounts((String) a[0], Hidden.self()) : EMPTY;
            case "getAccountsByTypeForPackage":
                caller((String) a[2]); return accounts((String) a[0], (String) a[1]);
            case "getAccountsForPackage":
                caller((String) a[2]); return accounts(null, (String) a[0]);
            case "registerAccountListener": case "unregisterAccountListener":
                // AccountManager installs its receiver in the caller's own context. These
                // bridge methods keep no remote subscriptions and grant no account access.
                // The embedded IME uses a separate package context inside this process;
                // rejecting this no-op prevents the keyboard's account module loading.
                // All account enumeration and secret access retain their own checks.
                return Bars.DONE;
            case "getPassword": return owner((Account) a[0]).password((Account) a[0]);
            case "getUserData": return owner((Account) a[0]).get((Account) a[0], "data", (String) a[1]);
            case "peekAuthToken": return owner((Account) a[0]).get((Account) a[0], "token", (String) a[1]);
            case "setPassword": case "clearPassword":
                owner((Account) a[0]).password((Account) a[0], a.length > 1 ? (String) a[1] : null); changed(); return Bars.DONE;
            case "setUserData":
                owner((Account) a[0]).set((Account) a[0], "data", (String) a[1], (String) a[2]); changed(); return Bars.DONE;
            case "setAuthToken":
                owner((Account) a[0]).set((Account) a[0], "token", (String) a[1], (String) a[2]); return Bars.DONE;
            case "invalidateAuthToken":
                own((String) a[0]); database().invalidate((String) a[0], (String) a[1]); return Bars.DONE;
            case "addAccountExplicitly": case "addAccountExplicitlyWithVisibility": {
                caller((String) a[a.length - 1]);
                boolean added = owner((Account) a[0]).add((Account) a[0], (String) a[1], (Bundle) a[2],
                        a.length == 5 ? (Map<?, ?>) a[3] : null);
                if (added) changed();
                return added;
            }
            case "removeAccountExplicitly": {
                boolean removed = owner((Account) a[0]).remove((Account) a[0]);
                if (removed) changed();
                return removed;
            }
            case "accountAuthenticated": case "someUserHasAccount":
                return owner((Account) a[0]).has((Account) a[0]);
            case "getPreviousName": return owner((Account) a[0]).previous((Account) a[0]);
            case "renameAccount": {
                Account original = (Account) a[1];
                if (!owner(original).rename(original, (String) a[2])) return error(a[0], AccountManager.ERROR_CODE_BAD_ARGUMENTS);
                changed();
                return done(a[0], account(new Account((String) a[2], original.type)));
            }
            case "setAccountVisibility": {
                boolean changed = owner((Account) a[0]).visibility((Account) a[0], (String) a[1], (Integer) a[2]);
                if (changed) changed();
                return changed;
            }
            case "getAccountVisibility": {
                Account account = (Account) a[0];
                if (authenticators().containsKey(account.type))
                    return Hidden.self().equals(a[1]) ? AccountManager.VISIBILITY_VISIBLE : visibility(account, (String) a[1], database().has(account) && paired((String) a[1]));
                return AccountManager.VISIBILITY_NOT_VISIBLE;
            }
            case "getPackagesAndVisibilityForAccount": return owner((Account) a[0]).visibility((Account) a[0]);
            case "getAccountsAndVisibilityForPackage": {
                Map<Account, Integer> visible = new LinkedHashMap<>();
                String app = (String) a[0];
                for (Account account : accounts((String) a[1], app)) visible.put(account, AccountManager.VISIBILITY_VISIBLE);
                return visible;
            }
            case "hasAccountAccess":
                return Arrays.asList(accounts(((Account) a[0]).type, (String) a[1])).contains(a[0]);
            case "getAccountsByFeatures": case "getAccountByTypeAndFeatures": {
                caller((String) a[3]);
                String[] features = (String[]) a[2];
                Account[] matches = features == null || features.length == 0 ? accounts((String) a[1], Hidden.self()) : EMPTY;
                if ("getAccountByTypeAndFeatures".equals(name)) {
                    // The authenticator may only select automatically if there is exactly one visible account.
                    return done(a[0], matches.length == 1 ? account(matches[0]) : new Bundle());
                }
                Bundle data = new Bundle();
                data.putParcelableArray(AccountManager.KEY_ACCOUNTS, matches);
                return done(a[0], data);
            }
            case "hasFeatures":
                caller((String) a[4]);
                if ((Integer) a[3] != 0 || !authenticators().containsKey(((Account) a[1]).type)) return done(a[0], value(AccountManager.KEY_BOOLEAN_RESULT, false));
                return authenticate(a[0], ((Account) a[1]).type, "hasFeatures", a[1], a[2]);
            case "addAccount": case "addAccountAsUser":
                if (a.length == 7 && (Integer) a[6] != 0) return error(a[0], AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION);
                return authenticate(a[0], (String) a[1], "addAccount", a[1], a[2], a[3], options((Bundle) a[5]));
            case "getAuthToken":
                if (CompanionAccess.STORE.equals(Hidden.self()) && GOOGLE.equals(((Account) a[1]).type))
                    return requestPlayToken(a[0], (Account) a[1], (String) a[2]);
                return authenticate(a[0], ((Account) a[1]).type, "getAuthToken", a[1], a[2], options((Bundle) a[5]));
            case "updateCredentials":
                return authenticate(a[0], ((Account) a[1]).type, "updateCredentials", a[1], a[2], options((Bundle) a[4]));
            case "confirmCredentialsAsUser":
                return (Integer) a[4] != 0 ? error(a[0], AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION)
                        : authenticate(a[0], ((Account) a[1]).type, "confirmCredentials", a[1], options((Bundle) a[2]));
            case "getAuthTokenLabel":
                return authenticate(a[0], (String) a[1], "getAuthTokenLabel", a[2]);
            case "editProperties":
                return authenticate(a[0], (String) a[1], "editProperties", a[1]);
            case "removeAccountAsUser": {
                if ((Integer) a[3] != 0) return error(a[0], AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION);
                // Removing an account through the asynchronous API requires the authenticator's approval.
                return error(a[0], AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION);
            }
            case "startAddAccountSession": case "startUpdateCredentialsSession": case "finishSessionAsUser": case "copyAccountToUser": case "isCredentialsUpdateSuggested":
                return error(a[0], AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION);
            default: return null;
        }
    }

    // Only send the account identity and a callback. Never forward arbitrary options
    // or use an app-provided package name, UID or OAuth scope on the provider side.
    private static Object requestPlayToken(Object callback, Account account, String scope) {
        if (!CompanionAccess.PLAY.equals(scope) || Bridge.bus == null || !googleTrusted())
            return error(callback, AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION);
        try {
            Link provider = Bridge.bus.to(GMS);
            if (!Bridge.bus.isMainPeer(provider)) return error(callback, AccountManager.ERROR_CODE_REMOTE_EXCEPTION);
            Hooks.ask(provider, Desk.ACCOUNT_PLAY_TOKEN, out -> {
                out.writeString(account.name);
                out.writeStrongBinder(((android.os.IInterface) callback).asBinder());
            }, in -> null);
            return Bars.DONE;
        } catch (Exception | LinkageError | AssertionError e) {
            return error(callback, AccountManager.ERROR_CODE_REMOTE_EXCEPTION);
        }
    }

    static void playToken(Link caller, Parcel data, Parcel reply) {
        if (!paired(caller.peer) || !Bridge.bus.isMainPeer(caller))
            throw new SecurityException("unverified companion");
        Account requested = new Account(data.readString(), GOOGLE);
        IBinder binder = data.readStrongBinder();
        if (!(binder instanceof Remote) || ((Remote) binder).link != caller || data.dataAvail() != 0)
            throw new SecurityException("invalid account response");
        Object response = Pending.stub("android.accounts.IAccountManagerResponse", binder);
        PlayResponse target = new PlayResponse(caller, requested, response);
        if (!target.allowed()) {
            error(response, AccountManager.ERROR_CODE_BAD_ARGUMENTS);
        } else {
            Bundle options = new Bundle();
            options.putString(AccountManager.KEY_ANDROID_PACKAGE_NAME, caller.peer);
            options.putInt("callerUid", caller.uid);
            options.putInt("callerPid", caller.pid);
            authenticate(target, GOOGLE, "getAuthToken", requested, CompanionAccess.PLAY, options);
        }
        reply.writeNoException();
    }

    /** Limit the result to the requested account and token. Never export a pending
     * intent, cached secrets or unrelated authenticator extras over the app bus. */
    private static final class PlayResponse {
        final Link caller;
        final Account requested;
        final Object callback;
        PlayResponse(Link caller, Account requested, Object callback) {
            this.caller = caller;
            this.requested = requested;
            this.callback = callback;
        }
        boolean allowed() {
            return CompanionAccess.tokenAllowed(requested.type, CompanionAccess.PLAY, paired(caller.peer),
                    database().declaredVisibility(requested, caller.peer), database().has(requested));
        }
        void onError(int code, String ignored) {
            android.util.Log.w("apkbox-account", "authenticator declined Play request: " + code);
            error(callback, code);
        }
        void onResult(Bundle result) {
            String token = result.getString(AccountManager.KEY_AUTHTOKEN);
            if (token == null || token.isEmpty() || !requested.name.equals(result.getString(AccountManager.KEY_ACCOUNT_NAME))
                    || !GOOGLE.equals(result.getString(AccountManager.KEY_ACCOUNT_TYPE))
                    || !allowed() || !Bridge.bus.isMainPeer(caller)) {
                error(callback, AccountManager.ERROR_CODE_INVALID_RESPONSE);
                return;
            }
            Bundle answer = account(requested);
            answer.putString(AccountManager.KEY_AUTHTOKEN, token);
            done(callback, answer);
            android.util.Log.i("apkbox-account", "Play result delivered to companion");
        }
    }

    private static Bundle options(Bundle supplied) {
        Bundle data = supplied == null ? new Bundle() : new Bundle(supplied);
        data.putString(AccountManager.KEY_ANDROID_PACKAGE_NAME, Hidden.self());
        data.putInt("callerUid", Process.myUid());
        data.putInt("callerPid", Process.myPid());
        return data;
    }

    /** System account service -> this app's own declared authenticator. No app receives
     *  ACCOUNT_MANAGER permission: the system identity is used only for the verified call. */
    private static Object authenticate(Object callback, String type, String method, Object... args) {
        Authenticator auth = authenticators().get(type);
        if (auth == null) return error(callback, AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION);
        Thread worker = new Thread(() -> {
            Context context = Hidden.app();
            CompletableFuture<IBinder> connected = new CompletableFuture<>();
            CompletableFuture<Void> finished = new CompletableFuture<>();
            ServiceConnection connection = new ServiceConnection() {
                @Override public void onServiceConnected(ComponentName name, IBinder binder) { connected.complete(binder); }
                @Override public void onServiceDisconnected(ComponentName name) { connected.complete(null); }
                @Override public void onNullBinding(ComponentName name) { connected.complete(null); }
            };
            boolean bound = false;
            try {
                bound = context.bindService(new Intent(AUTH).setComponent(auth.service), connection, Context.BIND_AUTO_CREATE);
                if (!bound) throw new IllegalStateException();
                IBinder binder = connected.get(15, TimeUnit.SECONDS);
                if (binder == null) throw new IllegalStateException();
                Object target = Pending.stub("android.accounts.IAccountAuthenticator", binder);
                Object[] parameters = new Object[args.length + 1];
                System.arraycopy(args, 0, parameters, 1, args.length);
                parameters[0] = new IAccountAuthenticatorResponse.Stub() {
                    @Override public void onResult(Bundle data) {
                        long identity = Binder.clearCallingIdentity();
                        try {
                            if (data == null) { onError(AccountManager.ERROR_CODE_INVALID_RESPONSE, "empty result"); return; }
                            Intent launch = data.getParcelable(AccountManager.KEY_INTENT, Intent.class);
                            if (launch != null && callback instanceof PlayResponse) {
                                onError(AccountManager.ERROR_CODE_CANCELED, "interactive authentication required");
                                return;
                            }
                            if (launch != null) {
                                if (launch.getComponent() == null) launch.setPackage(Hidden.self());
                                ComponentName resolved = launch.resolveActivity(context.getPackageManager());
                                if (resolved == null || !Hidden.self().equals(resolved.getPackageName())) {
                                    onError(AccountManager.ERROR_CODE_INVALID_RESPONSE, "invalid authenticator activity"); return;
                                }
                                launch.setComponent(resolved);
                            }
                            if (finished.isDone()) return;
                            done(callback, data);
                            if (launch == null) finished.complete(null);
                        } finally { Binder.restoreCallingIdentity(identity); }
                    }
                    @Override public void onRequestContinued() {}
                    @Override public void onError(int code, String message) {
                        long identity = Binder.clearCallingIdentity();
                        try { if (finished.complete(null)) error(callback, code); }
                        finally { Binder.restoreCallingIdentity(identity); }
                    }
                };
                long identity = Binder.clearCallingIdentity();
                try {
                    Binder.restoreCallingIdentity(((long) Process.SYSTEM_UID << 32) | (Process.myPid() & 0xffffffffL));
                    Hidden.run(target, method, parameters);
                } finally { Binder.restoreCallingIdentity(identity); }
                finished.get(10, TimeUnit.MINUTES);
            } catch (Exception | LinkageError | AssertionError e) {
                if (finished.complete(null)) error(callback, AccountManager.ERROR_CODE_REMOTE_EXCEPTION);
            } finally { if (bound) context.unbindService(connection); }
        }, "apkbox-account-authenticator");
        worker.setDaemon(true);
        worker.start();
        return Bars.DONE;
    }
}
