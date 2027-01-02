package capdroid.engine;

import android.content.IContentService;
import android.database.IContentObserver;
import android.net.Uri;
import android.os.RemoteException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Tells whoever looks at some content that it has changed. */
class Content {
    private record Watch(Uri uri, boolean below, IContentObserver observer) {}

    private final List<Watch> all = new ArrayList<>();
    final Service service = new Service(IContentService.class)
            .on("registerContentObserver", a -> {
                synchronized (all) {
                    return all.add(new Watch((Uri) a[0], (Boolean) a[1], (IContentObserver) a[2]));
                }
            })
            .on("unregisterContentObserver", a -> {
                synchronized (all) {
                    return all.removeIf(w -> w.observer.asBinder() == ((IContentObserver) a[0]).asBinder());
                }
            })
            .on("notifyChange", a -> changed((Uri[]) a[0], (IContentObserver) a[1], (Boolean) a[2], (Integer) a[3], (Integer) a[4]))
            .on("getMasterSyncAutomatically", a -> true)
            .on("getMasterSyncAutomaticallyAsUser", a -> true);

    private Object changed(Uri[] uris, IContentObserver from, boolean self, int flags, int user) throws RemoteException {
        Map<IContentObserver, List<Uri>> news = new HashMap<>();
        synchronized (all) {
            for (Uri uri : uris) {
                for (Watch w : all) {
                    boolean own = from != null && w.observer.asBinder() == from.asBinder();
                    if (fits(w, uri) && (!own || self)) {
                        news.computeIfAbsent(w.observer, o -> new ArrayList<>()).add(uri);
                    }
                }
            }
        }
        for (Map.Entry<IContentObserver, List<Uri>> e : news.entrySet()) {
            e.getKey().onChangeEtc(from != null && e.getKey().asBinder() == from.asBinder(), e.getValue().toArray(new Uri[0]), flags, 0);
        }
        return null;
    }

    /** A watch hears of its own address, of what lies below it if it wants that, and of what lies above. */
    private static boolean fits(Watch w, Uri changed) {
        if (!java.util.Objects.equals(w.uri.getAuthority(), changed.getAuthority())) {
            return false;
        }
        List<String> its = w.uri.getPathSegments(), news = changed.getPathSegments();
        int both = Math.min(its.size(), news.size());
        return its.subList(0, both).equals(news.subList(0, both)) && (news.size() <= its.size() || w.below);
    }
}
