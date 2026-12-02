package com.pocketai.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * The smallest possible camera-output provider: it serves exactly one path,
 * cache/cam/shot.jpg. The system camera app writes the full-size photo here
 * (EXTRA_OUTPUT must be a content:// URI on targetSdk 24+, and the usual
 * androidx FileProvider needs a compiled XML resource this build can't
 * produce — see android/README.md), then the WebView reads it back to hand
 * to the page's file input.
 */
public class PhotoProvider extends ContentProvider {

    static final String AUTHORITY = "com.pocketai.app.photos";

    static File shot(android.content.Context ctx) {
        File dir = new File(ctx.getCacheDir(), "cam");
        dir.mkdirs();
        return new File(dir, "shot.jpg");
    }

    /**
     * Second job: content://…/share/<name> serves a file written to
     * cache/share for the system share sheet ("Share…" on a photo or video),
     * read-only. Names are reduced to a safe charset so a path can't climb
     * out of that folder.
     */
    static File shareFile(android.content.Context ctx, String name) {
        File dir = new File(ctx.getCacheDir(), "share");
        dir.mkdirs();
        File[] old = dir.listFiles();          // only the latest share is kept
        if (old != null) for (File f : old) f.delete();
        return new File(dir, safe(name));
    }
    private static String safe(String n) {
        String s = (n == null ? "" : n).replaceAll("[^A-Za-z0-9._-]", "_");
        if (s.length() == 0 || s.startsWith(".")) s = "file" + s;
        return s;
    }
    private File shared(Uri uri) {
        String p = uri.getPath();
        if (p == null || !p.startsWith("/share/")) return null;
        return new File(new File(getContext().getCacheDir(), "share"), safe(p.substring(7)));
    }

    @Override public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File sh = shared(uri);
        if (sh != null) return ParcelFileDescriptor.open(sh, ParcelFileDescriptor.MODE_READ_ONLY);
        int m = "r".equals(mode)
                ? ParcelFileDescriptor.MODE_READ_ONLY
                : ParcelFileDescriptor.MODE_WRITE_ONLY
                  | ParcelFileDescriptor.MODE_CREATE
                  | ParcelFileDescriptor.MODE_TRUNCATE;
        return ParcelFileDescriptor.open(shot(getContext()), m);
    }

    @Override public String getType(Uri uri) {
        File sh = shared(uri);
        if (sh != null) {
            String n = sh.getName().toLowerCase();
            if (n.endsWith(".png")) return "image/png";
            if (n.endsWith(".webp")) return "image/webp";
            if (n.endsWith(".mp4")) return "video/mp4";
            if (n.endsWith(".webm")) return "video/webm";
        }
        return "image/jpeg";
    }

    /** name and size, which most share targets ask for before reading */
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
        File sh = shared(u);
        if (sh == null) return null;
        MatrixCursor c = new MatrixCursor(new String[]{"_display_name", "_size"});
        c.addRow(new Object[]{sh.getName(), sh.length()});
        return c;
    }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
