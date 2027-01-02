package android.accounts;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.IInterface;
import android.os.RemoteException;
public interface IAccountAuthenticatorResponse extends IInterface {
    void onResult(Bundle result) throws RemoteException;
    void onRequestContinued() throws RemoteException;
    void onError(int code, String message) throws RemoteException;
    abstract class Stub extends Binder implements IAccountAuthenticatorResponse {
        @Override public IBinder asBinder() { return this; }
    }
}
