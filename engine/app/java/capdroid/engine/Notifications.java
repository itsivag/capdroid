package capdroid.engine;

import android.app.ActivityThread;
import android.app.INotificationManager;
import android.app.ITransientNotification;
import android.app.ITransientNotificationCallback;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationChannelGroup;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.ParceledListSlice;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.widget.ToastPresenter;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** What the app tells the user: its notifications and their channels, and toasts. */
class Notifications {
    private static final Notifications one = new Notifications();
    private final Map<String, StatusBarNotification> active = new LinkedHashMap<>();
    private final Map<String, NotificationChannel> channels = new LinkedHashMap<>(), deleted = new LinkedHashMap<>();
    private final Map<String, NotificationChannelGroup> groups = new LinkedHashMap<>();
    private File file;
    final Service service = new Service(INotificationManager.class)
            .on("enqueueNotificationWithTag", a -> post((String) a[2], (Integer) a[3], (Notification) a[4]))
            .on("cancelNotificationWithTag", a -> cancel((String) a[2], (Integer) a[3], false))
            .on("cancelAllNotifications", a -> cancelAll())
            .on("getAppActiveNotifications", a -> all())
            .on("getActiveNotifications", a -> all().getList().toArray(new StatusBarNotification[0]))
            .on("areNotificationsEnabled", a -> allowed())
            .on("areNotificationsEnabledForPackage", a -> allowed())
            .on("getPackageImportance", a -> allowed() ? NotificationManager.IMPORTANCE_DEFAULT : NotificationManager.IMPORTANCE_NONE)
            .on("canUseFullScreenIntent", a -> true)
            .on("canNotifyAsPackage", a -> false)
            .on("isImportanceLocked", a -> false)
            .on("getZenMode", a -> 0)
            .on("getCurrentInterruptionFilter", a -> NotificationManager.INTERRUPTION_FILTER_ALL)
            .on("getEffectsSuppressor", a -> null)
            .on("matchesCallFilter", a -> true)
            .on("createNotificationChannels", a -> create((ParceledListSlice<?>) a[1]))
            .on("getNotificationChannel", a -> channel((String) a[3]))
            .on("getConversationNotificationChannel", a -> channel((String) a[3]))
            .on("getNotificationChannels", a -> {
                synchronized (this) {
                    return new ParceledListSlice<>(new ArrayList<>(channels.values()));
                }
            })
            .on("deleteNotificationChannel", a -> {
                synchronized (this) {
                    NotificationChannel c = channels.remove(a[1]);
                    if (c != null) {
                        deleted.put(c.getId(), c);
                        active.values().removeIf(n -> c.getId().equals(n.getNotification().getChannelId()));
                        save();
                    }
                    return null;
                }
            })
            .on("createNotificationChannelGroups", a -> {
                synchronized (this) {
                    for (Object g : ((ParceledListSlice<?>) a[1]).getList()) {
                        groups.put(((NotificationChannelGroup) g).getId(), (NotificationChannelGroup) g);
                    }
                    save();
                    return null;
                }
            })
            .on("getNotificationChannelGroup", a -> group(groups.get(a[1])))
            .on("getNotificationChannelGroups", a -> {
                synchronized (this) {
                    return new ParceledListSlice<>(new ArrayList<>(groups.values().stream().map(this::group).toList()));
                }
            })
            .on("deleteNotificationChannelGroup", a -> {
                synchronized (this) {
                    groups.remove(a[1]);
                    channels.values().removeIf(c -> Objects.equals(c.getGroup(), a[1]));
                    save();
                    return null;
                }
            })
            .on("enqueueTextToast", a -> toast(new Toast((IBinder) a[1], (CharSequence) a[2], null, (ITransientNotificationCallback) a[6], (Integer) a[3])))
            .on("enqueueToast", a -> toast(new Toast((IBinder) a[1], null, (ITransientNotification) a[2], null, (Integer) a[3])))
            .on("cancelToast", a -> away((IBinder) a[1]))
            .on("finishToken", a -> null);

    static Notifications get() {
        return one;
    }

    private static boolean allowed() {
        return InstalledPackages.current().get(AppRunner.app).info.applicationInfo.targetSdkVersion < 33 && !RuntimePermissions.sDenyAll
                || RuntimePermissions.checkPackage(AppRunner.app, android.Manifest.permission.POST_NOTIFICATIONS) == 0;
    }

    private static String key(String tag, int id) {
        return id + "|" + tag;
    }

    Object post(String tag, int id, Notification n) {
        if (n.getSmallIcon() == null) {
            throw new IllegalArgumentException("Invalid notification (no valid small icon): " + n);
        }
        synchronized (this) {
            if (n.getChannelId() != null && !channels.containsKey(n.getChannelId())) {
                Log.e("NotificationService", "No Channel found for pkg=" + AppRunner.app + ", channelId=" + n.getChannelId() + ", id=" + id + ", tag=" + tag);
                return null;
            }
            NotificationChannel c = channels.get(n.getChannelId());
            if (!allowed() || c != null && c.getImportance() == NotificationManager.IMPORTANCE_NONE) {
                return null;
            }
            StatusBarNotification old = active.get(key(tag, id));
            if (old != null && (old.getNotification().flags & Notification.FLAG_FOREGROUND_SERVICE) != 0) {
                n.flags |= Notification.FLAG_FOREGROUND_SERVICE | Notification.FLAG_NO_CLEAR | Notification.FLAG_ONGOING_EVENT;
            }
            active.put(key(tag, id), new StatusBarNotification(AppRunner.app, AppRunner.app, id, tag, Process.myUid(), Process.myPid(), n, UserHandle.of(0), null, System.currentTimeMillis()));
        }
        long limit = n.getTimeoutAfter();
        if (limit > 0) {
            StatusBarNotification mine = active.get(key(tag, id));
            DisplayController.get().mHandler.postDelayed(() -> {
                synchronized (this) {
                    active.remove(key(tag, id), mine);
                }
            }, limit);
        }
        return null;
    }

    private synchronized Object cancel(String tag, int id, boolean any) {
        StatusBarNotification n = active.get(key(tag, id));
        if (n != null && (any || (n.getNotification().flags & Notification.FLAG_FOREGROUND_SERVICE) == 0)) {
            active.remove(key(tag, id));
        }
        return null;
    }

    private synchronized Object cancelAll() {
        active.values().removeIf(n -> (n.getNotification().flags & Notification.FLAG_FOREGROUND_SERVICE) == 0);
        return null;
    }

    /** A service is not in the foreground any more: its notification goes too, or stays as an ordinary one. */
    synchronized void leave(int id, boolean remove) {
        StatusBarNotification n = active.get(key(null, id));
        if (n != null) {
            n.getNotification().flags &= ~(Notification.FLAG_FOREGROUND_SERVICE | Notification.FLAG_NO_CLEAR | Notification.FLAG_ONGOING_EVENT);
            if (remove) {
                active.remove(key(null, id));
            }
        }
    }

    private synchronized ParceledListSlice<StatusBarNotification> all() {
        return new ParceledListSlice<>(new ArrayList<>(active.values().stream().map(StatusBarNotification::clone).toList()));
    }

    // ---- channels ----------------------------------------------------------------------------------------------------------------

    private synchronized NotificationChannel channel(String id) {
        return channels.get(id == null ? NotificationChannel.DEFAULT_CHANNEL_ID : id);
    }

    private synchronized Object create(ParceledListSlice<?> all) {
        for (Object each : all.getList()) {
            NotificationChannel c = (NotificationChannel) each, known = channels.get(c.getId());
            if (known == null && deleted.containsKey(c.getId())) {
                known = deleted.remove(c.getId());  // it comes back as the user had left it
                channels.put(c.getId(), known);
            }
            if (known == null) {
                channels.put(c.getId(), c);
                continue;
            }
            // The rest is the user's from now on
            known.setName(c.getName());
            known.setDescription(c.getDescription());
            if (known.getGroup() == null) {
                known.setGroup(c.getGroup());
            }
            if (c.getImportance() < known.getImportance()) {
                known.setImportance(c.getImportance());
            }
        }
        save();
        return null;
    }

    private NotificationChannelGroup group(NotificationChannelGroup g) {
        if (g == null) {
            return null;
        }
        NotificationChannelGroup whole = g.clone();
        whole.setChannels(new ArrayList<>(channels.values().stream().filter(c -> g.getId().equals(c.getGroup())).toList()));
        return whole;
    }

    synchronized void start(File kept) {
        file = kept;
        if (kept.exists()) {
            Parcel p = Parcel.obtain();
            try {
                byte[] bytes = Files.readAllBytes(kept.toPath());
                p.unmarshall(bytes, 0, bytes.length);
                p.setDataPosition(0);
                p.createTypedArrayList(NotificationChannel.CREATOR).forEach(c -> channels.put(c.getId(), c));
                p.createTypedArrayList(NotificationChannel.CREATOR).forEach(c -> deleted.put(c.getId(), c));
                p.createTypedArrayList(NotificationChannelGroup.CREATOR).forEach(g -> groups.put(g.getId(), g));
            } catch (IOException | RuntimeException e) {
                Log.w("NotificationService", "the channels are lost", e);
            } finally {
                p.recycle();
            }
        }
        if (InstalledPackages.current().get(AppRunner.app).info.applicationInfo.targetSdkVersion < 26) {
            channels.computeIfAbsent(NotificationChannel.DEFAULT_CHANNEL_ID, id -> new NotificationChannel(id, "Miscellaneous", NotificationManager.IMPORTANCE_DEFAULT));
        }
    }

    private void save() {
        Parcel p = Parcel.obtain();
        p.writeTypedList(new ArrayList<>(channels.values()));
        p.writeTypedList(new ArrayList<>(deleted.values()));
        p.writeTypedList(new ArrayList<>(groups.values()));
        try {
            Files.write(file.toPath(), p.marshall());
        } catch (IOException e) {
            Log.w("NotificationService", "the channels are not kept", e);
        }
        p.recycle();
    }

    // ---- toasts ------------------------------------------------------------------------------------------------------------------

    private record Toast(IBinder token, CharSequence text, ITransientNotification own, ITransientNotificationCallback heard, int duration) {}

    private final ArrayDeque<Toast> toasts = new ArrayDeque<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private View shown;

    private synchronized boolean toast(Toast t) {
        toasts.removeIf(x -> x.token == t.token && x != toasts.peek());
        toasts.add(t);
        if (toasts.size() == 1) {
            main.post(this::show);
        }
        return true;
    }

    private void show() {
        Toast t;
        synchronized (this) {
            t = toasts.peek();
        }
        if (t == null) {
            return;
        }
        try {
            if (t.own != null) {
                t.own.show(new Binder());
            } else {
                // As a phone shows it, in a window of its own
                Context context = ActivityThread.currentApplication();
                shown = ToastPresenter.getTextToastView(context, t.text);
                WindowManager.LayoutParams p = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_TOAST, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                        android.graphics.PixelFormat.TRANSLUCENT);
                p.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL;
                p.y = context.getResources().getDimensionPixelSize(com.android.internal.R.dimen.toast_y_offset);
                p.setTitle("Toast");
                context.getSystemService(WindowManager.class).addView(shown, p);
                if (t.heard != null) {
                    t.heard.onToastShown();
                }
            }
        } catch (RemoteException | RuntimeException e) {
            Log.w("NotificationService", "a toast is not shown", e);
        }
        main.postDelayed(() -> hide(t), t.duration == android.widget.Toast.LENGTH_LONG ? 3500 : 2000);
    }

    private void hide(Toast t) {
        synchronized (this) {
            if (toasts.peek() != t) {
                return;
            }
            toasts.poll();
        }
        try {
            if (t.own != null) {
                t.own.hide();
            } else if (shown != null) {
                ActivityThread.currentApplication().getSystemService(WindowManager.class).removeViewImmediate(shown);
                shown = null;
                if (t.heard != null) {
                    t.heard.onToastHidden();
                }
            }
        } catch (RemoteException | RuntimeException e) {
            Log.w("NotificationService", "a toast does not go away", e);
        }
        show();
    }

    private synchronized Object away(IBinder token) {
        Toast now = toasts.peek();
        if (now != null && now.token == token) {
            main.post(() -> hide(now));
        } else {
            toasts.removeIf(t -> t.token == token);
        }
        return null;
    }
}
