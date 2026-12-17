package com.pocketai.app;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * A message notification that was scheduled before the app was closed. The page decides, as it goes to the
 * background, who would text next and when; this shows the notification at that time. The message itself is
 * written when the app is opened, dated to this moment.
 */
public class NoteReceiver extends BroadcastReceiver {
    static final String CHANNEL = "messages";
    static final int NOTE_ID = 77;

    /** Makes the channel. On Android 13+ the first channel made while the app is on screen is what brings up the permission question. */
    static void channel(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            Object ch = Class.forName("android.app.NotificationChannel")
                    .getConstructor(String.class, CharSequence.class, int.class)
                    .newInstance(CHANNEL, "Messages", 3 /* IMPORTANCE_DEFAULT */);
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.getClass().getMethod("createNotificationChannel", ch.getClass()).invoke(nm, ch);
        } catch (Throwable ignored) { }
    }

    @Override
    public void onReceive(Context ctx, Intent in) {
        try {
            String title = in.getStringExtra("title"), text = in.getStringExtra("text");
            if (title == null) title = "PocketAI";
            if (text == null) text = "New message";
            channel(ctx);
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                b = (Notification.Builder) Notification.Builder.class
                        .getConstructor(Context.class, String.class).newInstance(ctx, CHANNEL);
            } else {
                b = new Notification.Builder(ctx);
            }
            Intent open = new Intent(ctx, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(ctx, NOTE_ID, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | 0x04000000 /* FLAG_IMMUTABLE */);
            Notification n = b.setSmallIcon(android.R.drawable.stat_notify_chat)
                    .setContentTitle(title).setContentText(text)
                    .setContentIntent(pi).setAutoCancel(true).build();
            ((NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE)).notify(NOTE_ID, n);
        } catch (Throwable ignored) { }
    }
}
