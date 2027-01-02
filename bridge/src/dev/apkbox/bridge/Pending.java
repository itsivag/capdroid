package dev.apkbox.bridge;

import android.app.PendingIntent;
import android.content.Intent;
import android.content.ComponentName;
import android.credentials.CredentialOption;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

/**
 * Pending intents, which one app makes and another may send. apksim sends its own to this app only; this looks at what
 * is in them first, and passes on those that belong to another app.
 */
final class Pending {
    static final int CANCELED = -96, BROADCAST = 1, ACTIVITY = 2, SERVICE = 4, FOREGROUND = 5;
    private static final Object all = Hidden.run(Hidden.type("com.droidsim.am.PendingIntents"), "get");

    private static Object record(Object sender) { return Hidden.run(all.getClass(), "record", sender); }

    static boolean remote(Object sender) { return sender != null && ((IInterface) sender).asBinder() instanceof Remote; }

    /** As ActivityManager.sendIntentSender, with an activity that gets the result, if one waits for it. */
    static int send(Object sender, int code, Intent fill, String type, Object finished, IBinder source, String who, int request, int mask, int flags, Bundle options) {
        if (remote(sender)) {
            Remote remote = (Remote) ((IInterface) sender).asBinder();
            if (source != null && request >= 0) return Activities.remotePending(remote, code, fill, type, source, who, request, mask, flags);
            return sendRemote(remote, code, fill, type, finished);
        }
        return sendLocal(sender, code, fill, type, finished, source, who, request, mask, flags, options, null, null, null, 0, null);
    }

    private static int sendLocal(Object sender, int code, Intent fill, String type, Object finished, IBinder source, String who, int request, int mask, int flags, Bundle options,
                                 Link resultCaller, ComponentName asking, IBinder result, int task, CredentialOption selected) {
        Object record = record(sender), key = record == null ? null : Hidden.get(record.getClass(), "key", record);
        Intent own = key == null ? null : (Intent) Hidden.get(key.getClass(), "requestIntent", key);
        int kind = key == null ? 0 : (Integer) Hidden.get(key.getClass(), "type", key), made = key == null ? 0 : (Integer) Hidden.get(key.getClass(), "flags", key);
        if (own == null || (Boolean) Hidden.get(record.getClass(), "canceled", record)) return resultCaller != null ? CANCELED : apksim(sender, code, fill, type, finished, source, who, request, mask, flags, options);
        Intent intent = new Intent(own);
        String resolved = (String) Hidden.get(key.getClass(), "requestResolvedType", key);
        if ((made & PendingIntent.FLAG_IMMUTABLE) == 0) {
            if (fill != null && (intent.fillIn(fill, made) & Intent.FILL_IN_DATA) != 0) resolved = type;
            mask &= ~(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
            intent.setFlags(intent.getFlags() & ~mask | flags & mask);
        }
        Intent[] intents = (Intent[]) Hidden.get(key.getClass(), "allIntents", key);
        if (resultCaller != null) {
            if (kind != ACTIVITY || intents == null || intents.length != 1) return CANCELED;
            synchronized (all) {
                if ((Boolean) Hidden.get(record.getClass(), "canceled", record)) return CANCELED;
                if ((made & PendingIntent.FLAG_ONE_SHOT) != 0) Hidden.run(all, "cancel", sender);
            }
            // Only the broker can pass a selected option. Change the launch copy
            // after fillIn, which otherwise keeps the creator's cached extras.
            if (selected != null && intent.getComponent() != null) {
                ComponentName target = intent.getComponent();
                GoogleIdLaunch.apply(target.getPackageName(), target.getClassName(), resultCaller.peer,
                        selected.getCredentialRetrievalData()::getString, selected.getCandidateQueryData()::getString,
                        intent::putExtra);
            }
            return Activities.openPending(resultCaller, intent, resolved, asking, result, task);
        }
        if (!leaves(kind, intent, resolved) && (intents == null || intents.length == 1 || kind != ACTIVITY)) return apksim(sender, code, fill, type, finished, source, who, request, mask, flags, options);
        if ((made & PendingIntent.FLAG_ONE_SHOT) != 0) Hidden.run(all, "cancel", sender);
        String from = Hidden.self();
        switch (kind) {
            case ACTIVITY:
                String[] types = (String[]) Hidden.get(key.getClass(), "allResolvedTypes", key);
                if (source == null) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                int how;
                if (intents.length > 1) {
                    intents = intents.clone();
                    intents[0] = new Intent(intents[0]).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    intents[intents.length - 1] = intent;
                    how = Activities.start(from, intents, types, null, null);
                } else how = Activities.start(from, intent, resolved, source, who, source == null ? -1 : request, null);
                if (how < 0) return how;
                break;
            case BROADCAST:
                Broadcasts.send(intent, resolved, finished, code, null, null, null, finished != null, false);
                return 0;   // the broadcast says itself when it has finished
            default:
                Hooks.startService(intent, kind == FOREGROUND);
        }
        if (finished != null) Hidden.run(finished, "performReceive", intent, 0, null, null, false, false, 0);
        return 0;
    }

    private static boolean leaves(int kind, Intent intent, String type) {
        switch (kind) {
            case ACTIVITY: return true;    // Activities decides, and passes on to apksim what is for this app
            case BROADCAST: return Broadcasts.leaves(intent);
            case SERVICE:
            case FOREGROUND: return Hooks.target(intent) != null;
            default: return false;
        }
    }

    private static int apksim(Object sender, int code, Intent fill, String type, Object finished, IBinder source, String who, int request, int mask, int flags, Bundle options) {
        return (Integer) Hidden.run(all, "sendWithFlags", sender, code, fill, type, finished, source, who, request, mask, flags, options);
    }

    private static int sendRemote(Remote sender, int code, Intent fill, String type, Object finished) {
        return HomeScreen.here() ? Widgets.tap(sender, code, fill, type, finished) : sendTo(sender, code, fill, type, finished);
    }

    static int sendTo(Remote sender, int code, Intent fill, String type, Object finished) {
        try {
            return Hooks.ask(sender.link, Desk.SEND, data -> {
                data.writeStrongBinder(sender);
                data.writeInt(code);
                data.writeTypedObject(fill, 0);
                data.writeString(type);
                data.writeStrongBinder(finished == null ? null : ((IInterface) finished).asBinder());
            }, Parcel::readInt);
        } catch (RemoteException e) {
            return CANCELED;    // its app is gone, and the pending intent with it
        }
    }

    /** Another app sends a pending intent of this one. */
    static int send(Parcel data) {
        Object sender = stub("android.content.IIntentSender", data.readStrongBinder());
        int code = data.readInt();
        Intent fill = data.readTypedObject(Intent.CREATOR);
        String type = data.readString();
        IBinder finished = data.readStrongBinder();
        return send(sender, code, fill, type, finished == null ? null : stub("android.content.IIntentReceiver", finished), null, null, -1, 0, 0, null);
    }

    /** A credential broker consumes a provider's own PendingIntent only after selection. */
    static int sendCredential(PendingIntent token, Intent fill, Link caller, ComponentName asking, IBinder result, int task, CredentialOption selected) {
        Object sender = Hidden.run(token, "getTarget");
        if (sender == null || remote(sender) || token.isImmutable()) return CANCELED;
        return sendLocal(sender, 0, fill, null, null, null, null, -1, 0, 0, null, caller, asking, result, task, selected);
    }

    /** Resolve and consume the creator's token here, not in the untrusted holder's process. */
    static int sendResult(Link caller, Parcel data) {
        IBinder token = data.readStrongBinder();
        if (token == null || token instanceof Remote) return CANCELED;
        Object sender = stub("android.content.IIntentSender", token);
        int code = data.readInt();
        Intent fill = data.readTypedObject(Intent.CREATOR);
        String type = data.readString();
        int mask = data.readInt(), flags = data.readInt();
        ComponentName asking = data.readTypedObject(ComponentName.CREATOR);
        IBinder result = data.readStrongBinder();
        int task = data.readInt();
        return sendLocal(sender, code, fill, type, null, null, null, -1, mask, flags, null, caller, asking, result, task, null);
    }

    static Object stub(String type, IBinder binder) { return Hidden.call(Hidden.type(type + "$Stub"), "asInterface", null, new Class<?>[] {IBinder.class}, binder); }

    /** Who made a pending intent of another app, and what kind it is. */
    static Object info(Object sender) throws RemoteException {
        Remote remote = (Remote) ((IInterface) sender).asBinder();
        return Hooks.ask(remote.link, Desk.SENDER, data -> data.writeStrongBinder(remote), reply ->
                Hidden.make(Hidden.type("android.app.ActivityManager$PendingIntentInfo"), remote.link.peer, remote.link.uid, reply.readInt() == 1, reply.readInt()));
    }

    static void info(IBinder sender, Parcel reply) {
        Object info = Hidden.run(all, "info", stub("android.content.IIntentSender", sender));
        reply.writeInt((Boolean) Hidden.run(info, "isImmutable") ? 1 : 0);
        reply.writeInt((Integer) Hidden.run(info, "getIntentSenderType"));
    }
}
