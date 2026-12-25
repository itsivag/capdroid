package dev.apkbox.bridge;

import android.os.Binder;
import android.os.DeadObjectException;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import java.util.ArrayList;
import java.util.List;

/** Stands for a Binder object that lives in another app's process. */
final class Remote extends Binder {
    final Link link;
    final int id;
    private final List<DeathRecipient> mourners = new ArrayList<>();

    byte[] again;   // how to make this pending intent anew when its app has ended: see Widgets

    Remote(Link link, int id) {
        this.link = link;
        this.id = id;
    }

    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        return link.call(id, code, data, reply, flags);
    }

    @Override public String getInterfaceDescriptor() {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            return link.call(id, INTERFACE_TRANSACTION, data, reply, 0) ? reply.readString() : null;
        } catch (RemoteException e) {
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    @Override public boolean isBinderAlive() { return link.alive(); }

    @Override public boolean pingBinder() {
        Parcel data = Parcel.obtain(), reply = Parcel.obtain();
        try {
            return link.call(id, PING_TRANSACTION, data, reply, 0);
        } catch (RemoteException e) {
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    // Binder's own versions do nothing, because an object in the same process cannot outlive its caller.
    @Override public void linkToDeath(DeathRecipient recipient, int flags) {
        synchronized (mourners) {
            if (link.alive()) {
                mourners.add(recipient);
                link.keep(this);
                return;
            }
        }
        Link.<RuntimeException>sneak(new DeadObjectException()); // BinderProxy throws it here too; Binder declares nothing
    }

    @Override public boolean unlinkToDeath(DeathRecipient recipient, int flags) {
        synchronized (mourners) {
            boolean was = mourners.remove(recipient);
            if (mourners.isEmpty()) link.forget(this);
            return was;
        }
    }

    void died() {
        List<DeathRecipient> all;
        synchronized (mourners) {
            all = new ArrayList<>(mourners);
            mourners.clear();
        }
        for (DeathRecipient each : all) {
            try {
                each.binderDied(this);
            } catch (RuntimeException e) {
                Bridge.log("a death recipient failed", e);
            }
        }
    }
}
