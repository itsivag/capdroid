package capdroid.engine;

import android.content.Intent;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.IAudioFocusDispatcher;
import android.media.IAudioService;
import android.os.IBinder;
import android.os.RemoteException;
import java.util.ArrayDeque;
import java.util.Deque;

/** The phone's volumes, and which part of the app may be heard. */
class AudioService {
    //                          call ring-system, ring, music, alarm, notification, bluetooth, enforced, dtmf, tts, accessibility, assistant
    private static final int[] MOST = {5, 7, 7, 15, 7, 7, 15, 7, 15, 15, 15, 15}, LEAST = {1, 0, 0, 0, 1, 0, 0, 0, 0, 0, 1, 0};
    private static final int[] now = {4, 5, 5, 10, 6, 5, 10, 5, 10, 10, 10, 10};
    private static final boolean[] mute = new boolean[MOST.length];

    private record Focus(IAudioFocusDispatcher to, String client) {}

    private static final Deque<Focus> focus = new ArrayDeque<>();
    private static int mode, ringer = AudioManager.RINGER_MODE_NORMAL;
    private static boolean quiet, speaker;
    static final Service service = new Service(IAudioService.class)
            .on("getStreamVolume", a -> volume((Integer) a[0]))
            .on("getLastAudibleStreamVolume", a -> now[(Integer) a[0]])
            .on("getStreamMaxVolume", a -> MOST[(Integer) a[0]])
            .on("getStreamMinVolume", a -> LEAST[(Integer) a[0]])
            .on("isStreamMute", a -> mute[(Integer) a[0]])
            .on("adjustStreamVolume", a -> adjust((Integer) a[0], (Integer) a[1]))
            .on("adjustStreamVolumeWithAttribution", a -> adjust((Integer) a[0], (Integer) a[1]))
            .on("adjustSuggestedStreamVolume", a -> adjust((Integer) a[1] < 0 ? AudioManager.STREAM_MUSIC : (Integer) a[1], (Integer) a[0]))
            .on("setStreamVolume", a -> set((Integer) a[0], (Integer) a[1]))
            .on("setStreamVolumeWithAttribution", a -> set((Integer) a[0], (Integer) a[1]))
            .on("getRingerModeExternal", a -> ringer)
            .on("getRingerModeInternal", a -> ringer)
            .on("setRingerModeExternal", a -> ringer = (Integer) a[0])
            .on("setRingerModeInternal", a -> ringer = (Integer) a[0])
            .on("isValidRingerMode", a -> true)
            .on("getMode", a -> mode)
            .on("setMode", a -> mode = (Integer) a[0])
            .on("isSpeakerphoneOn", a -> speaker)
            .on("setSpeakerphoneOn", a -> speaker = (Boolean) a[1])
            .on("isMicrophoneMuted", a -> quiet)
            .on("setMicrophoneMute", a -> quiet = (Boolean) a[0])
            .on("isStreamAffectedByRingerMode", a -> (Integer) a[0] == AudioManager.STREAM_RING || (Integer) a[0] == AudioManager.STREAM_NOTIFICATION || (Integer) a[0] == AudioManager.STREAM_SYSTEM)
            .on("requestAudioFocus", a -> ask((Integer) a[1], (IAudioFocusDispatcher) a[3], (String) a[4]))
            .on("abandonAudioFocus", a -> leave((String) a[1]))
            .on("unregisterAudioFocusClient", a -> leave((String) a[0]))
            .on("getCurrentAudioFocus", a -> focus.isEmpty() ? AudioManager.AUDIOFOCUS_NONE : AudioManager.AUDIOFOCUS_GAIN)
            .on("playSoundEffect", a -> null)
            .on("playSoundEffectVolume", a -> null)
            .on("loadSoundEffects", a -> true)
            .on("trackPlayer", a -> ++AudioService.lastPlayer)
            .on("playerAttributes", a -> null)
            .on("playerEvent", a -> player((Integer) a[0], (Integer) a[1]))
            .on("releasePlayer", a -> player((Integer) a[0], AudioPlaybackConfiguration.PLAYER_STATE_RELEASED));

    static int volume(int stream) {
        return mute[stream] ? 0 : now[stream];
    }

    static int most(int stream) {
        return MOST[stream];
    }

    static synchronized Object adjust(int stream, int how) {
        stream = stream == AudioManager.USE_DEFAULT_STREAM_TYPE || stream < 0 ? AudioManager.STREAM_MUSIC : stream;
        switch (how) {
            case AudioManager.ADJUST_MUTE -> mute[stream] = true;
            case AudioManager.ADJUST_UNMUTE -> mute[stream] = false;
            case AudioManager.ADJUST_TOGGLE_MUTE -> mute[stream] = !mute[stream];
            default -> {
                return how == 0 ? null : set(stream, volume(stream) + how);
            }
        }
        return null;
    }

    static synchronized Object set(int stream, int to) {
        int before = volume(stream);
        now[stream] = Math.max(LEAST[stream], Math.min(MOST[stream], to));
        mute[stream] = false;
        if (before != now[stream]) {
            BroadcastQueue.get().broadcastFromSystem(new Intent(AudioManager.VOLUME_CHANGED_ACTION).putExtra(AudioManager.EXTRA_VOLUME_STREAM_TYPE, stream)
                    .putExtra(AudioManager.EXTRA_VOLUME_STREAM_VALUE, now[stream]).putExtra(AudioManager.EXTRA_PREV_VOLUME_STREAM_VALUE, before)
                    .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY), false);
        }
        return null;
    }

    // ---- who may be heard --------------------------------------------------------------------------------------------------------

    private static synchronized int ask(int kind, IAudioFocusDispatcher to, String client) throws RemoteException {
        Focus top = focus.peek();
        if (top == null || !top.client.equals(client)) {
            focus.removeIf(f -> f.client.equals(client));
            if (top != null && top.to != null) {
                top.to.dispatchAudioFocusChange(kind == AudioManager.AUDIOFOCUS_GAIN ? AudioManager.AUDIOFOCUS_LOSS
                        : kind == AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK ? AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK : AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, top.client);
            }
            if (kind == AudioManager.AUDIOFOCUS_GAIN) {
                focus.clear();
            }
            focus.push(new Focus(to, client));
        }
        return AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private static synchronized int leave(String client) throws RemoteException {
        Focus top = focus.peek();
        focus.removeIf(f -> f.client.equals(client));
        Focus next = focus.peek();
        if (next != null && next != top && next.to != null) {
            next.to.dispatchAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN, next.client);
        }
        return AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    /** `dumpsys audio`, as much of it as CapDroid reads. */
    static synchronized String describe() {
        String[] names = {"STREAM_VOICE_CALL", "STREAM_SYSTEM", "STREAM_RING", "STREAM_MUSIC", "STREAM_ALARM", "STREAM_NOTIFICATION", "STREAM_BLUETOOTH_SCO", "STREAM_SYSTEM_ENFORCED",
            "STREAM_DTMF", "STREAM_TTS", "STREAM_ACCESSIBILITY", "STREAM_ASSISTANT"};
        StringBuilder s = new StringBuilder("Stream volumes (device: index)\n");
        for (int i = 0; i < names.length; i++) {
            s.append("- ").append(names[i]).append(":\n   Muted: ").append(mute[i]).append("\n   Min: ").append(LEAST[i]).append("\n   Max: ").append(MOST[i])
                    .append("\n   streamVolume:").append(volume(i)).append('\n');
        }
        players.forEach((id, state) -> s.append("  AudioPlaybackConfiguration piid:").append(id).append(" state:").append(state == AudioPlaybackConfiguration.PLAYER_STATE_STARTED ? "started" : "not started").append('\n'));
        return s.toString();
    }

    /** What plays sound now, and what has paused: by number, which state. */
    private static final java.util.TreeMap<Integer, Integer> players = new java.util.TreeMap<>();
    private static int lastPlayer;

    private static synchronized Object player(int id, int event) {
        if (event == AudioPlaybackConfiguration.PLAYER_STATE_RELEASED) {
            players.remove(id);
        } else if (event <= AudioPlaybackConfiguration.PLAYER_STATE_STOPPED) {      // the others tell something else than the state
            players.put(id, event);
        }
        return null;
    }
}
