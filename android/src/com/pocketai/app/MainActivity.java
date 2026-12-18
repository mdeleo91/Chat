package com.pocketai.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.ViewGroup;

import android.view.WindowManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * PocketAI Android shell: a full-screen WebView hosting the bundled app
 * (assets/index.html). The page detects the platform from its query string;
 * external links (APK downloads, GitHub) open in the system browser.
 */
public class MainActivity extends Activity {

    private WebView web;

    /** Pending <input type="file"> callback, held while the picker is open. */
    private ValueCallback<Uri[]> filePicker;
    private static final int REQ_FILE = 7;
    private static final int REQ_CAM = 8;
    private static final int REQ_EXPORT = 11;
    private static final int REQ_IMPORT = 12;

    private void jsCall(final String js) {
        runOnUiThread(new Runnable() { @Override public void run() { try { web.loadUrl("javascript:" + js); } catch (Throwable ignored) { } } });
    }
    private static String jsStr(String s) {
        return "'" + String.valueOf(s).replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ").replace("\r", " ") + "'";
    }
    private static void wipe(File d) {
        File[] fs = d.listFiles();
        if (fs != null) for (File f : fs) { if (f.isDirectory()) wipe(f); else f.delete(); }
        d.delete();
    }
    private void exportTo(final Uri uri) {
        new Thread(new Runnable() {
            @Override public void run() {
                int n = 0;
                try {
                    java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(
                        new java.io.BufferedOutputStream(getContentResolver().openOutputStream(uri)));
                    try {
                        File[] fs = new File(getFilesDir(), "backup").listFiles();
                        byte[] buf = new byte[65536];
                        if (fs != null) for (File f : fs) {
                            String nm = f.getName();
                            // the current copy of everything; older generations stay on the phone
                            if (f.isDirectory() || nm.endsWith(".tmp") || nm.contains(".json.")) continue;
                            z.putNextEntry(new java.util.zip.ZipEntry(nm));
                            java.io.FileInputStream in = new java.io.FileInputStream(f);
                            try { int r; while ((r = in.read(buf)) > 0) z.write(buf, 0, r); } finally { in.close(); }
                            z.closeEntry(); n++;
                        }
                    } finally { z.close(); }
                    jsCall("window.bkExported&&bkExported(true," + n + ")");
                } catch (Throwable e) {
                    jsCall("window.bkExported&&bkExported(false," + jsStr(e.getClass().getSimpleName() + ": " + e.getMessage()) + ")");
                }
            }
        }).start();
    }
    private void importFrom(final Uri uri) {
        new Thread(new Runnable() {
            @Override public void run() {
                File stage = new File(getFilesDir(), "backup-import");
                try {
                    wipe(stage); stage.mkdirs();
                    int n = 0; boolean text = false;
                    java.util.zip.ZipInputStream z = new java.util.zip.ZipInputStream(
                        new java.io.BufferedInputStream(getContentResolver().openInputStream(uri)));
                    try {
                        java.util.zip.ZipEntry e; byte[] buf = new byte[65536];
                        while ((e = z.getNextEntry()) != null) {
                            if (e.isDirectory()) continue;
                            String nm = new File(e.getName()).getName().replaceAll("[^A-Za-z0-9._~-]", "_");
                            if (nm.length() == 0) continue;
                            FileOutputStream os = new FileOutputStream(new File(stage, nm));
                            try { int r; while ((r = z.read(buf)) > 0) os.write(buf, 0, r); } finally { os.close(); }
                            if (nm.startsWith("text-") && nm.endsWith(".json")) text = true;
                            n++;
                        }
                    } finally { z.close(); }
                    if (!text) { wipe(stage); jsCall("window.bkImported&&bkImported(false,'That file is not a PocketAI backup.')"); return; }
                    File cur = new File(getFilesDir(), "backup"), old = new File(getFilesDir(), "backup-before-import");
                    wipe(old);
                    if (cur.exists() && !cur.renameTo(old)) throw new java.io.IOException("could not set the current backup aside");
                    if (!stage.renameTo(cur)) { old.renameTo(cur); throw new java.io.IOException("could not put the imported backup in place"); }
                    jsCall("window.bkImported&&bkImported(true," + n + ")");
                } catch (Throwable e) {
                    wipe(stage);
                    jsCall("window.bkImported&&bkImported(false," + jsStr(e.getClass().getSimpleName() + ": " + e.getMessage()) + ")");
                }
            }
        }).start();
    }

    /** content:// address the camera app writes the shot to (PhotoProvider). */
    private static final Uri CAM_URI =
            Uri.parse("content://" + PhotoProvider.AUTHORITY + "/shot.jpg");

    /**
     * JS bridge (window.PocketShell). While a reply or photo is generating
     * the page asks the shell for two things, released the moment nothing is
     * pending: keepAwake holds the screen on so waiting in the app doesn't
     * dim into a lock, and working runs GenService as a foreground service
     * so the generation survives the screen locking or the user switching
     * apps — without it Android freezes the process and severs the
     * connection mid-reply.
     */
    public class Shell {
        /** Schedule one message notification for a time in the future; a later call replaces it. */
        @JavascriptInterface
        public String notifyAt(final double atMs, final String title, final String text) {
            try {
                NoteReceiver.channel(MainActivity.this);
                android.content.Intent in = new android.content.Intent(MainActivity.this, NoteReceiver.class);
                in.putExtra("title", title); in.putExtra("text", text);
                android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(MainActivity.this, NoteReceiver.NOTE_ID, in,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT | 0x04000000);
                android.app.AlarmManager am = (android.app.AlarmManager) getSystemService(ALARM_SERVICE);
                long at = (long) atMs;
                boolean done = false;
                if (android.os.Build.VERSION.SDK_INT >= 23) {
                    try {
                        android.app.AlarmManager.class.getMethod("setAndAllowWhileIdle", int.class, long.class, android.app.PendingIntent.class)
                                .invoke(am, android.app.AlarmManager.RTC_WAKEUP, at, pi);
                        done = true;
                    } catch (Throwable ignored) { }
                }
                if (!done) am.set(android.app.AlarmManager.RTC_WAKEUP, at, pi);
                return "ok";
            } catch (Throwable e) { return "err:" + e; }
        }

        @JavascriptInterface
        public void notifyCancel() {
            try {
                android.content.Intent in = new android.content.Intent(MainActivity.this, NoteReceiver.class);
                android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(MainActivity.this, NoteReceiver.NOTE_ID, in,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT | 0x04000000);
                ((android.app.AlarmManager) getSystemService(ALARM_SERVICE)).cancel(pi);
                ((android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(NoteReceiver.NOTE_ID);
            } catch (Throwable ignored) { }
        }

        /** Makes the notification channel while the app is on screen, which is when Android asks for permission. */
        @JavascriptInterface
        public void notifyReady() {
            runOnUiThread(new Runnable() { @Override public void run() { NoteReceiver.channel(MainActivity.this); } });
        }

        @JavascriptInterface
        public void keepAwake(final boolean on) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                }
            });
        }

        @JavascriptInterface
        public void working(final boolean on) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    Intent it = new Intent(MainActivity.this, GenService.class);
                    // startService throws if the app is already backgrounded
                    // (8.0+ limits) — generation always starts foreground, so
                    // that only races a same-moment switch-away; swallow it
                    try {
                        if (on) startService(it); else stopService(it);
                    } catch (Exception ignored) { }
                }
            });
        }

        /**
         * A voice call is on: CallService keeps the microphone, connection
         * and sound alive while the user is in another app or the screen is
         * off. Must be started while the app is in front.
         */
        /** Back had nothing left to close: put the app in the background, still running. */
        @JavascriptInterface
        public void leave() {
            runOnUiThread(new Runnable() {
                @Override public void run() { try { moveTaskToBack(true); } catch (Exception e) {} }
            });
        }

        /** Is the sound going to a headset (wired or Bluetooth) rather than the phone's own speaker? */
        @JavascriptInterface
        public boolean headset() {
            try {
                android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
                return am.isWiredHeadsetOn() || am.isBluetoothA2dpOn() || am.isBluetoothScoOn();
            } catch (Exception e) { return true; }
        }

        @JavascriptInterface
        public void calling(final boolean on, final String who) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    Intent it = new Intent(MainActivity.this, CallService.class);
                    try {
                        if (on) { it.putExtra("who", who); startService(it); }
                        else stopService(it);
                    } catch (Exception ignored) { }
                }
            });
        }

        /**
         * Saves a picture or video (a data: URL) into the phone's own gallery
         * — Pictures/PocketAI or Movies/PocketAI — where Google Photos and
         * every other gallery app picks it up. Returns "ok", "perm" (storage
         * access was needed and has just been asked for — tap again once
         * allowed) or "err:<why>".
         */
        @JavascriptInterface
        public String saveMedia(String dataUrl, String name) {
            try {
                Decoded d = decode(dataUrl);
                boolean video = d.mime.startsWith("video/");
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, d.mime);
                // MediaStore.MediaColumns.RELATIVE_PATH / IS_PENDING by name:
                // API 29 columns, newer than the API 16 stubs this compiles against
                if (Build.VERSION.SDK_INT >= 29) {
                    v.put("relative_path", (video ? "Movies" : "Pictures") + "/PocketAI");
                    v.put("is_pending", 1);
                }
                ContentResolver cr = getContentResolver();
                Uri coll = video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                                 : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                Uri item;
                try {
                    item = cr.insert(coll, v);
                } catch (SecurityException se) {
                    askStorage();
                    return "perm";
                }
                if (item == null) return "err:the gallery refused the file";
                OutputStream os = cr.openOutputStream(item);
                try { os.write(d.bytes); } finally { os.close(); }
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues done = new ContentValues();
                    done.put("is_pending", 0);
                    cr.update(item, done, null, null);
                }
                return "ok";
            } catch (SecurityException se) {
                askStorage();
                return "perm";
            } catch (Throwable t) {
                return "err:" + t.getClass().getSimpleName() + ": " + t.getMessage();
            }
        }

        /**
         * Opens the system share sheet with the picture or video, so it can go
         * to Google Photos, Drive, Files, a messaging app — anything that
         * takes one. The file is written to cache/share and served read-only
         * by PhotoProvider for the app that's chosen.
         */
        @JavascriptInterface
        public String shareMedia(String dataUrl, String name) {
            try {
                Decoded d = decode(dataUrl);
                File f = PhotoProvider.shareFile(MainActivity.this, name);
                FileOutputStream os = new FileOutputStream(f);
                try { os.write(d.bytes); } finally { os.close(); }
                final Uri u = Uri.parse("content://" + PhotoProvider.AUTHORITY + "/share/" + f.getName());
                final Intent it = new Intent(Intent.ACTION_SEND);
                it.setType(d.mime);
                it.putExtra(Intent.EXTRA_STREAM, u);
                it.setClipData(ClipData.newRawUri(name, u));
                it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        try {
                            Intent ch = Intent.createChooser(it, "Save or share");
                            ch.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            startActivity(ch);
                        } catch (Exception ignored) { }
                    }
                });
                return "ok";
            } catch (Throwable t) {
                return "err:" + t.getClass().getSimpleName() + ": " + t.getMessage();
            }
        }

        /**
         * Backup. A second copy of chats and pictures in the app's private
         * files: the WebView's own storage can be cleared or reset by the
         * system, and these files are not. Names are flattened to one folder.
         */
        private File bkFile(String name) {
            File d = new File(getFilesDir(), "backup");
            d.mkdirs();
            return new File(d, name.replaceAll("[^A-Za-z0-9._~-]", "_"));
        }
        @JavascriptInterface
        public String bkPut(String name, String data) {
            try {
                File f = bkFile(name), tmp = bkFile(name + ".tmp");
                FileOutputStream os = new FileOutputStream(tmp);
                try { os.write(data.getBytes("UTF-8")); os.getFD().sync(); } finally { os.close(); }
                if (f.exists()) {
                    if (name.startsWith("text-")) {
                        java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("yyyyMMdd");
                        String was = df.format(new java.util.Date(f.lastModified()));
                        File to;
                        // a copy far smaller than the one it replaces is suspect: the old one is set aside, not rotated away
                        if (f.length() > 20000 && tmp.length() < f.length() / 2) to = bkFile(name + ".keep" + System.currentTimeMillis());
                        // the last copy of each earlier day is kept for two weeks
                        else if (!was.equals(df.format(new java.util.Date()))) to = bkFile(name + ".d" + was);
                        else to = bkFile(name + ".prev");
                        to.delete(); f.renameTo(to);
                        bkPrune(name + ".d", 14); bkPrune(name + ".keep", 5);
                    } else f.delete();
                }
                return tmp.renameTo(f) ? "ok" : "err:could not replace the file";
            } catch (Throwable e) {
                return "err:" + e.getClass().getSimpleName() + ": " + e.getMessage();
            }
        }
        @JavascriptInterface
        public String bkGet(String name) {
            try {
                File f = bkFile(name);
                if (!f.exists()) return null;
                byte[] buf = new byte[(int) f.length()];
                java.io.FileInputStream in = new java.io.FileInputStream(f);
                try { int n = 0; while (n < buf.length) { int r = in.read(buf, n, buf.length - n); if (r < 0) break; n += r; } }
                finally { in.close(); }
                return new String(buf, "UTF-8");
            } catch (Throwable e) {
                return null;
            }
        }
        @JavascriptInterface
        public String bkList() {
            StringBuilder sb = new StringBuilder("[");
            File[] fs = new File(getFilesDir(), "backup").listFiles();
            if (fs != null) for (File f : fs) {
                if (f.isDirectory() || f.getName().endsWith(".tmp")) continue;
                if (sb.length() > 1) sb.append(',');
                sb.append("{\"n\":\"").append(f.getName()).append("\",\"s\":").append(f.length())
                  .append(",\"t\":").append(f.lastModified()).append('}');
            }
            return sb.append(']').toString();
        }
        /** Keep the newest n files whose name starts with this, drop the rest. */
        private void bkPrune(String prefix, int n) {
            String p = prefix.replaceAll("[^A-Za-z0-9._~-]", "_");
            File[] fs = new File(getFilesDir(), "backup").listFiles();
            if (fs == null) return;
            List<File> hit = new ArrayList<File>();
            for (File f : fs) if (f.getName().startsWith(p)) hit.add(f);
            while (hit.size() > n) {
                File old = hit.get(0);
                for (File f : hit) if (f.lastModified() < old.lastModified()) old = f;
                old.delete(); hit.remove(old);
            }
        }
        /** A removed picture goes to a bin for 30 days, so a wrong clean-up can be undone. */
        @JavascriptInterface
        public void bkDel(String name) {
            try {
                File f = bkFile(name);
                if (!f.exists()) return;
                File bin = new File(new File(getFilesDir(), "backup"), "trash");
                bin.mkdirs();
                File to = new File(bin, f.getName());
                to.delete();
                if (f.renameTo(to)) to.setLastModified(System.currentTimeMillis()); else f.delete();
                File[] old = bin.listFiles();
                long cut = System.currentTimeMillis() - 30L * 24 * 3600 * 1000;
                if (old != null) for (File o : old) if (o.lastModified() < cut) o.delete();
            } catch (Throwable ignored) { }
        }
        /** Bring a binned picture back; true if it was there. */
        @JavascriptInterface
        public boolean bkUndel(String name) {
            try {
                File f = bkFile(name);
                File from = new File(new File(new File(getFilesDir(), "backup"), "trash"), f.getName());
                return from.exists() && from.renameTo(f);
            } catch (Throwable e) { return false; }
        }
        /** Erase everything: the backup goes too. */
        @JavascriptInterface
        public void bkWipe() {
            wipe(new File(getFilesDir(), "backup"));
            wipe(new File(getFilesDir(), "backup-import"));
            wipe(new File(getFilesDir(), "backup-before-import"));
        }
        /** Save the whole backup as one zip the user chooses a place for. */
        @JavascriptInterface
        public void bkExport() {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    try {
                        Intent it = new Intent("android.intent.action.CREATE_DOCUMENT");
                        it.addCategory("android.intent.category.OPENABLE");
                        it.setType("application/zip");
                        it.putExtra("android.intent.extra.TITLE", "PocketAI-backup-" +
                            new java.text.SimpleDateFormat("yyyy-MM-dd").format(new java.util.Date()) + ".zip");
                        startActivityForResult(it, REQ_EXPORT);
                    } catch (Throwable e) { jsCall("window.bkExported&&bkExported(false," + jsStr(String.valueOf(e.getMessage())) + ")"); }
                }
            });
        }
        /** Pick a zip made by bkExport and put it in place of the backup. */
        @JavascriptInterface
        public void bkImport() {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    try {
                        Intent it = new Intent("android.intent.action.OPEN_DOCUMENT");
                        it.addCategory("android.intent.category.OPENABLE");
                        it.setType("*/*");
                        startActivityForResult(it, REQ_IMPORT);
                    } catch (Throwable e) { jsCall("window.bkImported&&bkImported(false," + jsStr(String.valueOf(e.getMessage())) + ")"); }
                }
            });
        }
        /** Room left on the phone, in bytes. */
        @JavascriptInterface
        public double freeSpace() {
            try { return (double) getFilesDir().getUsableSpace(); } catch (Throwable e) { return -1; }
        }

        /**
         * App lock. secure(true) keeps the app out of screenshots and blanks
         * its card in the recent-apps list, so a locked app shows nothing.
         */
        @JavascriptInterface
        public void secure(final boolean on) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                    else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
                }
            });
        }

        /** Whether this phone can show the fingerprint / face sheet at all. */
        @JavascriptInterface
        public boolean bioCan() {
            if (Build.VERSION.SDK_INT < 28) return false;
            try {
                android.content.pm.PackageManager pm = getPackageManager();
                return pm.hasSystemFeature("android.hardware.fingerprint")
                    || pm.hasSystemFeature("android.hardware.biometrics.face")
                    || pm.hasSystemFeature("android.hardware.biometrics.iris");
            } catch (Throwable t) { return false; }
        }

        /**
         * Shows the system fingerprint sheet. The answer comes back to the
         * page as window.__bio("ok" | "cancel" | "err:why").
         */
        @JavascriptInterface
        public void bioAsk() {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (Build.VERSION.SDK_INT < 28) { bioTell("err:needs Android 9 or newer"); return; }
                    try {
                        BioGate.ask(MainActivity.this, new BioGate.Done() {
                            @Override public void result(String r) { bioTell(r); }
                        });
                    } catch (Throwable t) {
                        bioTell("err:" + t.getClass().getSimpleName());
                    }
                }
            });
        }
    }

    private void bioTell(String r) {
        if (web == null) return;
        String safe = r.replace("\\", " ").replace("'", " ").replace("\n", " ");
        web.loadUrl("javascript:window.__bio&&window.__bio('" + safe + "')");
    }

    /** a data: URL split into its type and bytes */
    private static class Decoded { String mime; byte[] bytes; }
    private static Decoded decode(String dataUrl) {
        int comma = dataUrl.indexOf(',');
        if (!dataUrl.startsWith("data:") || comma < 0) throw new IllegalArgumentException("not a data URL");
        String head = dataUrl.substring(5, comma);
        Decoded d = new Decoded();
        int semi = head.indexOf(';');
        d.mime = (semi >= 0 ? head.substring(0, semi) : head);
        if (d.mime.length() == 0) d.mime = "image/jpeg";
        d.bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT);
        return d;
    }

    /**
     * Android 9 and older (and some 10s running this targetSdk-28 app in
     * legacy storage mode) need storage permission to add to the gallery.
     * requestPermissions is API 23, newer than the stubs — called by
     * reflection; minSdk is 24 so it always exists at runtime.
     */
    /** The page's microphone request, held while Android's own dialog is open. */
    private android.webkit.PermissionRequest micRequest;
    private static final int REQ_MIC = 10;

    private boolean hasMic() {
        try {
            Object r = android.content.Context.class.getMethod("checkSelfPermission", String.class)
                .invoke(this, "android.permission.RECORD_AUDIO");
            return r instanceof Integer && ((Integer) r) == 0;
        } catch (Throwable t) { return false; }
    }

    private static void grantMic(android.webkit.PermissionRequest request) {
        try { request.grant(new String[]{"android.webkit.resource.AUDIO_CAPTURE"}); }
        catch (Throwable ignored) { }
    }

    /**
     * Activity.onRequestPermissionsResult (API 23). Not in the API 16 stubs,
     * so there is no @Override — the matching signature is what makes the
     * framework call it.
     */
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode != REQ_MIC || micRequest == null) return;
        android.webkit.PermissionRequest r = micRequest;
        micRequest = null;
        if (hasMic()) grantMic(r); else r.deny();
    }

    private void askStorage() {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                try {
                    Activity.class.getMethod("requestPermissions", String[].class, int.class)
                        .invoke(MainActivity.this,
                            new String[]{"android.permission.WRITE_EXTERNAL_STORAGE"}, 9);
                } catch (Throwable ignored) { }
            }
        });
    }

    /**
     * The card in the recent-apps list shows nothing of the app. Unlike
     * FLAG_SECURE this leaves screenshots working. Android 13 and later;
     * called by name because the build's android.jar predates it.
     */
    private void hideFromRecents() {
        if (android.os.Build.VERSION.SDK_INT < 33) return;
        try {
            android.app.Activity.class.getMethod("setRecentsScreenshotEnabled", boolean.class).invoke(this, false);
        } catch (Throwable e) { }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTheme(android.R.style.Theme_DeviceDefault_NoActionBar);
        hideFromRecents();
        buildWebView(null);
    }

    /**
     * Creates the WebView and loads the app. Called at startup and again after
     * the renderer process dies — a dead WebView can never be reused, so
     * recovery means throwing it away and building a fresh one.
     *
     * @param crashReason null on a normal start, otherwise passed to the page
     *                    as ?rcrash= so it can log the crash and stop
     *                    re-loading whatever model killed it.
     */
    private void buildWebView(String crashReason) {
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);           // localStorage for chats/memories
        s.setAllowFileAccess(true);
        // Allow the file:// page to fetch the update manifest from raw.githubusercontent.com
        s.setAllowUniversalAccessFromFileURLs(true);
        web.addJavascriptInterface(new Shell(), "PocketShell");

        // Without a WebChromeClient, WebView suppresses JS dialogs entirely —
        // confirm() returns false, breaking the 18+ gate and delete/wipe flows.
        // It also has to forward <input type="file"> to the system picker, or
        // choosing a contact photo silently does nothing.
        web.setWebChromeClient(new WebChromeClient() {
            /**
             * Voice calls: the page asks for the microphone. Only audio
             * capture is ever granted, and only once Android itself has
             * given the app the microphone — if it hasn't yet, the request
             * is parked while the system dialog is up.
             */
            @Override
            public void onPermissionRequest(final android.webkit.PermissionRequest request) {
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        boolean audio = false;
                        for (String r : request.getResources())
                            if ("android.webkit.resource.AUDIO_CAPTURE".equals(r)) audio = true;
                        if (!audio) { request.deny(); return; }
                        if (hasMic()) { grantMic(request); return; }
                        if (micRequest != null) micRequest.deny();
                        micRequest = request;
                        try {
                            Activity.class.getMethod("requestPermissions", String[].class, int.class)
                                .invoke(MainActivity.this,
                                    new String[]{"android.permission.RECORD_AUDIO"}, REQ_MIC);
                        } catch (Throwable t) { micRequest = null; request.deny(); }
                    }
                });
            }

            @Override
            public boolean onShowFileChooser(WebView view,
                                             ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (filePicker != null) filePicker.onReceiveValue(null);
                filePicker = callback;
                // capture attribute on the input => the page wants the camera
                boolean capture = false;
                try { capture = params.isCaptureEnabled(); } catch (Throwable ignored) { }
                if (capture && startCamera()) return true;
                try {
                    Intent it = params.createIntent();
                    // <input type="file" multiple>: the framework's intent may
                    // or may not carry the multi-select extra depending on the
                    // WebView build, so it is set here whenever the page asked
                    // for more than one picture (the Pose library does)
                    boolean multi = false;
                    try { multi = params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE; }
                    catch (Throwable ignored) { }
                    // Intent.EXTRA_ALLOW_MULTIPLE by value: the constant is API 18,
                    // newer than the API 16 stub jar this compiles against
                    if (multi) it.putExtra("android.intent.extra.ALLOW_MULTIPLE", true);
                    // accept="image/*,video/*": the framework's intent takes only the
                    // FIRST type, so the picker showed photos and never a video. With
                    // more than one type the picker is opened wide and told the list.
                    // (Intent.EXTRA_MIME_TYPES by value: API 19, newer than the stub jar.)
                    try {
                        String[] acc = params.getAcceptTypes();
                        java.util.ArrayList<String> types = new java.util.ArrayList<String>();
                        if (acc != null) for (String a : acc) {
                            if (a == null) continue;
                            for (String t : a.split(",")) { t = t.trim(); if (t.indexOf('/') > 0) types.add(t); }
                        }
                        if (types.size() > 1) {
                            it.setType("*/*");
                            it.putExtra("android.intent.extra.MIME_TYPES", types.toArray(new String[0]));
                        }
                    } catch (Throwable ignored) { }
                    startActivityForResult(it, REQ_FILE);
                    return true;
                } catch (Exception e) {
                    // no picker on the device — let the page know rather than
                    // leaving it waiting on a callback that never fires
                    filePicker = null;
                    return false;
                }
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url.startsWith("file:")) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception ignored) { }
                return true;
            }

            /**
             * The renderer process died — almost always Android's low-memory
             * killer reclaiming it while WebLLM holds a multi-gigabyte model in
             * GPU memory. Without this override the framework tears down the
             * whole app process, which is what a user sees as "the app
             * crashed". Returning true keeps the app alive so we can rebuild
             * the WebView in place and tell the page what happened.
             *
             * No @Override: the API 16 stubs this module compiles against
             * predate the method (added in API 26). The signature still matches
             * the framework's, so it overrides at runtime on 8.0+; on 7.x it is
             * simply never called and the old behaviour applies.
             */
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // didCrash() false => the system killed it, i.e. out of memory.
                boolean didCrash = true;
                if (Build.VERSION.SDK_INT >= 26 && detail != null) didCrash = detail.didCrash();

                if (web != null) {
                    ViewGroup parent = (ViewGroup) web.getParent();
                    if (parent != null) parent.removeView(web);
                    web.destroy();
                    web = null;
                }
                buildWebView(didCrash ? "crash" : "oom");
                return true;
            }
        });

        setContentView(web);
        String url = "file:///android_asset/index.html?platform=apk&vc="
                + BuildVersion.CODE + "&vn=" + BuildVersion.NAME;
        if (crashReason != null) url += "&rcrash=" + crashReason;
        web.loadUrl(url);
    }

    /**
     * Fires the system camera pointed at PhotoProvider's one file. EXTRA_OUTPUT
     * isn't covered by intent grant flags (it's an extra, not the data URI), so
     * write access is granted per-package to every activity that could handle
     * the intent. Returns false — falling back to the normal picker — if no
     * camera app exists or the intent can't start.
     */
    private boolean startCamera() {
        try {
            PhotoProvider.shot(this).delete();     // no stale frame if cancelled
            Intent it = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            it.putExtra(MediaStore.EXTRA_OUTPUT, CAM_URI);
            List<ResolveInfo> cams = getPackageManager().queryIntentActivities(it, 0);
            if (cams.isEmpty()) return false;
            for (ResolveInfo ri : cams)
                grantUriPermission(ri.activityInfo.packageName, CAM_URI,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                      | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            startActivityForResult(it, REQ_CAM);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Turns the picker's result into the URI list the page expects. The
     * framework's FileChooserParams.parseResult reads only the intent's data
     * URI — and a multi-select picker returns its choices in clipData with
     * the data URI empty, so parseResult answered null and the page never
     * heard back: no cards, no toast, nothing logged. clipData first, then
     * the single data URI, then parseResult as the last word; null on cancel
     * so the input isn't left waiting.
     */
    private static Uri[] pickedUris(int resultCode, Intent data) {
        if (resultCode != RESULT_OK || data == null) return null;
        ClipData clip = data.getClipData();
        if (clip != null && clip.getItemCount() > 0) {
            List<Uri> uris = new ArrayList<Uri>();
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null) uris.add(u);
            }
            if (!uris.isEmpty()) return uris.toArray(new Uri[uris.size()]);
        }
        if (data.getData() != null) return new Uri[]{data.getData()};
        return WebChromeClient.FileChooserParams.parseResult(resultCode, data);
    }

    /** Hands the chosen image(s) back to the waiting page. */
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_EXPORT || requestCode == REQ_IMPORT) {
            String fn = requestCode == REQ_EXPORT ? "bkExported" : "bkImported";
            if (resultCode != RESULT_OK || data == null || data.getData() == null) { jsCall("window." + fn + "&&" + fn + "(false,'')"); return; }
            if (requestCode == REQ_EXPORT) exportTo(data.getData()); else importFrom(data.getData());
            return;
        }
        if (requestCode == REQ_FILE) {
            if (filePicker != null) {
                filePicker.onReceiveValue(pickedUris(resultCode, data));
                filePicker = null;
            }
            return;
        }
        if (requestCode == REQ_CAM) {
            if (filePicker != null) {
                boolean ok = resultCode == RESULT_OK && PhotoProvider.shot(this).length() > 0;
                filePicker.onReceiveValue(ok ? new Uri[]{CAM_URI} : null);
                filePicker = null;
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onBackPressed() {
        /* the app is one page, so "back" is the page's to answer: it closes the
           screen on top and says whether it did. Only at the first screen does
           the app step aside — and it steps aside, it does not shut down. */
        if (web == null) { super.onBackPressed(); return; }
        try {
            web.loadUrl("javascript:void((function(){var h=false;try{h=!!(window.pocketBack&&window.pocketBack());}catch(e){}" +
                "if(!h&&window.PocketShell&&PocketShell.leave)PocketShell.leave();})())");
        } catch (Throwable e) { moveTaskToBack(true); }
    }
}
