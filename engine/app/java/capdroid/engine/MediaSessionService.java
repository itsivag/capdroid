package capdroid.engine;

import android.media.session.ISessionCallback;
import android.media.session.ISessionManager;
import android.media.session.MediaSession;
import android.os.Bundle;
import android.os.Handler;
import android.os.RemoteException;
import android.view.KeyEvent;
import java.util.ArrayList;
import java.util.List;

/** The app's media sessions, and the keys for them and for the volume. */
class MediaSessionService {
    static final MediaSessionService sInstance = new MediaSessionService();
    /** The sessions that are active. The one that became so last is the first. */
    private final List<MediaSessionRecord> sessions = new ArrayList<>();
    private final Handler handler = new Handler(android.os.Looper.getMainLooper());
    final Service service = new Service(ISessionManager.class)
            .on("createSession", a -> new MediaSessionRecord(a[1] != null ? (String) a[1] : (String) a[0], (ISessionCallback) a[2], (String) a[3], (Bundle) a[4]).session.proxy)
            .on("getSessions", a -> tokens())
            .on("isTrusted", a -> (Integer) a[2] == android.os.Process.myUid())
            .on("dispatchMediaKeyEvent", a -> key((String) a[0], (KeyEvent) a[2]))
            .on("getMediaKeyEventSession", a -> forKeys() == null ? null : forKeys().token)
            .on("getMediaKeyEventSessionPackageName", a -> forKeys() == null ? "" : forKeys().owner())
            .on("dispatchVolumeKeyEvent", a -> {
                KeyEvent key = (KeyEvent) a[3];
                if (key.getAction() == KeyEvent.ACTION_DOWN) {
                    int how = key.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP ? 1 : key.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN ? -1 : android.media.AudioManager.ADJUST_TOGGLE_MUTE;
                    handler.post(() -> AudioService.adjust((Integer) a[4], how));
                }
                return null;
            })
            .on("dispatchAdjustVolume", a -> handler.post(() -> AudioService.adjust((Integer) a[2], (Integer) a[3])));

    /** A session is active now, or no longer. */
    void changed(MediaSessionRecord session) {
        synchronized (sessions) {
            if (!session.active()) {
                sessions.remove(session);
            } else if (!sessions.contains(session)) {
                sessions.add(0, session);
            }
        }
    }

    private List<MediaSession.Token> tokens() {
        synchronized (sessions) {
            List<MediaSession.Token> tokens = new ArrayList<>();
            sessions.forEach(s -> tokens.add(s.token));
            return tokens;
        }
    }

    /** The session that media keys are for: one that plays, else the newest. */
    private MediaSessionRecord forKeys() {
        synchronized (sessions) {
            return sessions.stream().filter(MediaSessionRecord::playing).findFirst().orElse(sessions.isEmpty() ? null : sessions.get(0));
        }
    }

    private Object key(String who, KeyEvent key) throws RemoteException {
        MediaSessionRecord session = forKeys();
        if (session != null) {
            session.key(who, key);
        }
        return null;
    }

    Handler handler() {
        return handler;
    }
}
