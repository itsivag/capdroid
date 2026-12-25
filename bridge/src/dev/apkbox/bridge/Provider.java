package dev.apkbox.bridge;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;

/**
 * Stands in front of one of this app's content providers. A call to a provider states the caller's uid, and Android
 * refuses it unless that is the uid that calls. Every app here believes its uid is 10000, so this puts in the one that
 * the other apps know it by.
 */
final class Provider extends Binder {
    private final IBinder real;
    Provider(IBinder real) { this.real = real; }

    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        Link caller = Link.current.get();
        if (caller != null && code < LAST_CALL_TRANSACTION) {
            data.enforceInterface("android.content.IContentProvider");
            // Then comes the AttributionSource: its size, pid and uid.
            int at = data.dataPosition();
            if (data.dataAvail() >= 12 && data.readInt() > 0 && data.readInt() == caller.pid && data.readInt() == Process.myUid()) {
                data.setDataPosition(at + 8);
                data.writeInt(caller.uid);
            }
            data.setDataPosition(0);
        }
        return real.transact(code, data, reply, flags);
    }
}
