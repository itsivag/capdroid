package android.service.credentials;
import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.ICancellationSignal;
import android.os.RemoteException;
public interface IBeginGetCredentialCallback extends IInterface {
    void onSuccess(BeginGetCredentialResponse response) throws RemoteException;
    void onFailure(String type, CharSequence message) throws RemoteException;
    void onCancellable(ICancellationSignal cancellation) throws RemoteException;
    abstract class Stub extends Binder implements IBeginGetCredentialCallback {
        @Override public IBinder asBinder() { return this; }
    }
}
