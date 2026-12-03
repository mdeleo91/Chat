package android.hardware.biometrics;

import android.content.Context;
import android.content.DialogInterface;
import android.os.CancellationSignal;
import java.util.concurrent.Executor;

/** Compile-time stub (API 28). Never dexed; the framework class is used at runtime. */
public class BiometricPrompt {
    public static class AuthenticationResult { }
    public static abstract class AuthenticationCallback {
        public void onAuthenticationError(int errorCode, CharSequence errString) { }
        public void onAuthenticationHelp(int helpCode, CharSequence helpString) { }
        public void onAuthenticationSucceeded(AuthenticationResult result) { }
        public void onAuthenticationFailed() { }
    }
    public static class Builder {
        public Builder(Context context) { }
        public Builder setTitle(CharSequence title) { return this; }
        public Builder setSubtitle(CharSequence subtitle) { return this; }
        public Builder setNegativeButton(CharSequence text, Executor executor,
                                         DialogInterface.OnClickListener listener) { return this; }
        public BiometricPrompt build() { return null; }
    }
    public void authenticate(CancellationSignal cancel, Executor executor,
                             AuthenticationCallback callback) { }
}
