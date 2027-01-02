package dev.apkbox.accounts.fixture;
import android.accounts.*;
import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

public class Authenticator extends Service {
    @Override public IBinder onBind(Intent intent) {
        return new AbstractAccountAuthenticator(this) {
            @Override public Bundle editProperties(AccountAuthenticatorResponse r, String type) { return new Bundle(); }
            @Override public Bundle addAccount(AccountAuthenticatorResponse r, String type, String token, String[] f, Bundle o) { return new Bundle(); }
            @Override public Bundle confirmCredentials(AccountAuthenticatorResponse r, Account a, Bundle o) { return new Bundle(); }
            @Override public Bundle getAuthToken(AccountAuthenticatorResponse r, Account a, String token, Bundle o) {
                Bundle value = new Bundle();
                value.putString(AccountManager.KEY_ACCOUNT_NAME, a.name);
                value.putString(AccountManager.KEY_ACCOUNT_TYPE, a.type);
                value.putString(AccountManager.KEY_AUTHTOKEN, "fixture-issued-token");
                return value;
            }
            @Override public String getAuthTokenLabel(String type) { return "Fixture"; }
            @Override public Bundle updateCredentials(AccountAuthenticatorResponse r, Account a, String token, Bundle o) { return new Bundle(); }
            @Override public Bundle hasFeatures(AccountAuthenticatorResponse r, Account a, String[] features) {
                Bundle result = new Bundle();
                result.putBoolean(AccountManager.KEY_BOOLEAN_RESULT, java.util.Arrays.equals(features, new String[] {"fixture-feature"}));
                return result;
            }
        }.getIBinder();
    }
}
