package com.pocketai.app;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Foreground service held for the length of a voice call, so the call keeps
 * going — microphone, connection and sound — while the user is in another
 * app or the screen is off. Started by the page (PocketShell.calling) while
 * the app is in front, which is what lets Android keep the microphone open
 * afterwards. Tapping its notification returns to the call.
 */
public class CallService extends Service {

    private static final String CHANNEL = "call";
    private static final int NOTE_ID = 42;
    /** Backstop: no call is left holding the phone awake longer than this. */
    private static final long MAX_MS = 4 * 60 * 60 * 1000L;

    private PowerManager.WakeLock lock;
    private final Handler handler = new Handler();
    private final Runnable expire = new Runnable() {
        @Override public void run() { stopSelf(); }
    };

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String who = intent != null ? intent.getStringExtra("who") : null;
        try {
            startForeground(NOTE_ID, buildNote(who));
        } catch (Throwable ignored) {
            // without the notification the call still runs while the app is
            // in front; don't crash over it
        }
        try {
            if (lock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pocketai:call");
                lock.setReferenceCounted(false);
            }
            lock.acquire(MAX_MS);
        } catch (Throwable ignored) { }
        handler.removeCallbacks(expire);
        handler.postDelayed(expire, MAX_MS);
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(expire);
        try { if (lock != null && lock.isHeld()) lock.release(); } catch (Throwable ignored) { }
        super.onDestroy();
    }

    /** Swiping the app away ends the call with it. */
    @Override
    public void onTaskRemoved(Intent rootIntent) { stopSelf(); }

    /** API 26 pieces go through reflection: this compiles against API 16 stubs. */
    private Notification buildNote(String who) throws Exception {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            Object ch = Class.forName("android.app.NotificationChannel")
                    .getConstructor(String.class, CharSequence.class, int.class)
                    .newInstance(CHANNEL, "Voice calls", 2 /* IMPORTANCE_LOW */);
            NotificationManager nm =
                    (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.getClass().getMethod("createNotificationChannel", ch.getClass())
                    .invoke(nm, ch);
            b = (Notification.Builder) Notification.Builder.class
                    .getConstructor(Context.class, String.class)
                    .newInstance(this, CHANNEL);
        } else {
            b = new Notification.Builder(this);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= 23 ? 0x04000000 /* FLAG_IMMUTABLE */ : 0);
        return b.setSmallIcon(android.R.drawable.stat_sys_phone_call)
                .setContentTitle(who != null && who.length() > 0 ? "On a call with " + who : "On a call")
                .setContentText("Tap to return to the call")
                .setContentIntent(PendingIntent.getActivity(this, 0, open, piFlags))
                .setOngoing(true)
                .build();
    }
}
