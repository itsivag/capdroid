package org.capdroid.test.first;

import android.app.Activity;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.Rating;
import android.media.VolumeProvider;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Parcel;
import android.os.ResultReceiver;
import android.util.Log;
import android.view.KeyEvent;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** A media session and a controller of it, as a player and its notification use them. */
public final class Media extends Activity {
    private final LinkedBlockingQueue<String> heard = new LinkedBlockingQueue<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        new Thread(this::check, "media").start();
    }

    private void check() {
        HandlerThread thread = new HandlerThread("callbacks");
        thread.start();
        try {
            check(new Handler(thread.getLooper()));
            Log.i("MEDIATEST", "done");
        } catch (Throwable t) {
            Log.e("MEDIATEST", "FAIL", t);
        } finally {
            thread.quit();
            runOnUiThread(this::finish);
        }
    }

    private void check(Handler handler) throws Exception {
        MediaSession session = new MediaSession(this, "player");
        session.setCallback(new Pressed(), handler);

        // as another part of the app gets it: through a parcel
        Parcel parcel = Parcel.obtain();
        session.getSessionToken().writeToParcel(parcel, 0);
        parcel.setDataPosition(0);
        MediaSession.Token token = MediaSession.Token.CREATOR.createFromParcel(parcel);
        parcel.recycle();
        require(token.equals(session.getSessionToken()), "the token survives a parcel");
        MediaController controller = new MediaController(this, token);
        require(controller.getPackageName().equals(getPackageName()) && controller.getTag().equals("player"), "the controller knows whose session it is");
        require(controller.getMetadata() == null && controller.getPlaybackState() == null && controller.getQueue() == null, "a new session plays nothing");
        controller.registerCallback(new Told(), handler);

        session.setActive(true);
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Song").putLong(MediaMetadata.METADATA_KEY_DURATION, 60000).build());
        hears("metadata Song");
        require(controller.getMetadata().getLong(MediaMetadata.METADATA_KEY_DURATION) == 60000, "the controller reads the metadata");
        session.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PAUSE).setState(PlaybackState.STATE_PLAYING, 1000, 1).build());
        hears("state 3");
        Thread.sleep(50);
        long position = controller.getPlaybackState().getPosition();
        require(controller.getPlaybackState().getActions() == PlaybackState.ACTION_PAUSE && position >= 1050 && position < 20000, "the position goes on while it plays");
        session.setPlaybackState(new PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 2000, 0).build());
        hears("state 2");
        require(controller.getPlaybackState().getPosition() == 2000, "the position stands while it is paused");
        session.setQueue(List.of(new MediaSession.QueueItem(new MediaDescription.Builder().setMediaId("a").build(), 5)));
        hears("queue 1");
        require(controller.getQueue().get(0).getQueueId() == 5, "the controller reads the queue");
        session.setQueueTitle("Album");
        hears("queue title Album");
        session.setQueue(null);
        hears("queue none");
        Bundle extras = new Bundle();
        extras.putInt("n", 4);
        session.setExtras(extras);
        hears("extras 4");
        session.sendSessionEvent("event", extras);
        hears("event 4");

        MediaController.TransportControls buttons = controller.getTransportControls();
        buttons.prepare();
        hears("prepare");
        buttons.play();
        hears("play");
        buttons.pause();
        hears("pause");
        buttons.stop();
        hears("stop");
        buttons.skipToNext();
        hears("next");
        buttons.skipToPrevious();
        hears("previous");
        buttons.fastForward();
        hears("fast forward");
        buttons.rewind();
        hears("rewind");
        buttons.seekTo(1234);
        hears("seek 1234");
        buttons.setRating(Rating.newHeartRating(true));
        hears("rating true");
        buttons.setPlaybackSpeed(1.5f);
        hears("speed 1.5");
        buttons.skipToQueueItem(5);
        hears("item 5");
        buttons.playFromMediaId("a", extras);
        hears("media a 4");
        buttons.playFromSearch("words", extras);
        hears("search words 4");
        buttons.playFromUri(Uri.parse("test:a"), extras);
        hears("uri test:a 4");
        buttons.sendCustomAction("own", extras);
        hears("action own 4");
        controller.sendCommand("command", extras, new ResultReceiver(handler) {
            @Override
            protected void onReceiveResult(int code, Bundle data) {
                heard.add("result " + code);
            }
        });
        hears("command command 4");
        hears("result 7");
        require(controller.dispatchMediaButtonEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT)), "a media button is taken");
        hears("key 87");
        getSystemService(AudioManager.class).dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_STOP));
        hears("key 86");

        AudioManager audio = getSystemService(AudioManager.class);
        MediaController.PlaybackInfo info = controller.getPlaybackInfo();
        require(info.getPlaybackType() == MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL && info.getMaxVolume() == audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                && info.getAudioAttributes().getUsage() == AudioAttributes.USAGE_MEDIA, "its volume is the phone's");
        controller.setVolumeTo(3, 0);
        require(audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 3 && controller.getPlaybackInfo().getCurrentVolume() == 3, "the controller sets the phone's volume");
        session.setPlaybackToRemote(new VolumeProvider(VolumeProvider.VOLUME_CONTROL_ABSOLUTE, 20, 10) {
            @Override
            public void onSetVolumeTo(int volume) {
                setCurrentVolume(volume);
            }
        });
        hears("volume 0 of 20");    // setPlaybackToRemote tells the kind first, then the current volume
        hears("volume 10 of 20");
        controller.setVolumeTo(12, 0);
        hears("volume 12 of 20");

        session.release();
        hears("destroyed");
        buttons.play();
        String late = heard.poll(200, TimeUnit.MILLISECONDS);
        require(late == null, "a released session hears nothing: " + late);
    }

    private void hears(String what) throws InterruptedException {
        String next = heard.poll(5, TimeUnit.SECONDS);
        require(what.equals(next), "hears " + what + (what.equals(next) ? "" : ", not " + next));
    }

    private static void require(boolean value, String label) {
        if (!value) {
            throw new AssertionError(label);
        }
        Log.i("MEDIATEST", "pass " + label);
    }

    /** What the session hears from its controllers. */
    private final class Pressed extends MediaSession.Callback {
        @Override public void onPrepare() { heard.add("prepare"); }
        @Override public void onPlay() { heard.add("play"); }
        @Override public void onPause() { heard.add("pause"); }
        @Override public void onStop() { heard.add("stop"); }
        @Override public void onSkipToNext() { heard.add("next"); }
        @Override public void onSkipToPrevious() { heard.add("previous"); }
        @Override public void onFastForward() { heard.add("fast forward"); }
        @Override public void onRewind() { heard.add("rewind"); }
        @Override public void onSeekTo(long position) { heard.add("seek " + position); }
        @Override public void onSetRating(Rating rating) { heard.add("rating " + rating.hasHeart()); }
        @Override public void onSetPlaybackSpeed(float speed) { heard.add("speed " + speed); }
        @Override public void onSkipToQueueItem(long id) { heard.add("item " + id); }
        @Override public void onPlayFromMediaId(String id, Bundle extras) { heard.add("media " + id + " " + extras.getInt("n")); }
        @Override public void onPlayFromSearch(String query, Bundle extras) { heard.add("search " + query + " " + extras.getInt("n")); }
        @Override public void onPlayFromUri(Uri uri, Bundle extras) { heard.add("uri " + uri + " " + extras.getInt("n")); }
        @Override public void onCustomAction(String action, Bundle extras) { heard.add("action " + action + " " + extras.getInt("n")); }
        @Override public void onCommand(String command, Bundle args, ResultReceiver result) {
            heard.add("command " + command + " " + args.getInt("n"));
            result.send(7, null);
        }
        @Override public boolean onMediaButtonEvent(android.content.Intent intent) {
            heard.add("key " + intent.getParcelableExtra(android.content.Intent.EXTRA_KEY_EVENT, KeyEvent.class).getKeyCode());
            return true;
        }
    }

    /** What a controller hears from its session. */
    private final class Told extends MediaController.Callback {
        @Override public void onMetadataChanged(MediaMetadata metadata) { heard.add("metadata " + metadata.getString(MediaMetadata.METADATA_KEY_TITLE)); }
        @Override public void onPlaybackStateChanged(PlaybackState state) { heard.add("state " + state.getState()); }
        @Override public void onQueueChanged(List<MediaSession.QueueItem> queue) { heard.add("queue " + (queue == null ? "none" : queue.size())); }
        @Override public void onQueueTitleChanged(CharSequence title) { heard.add("queue title " + title); }
        @Override public void onExtrasChanged(Bundle extras) { heard.add("extras " + extras.getInt("n")); }
        @Override public void onSessionEvent(String event, Bundle extras) { heard.add(event + " " + extras.getInt("n")); }
        @Override public void onAudioInfoChanged(MediaController.PlaybackInfo info) { heard.add("volume " + info.getCurrentVolume() + " of " + info.getMaxVolume()); }
        @Override public void onSessionDestroyed() { heard.add("destroyed"); }
    }
}
