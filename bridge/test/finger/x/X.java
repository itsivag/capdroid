package finger;

import android.os.Bundle;
import android.view.View;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.fragment.app.FragmentActivity;

/** The same through androidx.biometric, which most apps use. It asks when it opens, and at every tap. */
public class X extends FragmentActivity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        View all = new View(this);
        setContentView(all);
        Main.say("x can " + BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG));
        BiometricPrompt it = new BiometricPrompt(this, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
            @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) { Main.say("x passed " + result.getAuthenticationType()); }
            @Override public void onAuthenticationError(int code, CharSequence words) { Main.say("x error " + code + " " + words); }
        });
        BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder().setTitle("Log in").setNegativeButtonText("Use password").setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG).build();
        all.setOnClickListener(view -> it.authenticate(info));
        all.post(() -> it.authenticate(info));
    }
}
