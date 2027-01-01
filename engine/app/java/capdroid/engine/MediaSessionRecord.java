package capdroid.engine;

import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.ParceledListSlice;
import android.media.AudioAttributes;
import android.media.MediaMetadata;
import android.media.Rating;
import android.media.VolumeProvider;
import android.media.session.ISession;
import android.media.session.ISessionCallback;
import android.media.session.ISessionController;
import android.media.session.ISessionControllerCallback;
import android.media.session.MediaController.PlaybackInfo;
import android.media.session.MediaSession;
import android.media.session.ParcelableListBinder;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.os.RemoteException;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.view.KeyEvent;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A media session: what the app says about what it plays, and the controllers that read it and press its buttons.
 * The session has one interface and its controllers another. Both are answered here, as both ends are in the app's process.
 */
class MediaSessionRecord {
    /** Tells a controller something. */
    private interface News {
        void to(ISessionControllerCallback controller) throws RemoteException;
    }

    private final String owner;
    private final ISessionCallback app;
    private final List<ISessionControllerCallback> controllers = new CopyOnWriteArrayList<>();
    private volatile boolean active, destroyed;
    private volatile long flags;
    private volatile PendingIntent screen;
    private volatile MediaMetadata metadata;
    private volatile long duration = -1;
    private volatile PlaybackState state;
    private volatile List<MediaSession.QueueItem> queue;
    private volatile CharSequence queueTitle;
    private volatile Bundle extras;
    private volatile int rating;
    private volatile AudioAttributes sound = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build();
    /** When the app has its own volume, such as that of a speaker in the network: what kind, the most, the current one and its name. */
    private volatile boolean remote;
    private volatile int control, most, volume;
    private volatile String controlId;

    final Service session, controller;
    final MediaSession.Token token;

    MediaSessionRecord(String owner, ISessionCallback app, String tag, Bundle info) {
        this.owner = owner;
        this.app = app;
        controller = new Service(ISessionController.class)
                .on("registerCallback", a -> register((ISessionControllerCallback) a[1]))
                .on("unregisterCallback", a -> controllers.removeIf(c -> c.asBinder() == ((ISessionControllerCallback) a[0]).asBinder()))
                .on("getPackageName", a -> owner)
                .on("getTag", a -> tag)
                .on("getSessionInfo", a -> info == null ? null : new Bundle(info))
                .on("getLaunchPendingIntent", a -> screen)
                .on("getFlags", a -> flags)
                .on("getMetadata", a -> metadata)
                .on("getPlaybackState", a -> now())
                .on("getQueue", a -> queue == null ? Service.NULL : slice(queue))
                .on("getQueueTitle", a -> queueTitle)
                .on("getExtras", a -> extras == null ? null : new Bundle(extras))
                .on("getRatingType", a -> rating)
                .on("getVolumeAttributes", a -> volumeInfo())
                .on("adjustVolume", a -> adjust((String) a[0], (Integer) a[2]))
                .on("setVolumeTo", a -> setVolume((String) a[0], (Integer) a[2]))
                // the buttons: all tell first who presses them
                .on("sendCommand", a -> press(() -> app.onCommand((String) a[0], pid(), uid(), (String) a[1], (Bundle) a[2], (ResultReceiver) a[3])))
                .on("sendMediaButton", a -> key((String) a[0], (KeyEvent) a[1]))
                .on("prepare", a -> press(() -> app.onPrepare((String) a[0], pid(), uid())))
                .on("prepareFromMediaId", a -> press(() -> app.onPrepareFromMediaId((String) a[0], pid(), uid(), (String) a[1], (Bundle) a[2])))
                .on("prepareFromSearch", a -> press(() -> app.onPrepareFromSearch((String) a[0], pid(), uid(), (String) a[1], (Bundle) a[2])))
                .on("prepareFromUri", a -> press(() -> app.onPrepareFromUri((String) a[0], pid(), uid(), (Uri) a[1], (Bundle) a[2])))
                .on("play", a -> press(() -> app.onPlay((String) a[0], pid(), uid())))
                .on("playFromMediaId", a -> press(() -> app.onPlayFromMediaId((String) a[0], pid(), uid(), (String) a[1], (Bundle) a[2])))
                .on("playFromSearch", a -> press(() -> app.onPlayFromSearch((String) a[0], pid(), uid(), (String) a[1], (Bundle) a[2])))
                .on("playFromUri", a -> press(() -> app.onPlayFromUri((String) a[0], pid(), uid(), (Uri) a[1], (Bundle) a[2])))
                .on("skipToQueueItem", a -> press(() -> app.onSkipToTrack((String) a[0], pid(), uid(), (Long) a[1])))
                .on("pause", a -> press(() -> app.onPause((String) a[0], pid(), uid())))
                .on("stop", a -> press(() -> app.onStop((String) a[0], pid(), uid())))
                .on("next", a -> press(() -> app.onNext((String) a[0], pid(), uid())))
                .on("previous", a -> press(() -> app.onPrevious((String) a[0], pid(), uid())))
                .on("fastForward", a -> press(() -> app.onFastForward((String) a[0], pid(), uid())))
                .on("rewind", a -> press(() -> app.onRewind((String) a[0], pid(), uid())))
                .on("seekTo", a -> press(() -> app.onSeekTo((String) a[0], pid(), uid(), (Long) a[1])))
                .on("rate", a -> press(() -> app.onRate((String) a[0], pid(), uid(), (Rating) a[1])))
                .on("setPlaybackSpeed", a -> press(() -> app.onSetPlaybackSpeed((String) a[0], pid(), uid(), (Float) a[1])))
                .on("sendCustomAction", a -> press(() -> app.onCustomAction((String) a[0], pid(), uid(), (String) a[1], (Bundle) a[2])));
        session = new Service(ISession.class)
                .on("getController", a -> controller.proxy)
                .on("sendEvent", a -> tell(c -> c.onEvent((String) a[0], a[1] == null ? null : new Bundle((Bundle) a[1]))))
                .on("setFlags", a -> flags = (Integer) a[0])
                .on("setActive", a -> {
                    active = (Boolean) a[0];
                    MediaSessionService.sInstance.changed(this);
                    return null;
                })
                .on("setLaunchPendingIntent", a -> screen = (PendingIntent) a[0])
                .on("destroySession", a -> destroy())
                .on("setMetadata", a -> {
                    metadata = (MediaMetadata) a[0];
                    duration = (Long) a[1];
                    return tell(c -> c.onMetadataChanged((MediaMetadata) a[0]));
                })
                .on("setPlaybackState", a -> {
                    state = (PlaybackState) a[0];
                    return tell(c -> c.onPlaybackStateChanged((PlaybackState) a[0]));
                })
                .on("resetQueue", a -> setQueue(null))
                .on("getBinderForSetQueue", a -> new ParcelableListBinder<>(MediaSession.QueueItem.class, this::setQueue))
                .on("setQueueTitle", a -> {
                    queueTitle = (CharSequence) a[0];
                    return tell(c -> c.onQueueTitleChanged((CharSequence) a[0]));
                })
                .on("setExtras", a -> {
                    Bundle now = a[0] == null ? null : new Bundle((Bundle) a[0]);
                    extras = now;
                    return tell(c -> c.onExtrasChanged(now == null ? null : new Bundle(now)));
                })
                .on("setRatingType", a -> rating = (Integer) a[0])
                .on("setPlaybackToLocal", a -> {
                    remote = false;
                    sound = (AudioAttributes) a[0];
                    return tell(c -> c.onVolumeInfoChanged(volumeInfo()));
                })
                .on("setPlaybackToRemote", a -> {
                    control = (Integer) a[0];
                    most = (Integer) a[1];
                    controlId = (String) a[2];
                    remote = true;
                    return tell(c -> c.onVolumeInfoChanged(volumeInfo()));
                })
                .on("setCurrentVolume", a -> {
                    volume = (Integer) a[0];
                    return tell(c -> c.onVolumeInfoChanged(volumeInfo()));
                });
        token = new MediaSession.Token(uid(), controller.as());
    }

    boolean active() {
        return active && !destroyed;
    }

    boolean playing() {
        PlaybackState s = state;
        return s != null && s.isActive();
    }

    String owner() {
        return owner;
    }

    /** A key of a headset or a keyboard. Returns whether the session was there to take it. */
    boolean key(String who, KeyEvent key) throws RemoteException {
        if (destroyed) {
            return false;
        }
        app.onMediaButtonFromController(who, pid(), uid(), new Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, key));
        return true;
    }

    private interface Button {
        void press() throws RemoteException;
    }

    private Object press(Button button) throws RemoteException {
        if (!destroyed) {
            button.press();
        }
        return null;
    }

    private static int pid() {
        return Process.myPid();
    }

    private static int uid() {
        return Process.myUid();
    }

    private synchronized Object register(ISessionControllerCallback c) throws RemoteException {
        if (destroyed) {
            c.onSessionDestroyed();
        } else if (controllers.stream().noneMatch(known -> known.asBinder() == c.asBinder())) {
            controllers.add(c);
        }
        return null;
    }

    private Object tell(News news) throws RemoteException {
        if (!destroyed) {
            for (ISessionControllerCallback c : controllers) {
                news.to(c);
            }
        }
        return null;
    }

    private synchronized Object destroy() throws RemoteException {
        if (!destroyed) {
            tell(ISessionControllerCallback::onSessionDestroyed);
            destroyed = true;
            controllers.clear();
            MediaSessionService.sInstance.changed(this);
        }
        return null;
    }

    private Object setQueue(List<MediaSession.QueueItem> items) {
        queue = items;
        try {
            return tell(c -> c.onQueueChanged(slice(items)));
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    private static ParceledListSlice<MediaSession.QueueItem> slice(List<MediaSession.QueueItem> items) {
        return items == null ? null : new ParceledListSlice<>(items);
    }

    /** The app tells where it is when that changes. While it plays, the time since then is added, as Android does. */
    private PlaybackState now() {
        PlaybackState s = state;
        if (s == null || s.getLastPositionUpdateTime() <= 0
                || s.getState() != PlaybackState.STATE_PLAYING && s.getState() != PlaybackState.STATE_FAST_FORWARDING && s.getState() != PlaybackState.STATE_REWINDING) {
            return s;
        }
        long time = SystemClock.elapsedRealtime();
        long position = s.getPosition() + (long) (s.getPlaybackSpeed() * (time - s.getLastPositionUpdateTime()));
        if (duration >= 0 && position > duration) {
            position = duration;
        }
        return new PlaybackState.Builder(s).setState(s.getState(), Math.max(position, 0), s.getPlaybackSpeed(), time).build();
    }

    private int stream() {
        return AudioAttributes.toLegacyStreamType(sound);
    }

    private PlaybackInfo volumeInfo() {
        if (remote) {
            return new PlaybackInfo(PlaybackInfo.PLAYBACK_TYPE_REMOTE, control, most, volume, sound, controlId);
        }
        return new PlaybackInfo(PlaybackInfo.PLAYBACK_TYPE_LOCAL, VolumeProvider.VOLUME_CONTROL_ABSOLUTE, AudioService.most(stream()), AudioService.volume(stream()), sound, null);
    }

    private Object adjust(String who, int direction) throws RemoteException {
        if (!remote) {
            return AudioService.adjust(stream(), direction);
        }
        return control == VolumeProvider.VOLUME_CONTROL_FIXED ? null : press(() -> app.onAdjustVolume(who, pid(), uid(), direction));
    }

    private Object setVolume(String who, int to) throws RemoteException {
        if (!remote) {
            return AudioService.set(stream(), to);
        }
        return control != VolumeProvider.VOLUME_CONTROL_ABSOLUTE ? null : press(() -> app.onSetVolumeTo(who, pid(), uid(), Math.max(0, Math.min(to, most))));
    }
}
