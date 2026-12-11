package com.thecarlauncher.phone;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.zip.GZIPInputStream;

/** Puts together a drive recording sent by MyDS in pieces and saves it into the phone's Downloads/MyDS. */
final class TripSave {
    private static String name = "";
    private static StringBuilder buf;
    private static int next;

    static synchronized void piece(Context c, String n, int i, int count, String data) {
        if (i == 0 || !n.equals(name)) { name = n; buf = new StringBuilder(); next = 0; }
        if (i != next || buf == null) return;   // a piece was lost: wait for the next full send
        buf.append(data);
        next++;
        if (next < count) return;
        try {
            byte[] gz = android.util.Base64.decode(buf.toString(), android.util.Base64.NO_WRAP);
            byte[] txt = gunzip(gz);
            String where = save(c, n, txt);
            if (n.startsWith("MyDS-paket")) LinkService.prefs(c).edit().putString("paket", n).putString("paketUri", where).putLong("paketAt", System.currentTimeMillis()).apply();
            else LinkService.prefs(c).edit().putString("trip", n).putString("tripUri", where).putLong("tripAt", System.currentTimeMillis()).apply();
        } catch (Exception e) {
            LinkService.prefs(c).edit().putString("trip", "HATA: " + e.getMessage()).apply();
        }
        buf = null;
    }

    private static byte[] gunzip(byte[] gz) throws Exception {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        try (GZIPInputStream z = new GZIPInputStream(new ByteArrayInputStream(gz))) {
            byte[] b = new byte[16384]; int r;
            while ((r = z.read(b)) > 0) o.write(b, 0, r);
        }
        return o.toByteArray();
    }

    private static String save(Context c, String n, byte[] data) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, n);
            v.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
            v.put(MediaStore.Downloads.RELATIVE_PATH, "Download/MyDS");
            Uri u = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (u == null) throw new Exception("İndirilenler'e yazılamadı");
            try (OutputStream o = c.getContentResolver().openOutputStream(u)) { o.write(data); }
            return u.toString();
        }
        File f = new File(c.getExternalFilesDir(null), n);
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(data); }
        return Uri.fromFile(f).toString();
    }
}
