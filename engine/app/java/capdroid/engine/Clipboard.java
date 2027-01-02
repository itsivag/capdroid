package capdroid.engine;

import android.content.ClipData;
import android.content.IClipboard;
import android.content.IOnPrimaryClipChangedListener;
import android.os.RemoteException;
import java.util.ArrayList;
import java.util.List;

/** What the app has copied. The window on the Mac passes it on, by way of the app. */
class Clipboard {
    private ClipData now;
    private final List<IOnPrimaryClipChangedListener> listeners = new ArrayList<>();
    final Service service = new Service(IClipboard.class)
            .on("setPrimaryClip", a -> set((ClipData) a[0]))
            .on("clearPrimaryClip", a -> set(null))
            .on("getPrimaryClip", a -> now)
            .on("getPrimaryClipDescription", a -> now == null ? null : now.getDescription())
            .on("hasPrimaryClip", a -> now != null)
            .on("hasClipboardText", a -> now != null && now.getItemCount() > 0 && now.getItemAt(0).getText() != null && now.getItemAt(0).getText().length() > 0)
            .on("addPrimaryClipChangedListener", a -> {
                synchronized (listeners) {
                    return listeners.add((IOnPrimaryClipChangedListener) a[0]);
                }
            })
            .on("removePrimaryClipChangedListener", a -> {
                synchronized (listeners) {
                    return listeners.removeIf(l -> l.asBinder() == ((IOnPrimaryClipChangedListener) a[0]).asBinder());
                }
            });

    private Object set(ClipData clip) throws RemoteException {
        now = clip;
        if (clip != null) {
            clip.getDescription().setTimestamp(System.currentTimeMillis());
        }
        List<IOnPrimaryClipChangedListener> all;
        synchronized (listeners) {
            all = new ArrayList<>(listeners);
        }
        for (IOnPrimaryClipChangedListener l : all) {
            l.dispatchPrimaryClipChanged();
        }
        return null;
    }
}
