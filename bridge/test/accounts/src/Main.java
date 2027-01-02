package dev.apkbox.accounts.fixture;
import android.accounts.*;
import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

public class Main extends Activity {
    private int passed, failed;
    private final String type = "dev.apkbox.accounts.fixture";
    private final Account account = new Account("fixture", type);
    private void check(String name, boolean value) {
        if (value) passed++; else failed++;
        Log.i("ACCOUNTTEST", (value ? "pass " : "FAIL ") + name);
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        TextView view = new TextView(this);
        view.setText("Account fixture");
        setContentView(view);
        new Thread(() -> {
            try {
                AccountManager manager = getSystemService(AccountManager.class);
                if ("write".equals(getIntent().getStringExtra("phase"))) {
                    check("declared authenticator discovered", Arrays.stream(manager.getAuthenticatorTypes()).anyMatch(a -> a.type.equals(type)));
                    Bundle extras = new Bundle();
                    extras.putString("fixture-key", "fixture-data");
                    check("owner can add account", manager.addAccountExplicitly(account, "fixture-initial", extras));
                    check("duplicate rejected", !manager.addAccountExplicitly(account, "fixture-other", null));
                    check("account visible to owner", Arrays.asList(manager.getAccountsByType(type)).contains(account));
                    manager.setAuthToken(account, "fixture-kind", "fixture-old-token");
                    manager.setPassword(account, "fixture-password");
                    check("password change invalidates cached token", manager.peekAuthToken(account, "fixture-kind") == null);
                    manager.setAuthToken(account, "fixture-kind", "fixture-cached-token");
                    check("unrelated app not visible by default", manager.getAccountVisibility(account, "other.fixture") == AccountManager.VISIBILITY_NOT_VISIBLE);
                    check("explicit account visibility", manager.setAccountVisibility(account, "other.fixture", AccountManager.VISIBILITY_VISIBLE));
                    boolean blocked = false;
                    try { manager.addAccountExplicitly(new Account("not-real", "com.google"), "not-a-password", null); }
                    catch (SecurityException e) { blocked = true; }
                    check("cannot claim Google account type", blocked);
                    check("real authenticator feature callback", manager.hasFeatures(account, new String[] {"fixture-feature"}, null, null).getResult(10, TimeUnit.SECONDS));
                    Bundle token = manager.getAuthToken(account, "fixture-server", new Bundle(), false, null, null).getResult(10, TimeUnit.SECONDS);
                    check("authenticator supplies token", "fixture-issued-token".equals(token.getString(AccountManager.KEY_AUTHTOKEN)));
                } else {
                    check("account persisted", Arrays.asList(manager.getAccountsByType(type)).contains(account));
                    check("password persisted", "fixture-password".equals(manager.getPassword(account)));
                    check("user data persisted", "fixture-data".equals(manager.getUserData(account, "fixture-key")));
                    check("cache persisted", "fixture-cached-token".equals(manager.peekAuthToken(account, "fixture-kind")));
                    check("visibility persisted", manager.getAccountVisibility(account, "other.fixture") == AccountManager.VISIBILITY_VISIBLE);
                    check("remove account", manager.removeAccountExplicitly(account));
                    check("removed account absent", manager.getAccountsByType(type).length == 0);
                }
            } catch (Throwable e) {
                failed++;
                Log.i("ACCOUNTTEST", "FAIL " + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
            Log.i("ACCOUNTTEST", "done " + passed + " " + failed);
            runOnUiThread(this::finish);
        }).start();
    }
}
