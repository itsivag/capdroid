package capdroid.engine;

import android.app.ActivityManager;
import android.app.PendingIntent;
import android.app.ResultInfo;
import android.content.IIntentReceiver;
import android.content.IIntentSender;
import android.content.Intent;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** What the app wants done later in its name. CapDroid's bridge uses it by these names. */
class PendingIntents {
    /** What two pending intents have in common that are the same one. */
    static class Key {
        final int type, requestCode;
        final String packageName, featureId, who;
        final IBinder activity;
        final Intent requestIntent;
        final String requestResolvedType;
        final Intent[] allIntents;
        final String[] allResolvedTypes;
        final int flags;
        Bundle options;

        Key(int type, String app, String feature, IBinder activity, String who, int code, Intent[] intents, String[] types, int flags, Bundle options) {
            this.type = type;
            packageName = app;
            featureId = feature;
            this.activity = activity;
            this.who = who;
            requestCode = code;
            allIntents = intents;
            allResolvedTypes = types;
            requestIntent = intents == null || intents.length == 0 ? null : intents[intents.length - 1];
            requestResolvedType = types == null || types.length == 0 ? null : types[types.length - 1];
            this.flags = flags;
            this.options = options;
        }

        private static final int SAME = ~(PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_UPDATE_CURRENT);

        @Override
        public boolean equals(Object other) {
            return other instanceof Key k && k.type == type && k.requestCode == requestCode && k.activity == activity && Objects.equals(k.who, who)
                    && Objects.equals(k.packageName, packageName) && Objects.equals(k.featureId, featureId) && (k.flags & SAME) == (flags & SAME)
                    && Objects.equals(k.requestResolvedType, requestResolvedType)
                    && (requestIntent == null ? k.requestIntent == null : k.requestIntent != null && requestIntent.filterEquals(k.requestIntent));
        }

        @Override
        public int hashCode() {
            return Objects.hash(type, requestCode, packageName, who, requestIntent == null ? 0 : requestIntent.filterHashCode());
        }
    }

    static class Record extends IIntentSender.Stub {
        Key key;
        boolean canceled;

        Record(Key key) {
            this.key = key;
        }

        @Override
        public void send(int code, Intent intent, String type, IBinder token, IIntentReceiver finished, String permission, Bundle options) {
            get().sendWithFlags(this, code, intent, type, finished, null, null, -1, 0, 0, options);
        }
    }

    private static final PendingIntents one = new PendingIntents();
    private final Map<Key, Record> all = new HashMap<>();

    static PendingIntents get() {
        return one;
    }

    static Record record(IIntentSender sender) {
        return sender != null && sender.asBinder() instanceof Record r ? r : null;
    }

    synchronized IIntentSender getIntentSender(int type, String app, String feature, IBinder token, String who, int code, Intent[] intents, String[] types, int flags, Bundle options) {
        Intent[] own = null;
        if (intents != null) {
            own = new Intent[intents.length];
            for (int i = 0; i < own.length; i++) {
                own[i] = intents[i] == null ? new Intent() : new Intent(intents[i]);
            }
        }
        Key key = new Key(type, app, feature, token, who, code, own, types, flags, options);
        Record known = all.get(key);
        if (known != null && (flags & PendingIntent.FLAG_CANCEL_CURRENT) == 0) {
            if ((flags & PendingIntent.FLAG_UPDATE_CURRENT) != 0) {
                if (known.key.requestIntent != null && key.requestIntent != null) {
                    known.key.requestIntent.replaceExtras(key.requestIntent);
                }
                if (own != null) {
                    own[own.length - 1] = known.key.requestIntent;
                    all.remove(known.key);
                    known.key = new Key(type, app, feature, token, who, code, own, types, known.key.flags, options);
                    all.put(known.key, known);
                }
            }
            return known;
        }
        if ((flags & PendingIntent.FLAG_NO_CREATE) != 0) {
            if (known != null) {
                cancel(known);
            }
            return null;
        }
        if (known != null) {
            cancel(known);
        }
        Record made = new Record(key);
        all.put(key, made);
        return made;
    }

    synchronized void cancel(IIntentSender sender) {
        Record r = record(sender);
        if (r != null) {
            r.canceled = true;
            all.remove(r.key, r);
        }
    }

    ActivityManager.PendingIntentInfo info(IIntentSender sender) {
        Record r = record(sender);
        return r == null ? new ActivityManager.PendingIntentInfo(null, -1, false, 0)
                : new ActivityManager.PendingIntentInfo(r.key.packageName, Process.myUid(), (r.key.flags & PendingIntent.FLAG_IMMUTABLE) != 0, r.key.type);
    }

    int sendWithFlags(IIntentSender sender, int code, Intent fill, String type, IIntentReceiver finished, IBinder source, String who, int request, int mask, int flags, Bundle options) {
        Record r = record(sender);
        Key key;
        synchronized (this) {
            if (r == null || r.canceled) {
                return ActivityManager.START_CANCELED;
            }
            key = r.key;
            if ((key.flags & PendingIntent.FLAG_ONE_SHOT) != 0) {
                cancel(r);
            }
        }
        Intent intent = key.requestIntent == null ? new Intent() : new Intent(key.requestIntent);
        String resolved = key.requestResolvedType;
        if ((key.flags & PendingIntent.FLAG_IMMUTABLE) == 0) {
            if (fill != null && (intent.fillIn(fill, key.flags) & Intent.FILL_IN_DATA) != 0) {
                resolved = type;
            }
            mask &= ~Intent.IMMUTABLE_FLAGS;
            intent.setFlags(intent.getFlags() & ~mask | flags & mask);
        }
        try {
            switch (key.type) {
                case ActivityManager.INTENT_SENDER_ACTIVITY: {
                    if (source == null) {
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    }
                    int how = 0;
                    for (int i = 0; i < key.allIntents.length - 1 && how >= 0; i++) {
                        how = ActivityTasks.get().startActivity(null, key.packageName, key.allIntents[i], key.allResolvedTypes == null ? null : key.allResolvedTypes[i], source, null, -1, 0, null);
                    }
                    how = how < 0 ? how : ActivityTasks.get().startActivity(null, key.packageName, intent, resolved, source, who, source == null ? -1 : request, 0, options != null ? options : key.options);
                    if (how < 0) {
                        return how;
                    }
                    break;
                }
                case ActivityManager.INTENT_SENDER_BROADCAST:
                    BroadcastQueue.get().broadcast(intent, resolved, finished, code, null, null, finished != null, false, false);
                    return 0;
                case ActivityManager.INTENT_SENDER_SERVICE:
                case ActivityManager.INTENT_SENDER_FOREGROUND_SERVICE:
                    ActiveServices.get().start(intent, resolved);
                    break;
                case ActivityManager.INTENT_SENDER_ACTIVITY_RESULT: {
                    ActivityTasks tasks = ActivityTasks.get();
                    synchronized (tasks) {
                        ActivityRecord to = tasks.forToken(key.activity);
                        if (to == null || to.mFinishing) {
                            return ActivityManager.START_CANCELED;
                        }
                        to.results.add(new ResultInfo(key.who, key.requestCode, code, intent, new Binder()));
                        if (to == tasks.resumed()) {
                            tasks.startPausing(to, false, "result");
                        }
                    }
                    break;
                }
                default:
                    return ActivityManager.START_CANCELED;
            }
            if (finished != null) {
                finished.performReceive(intent, 0, null, null, false, false, 0);
            }
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
        return 0;
    }
}
