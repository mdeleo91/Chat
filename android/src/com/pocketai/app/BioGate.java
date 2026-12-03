package com.pocketai.app;

import android.app.Activity;
import android.content.DialogInterface;
import android.hardware.biometrics.BiometricPrompt;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.Executor;

/**
 * The system fingerprint / face sheet (BiometricPrompt, Android 9+), kept in
 * its own class so that older phones never load a class that mentions it.
 * Reports exactly one of: "ok", "cancel" (the user chose the password or
 * backed out) or "err:<why>" (nothing enrolled, locked out, no sensor).
 */
final class BioGate {
    interface Done { void result(String r); }

    private static CancellationSignal pending;

    static void ask(Activity a, final Done done) {
        final Handler main = new Handler(Looper.getMainLooper());
        Executor ex = new Executor() {
            @Override public void execute(Runnable r) { main.post(r); }
        };
        cancel();
        final CancellationSignal sig = new CancellationSignal();
        pending = sig;
        final boolean[] told = { false };
        final Done once = new Done() {
            @Override public void result(String r) {
                if (told[0]) return;
                told[0] = true;
                if (pending == sig) pending = null;
                done.result(r);
            }
        };
        BiometricPrompt p = new BiometricPrompt.Builder(a)
                .setTitle("Unlock PocketAI")
                .setNegativeButton("Use password", ex, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) { once.result("cancel"); }
                })
                .build();
        p.authenticate(sig, ex, new BiometricPrompt.AuthenticationCallback() {
            @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) {
                once.result("ok");
            }
            @Override public void onAuthenticationError(int code, CharSequence msg) {
                // 5 = cancelled by the app, 10 = by the user, 13 = negative button
                if (code == 5 || code == 10 || code == 13) once.result("cancel");
                else once.result("err:" + (msg == null ? "code " + code : msg.toString()));
            }
            // onAuthenticationFailed: a finger that didn't match. The sheet
            // stays up and lets them try again, so nothing is reported.
        });
    }

    static void cancel() {
        CancellationSignal s = pending;
        pending = null;
        if (s != null) try { s.cancel(); } catch (Throwable ignored) { }
    }

    private BioGate() { }
}
