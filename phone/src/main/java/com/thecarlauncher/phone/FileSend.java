package com.thecarlauncher.phone;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Base64;

import org.json.JSONObject;

import java.io.InputStream;
import java.util.List;

/**
 * Sends files the user picked to the unit in 192 KB pieces ("file" messages). The unit puts them where
 * its own apps see them (pictures, music, videos, downloads) and answers "fileOk" / "fileErr".
 * use = "car": a picture becomes the car picture in every theme too.
 * Progress and the last answer are kept in the link preferences for the page to show.
 */
final class FileSend {

    private FileSend() { }

    private static final int PIECE = 192 * 1024;
    static volatile boolean busy;

    static void send(final Context c, final List<Uri> uris, final String use) {
        if (busy) { status(c, "Önceki gönderim sürüyor, bitince tekrar dene."); return; }
        busy = true;
        new Thread(new Runnable() { public void run() {
            try {
                int k = 0;
                for (Uri u : uris) {
                    k++;
                    String name = "dosya", mime = c.getContentResolver().getType(u);
                    long size = -1;
                    Cursor q = c.getContentResolver().query(u, null, null, null, null);
                    if (q != null) {
                        try {
                            if (q.moveToFirst()) {
                                int ni = q.getColumnIndex(OpenableColumns.DISPLAY_NAME), si = q.getColumnIndex(OpenableColumns.SIZE);
                                if (ni >= 0 && q.getString(ni) != null) name = q.getString(ni);
                                if (si >= 0) size = q.getLong(si);
                            }
                        } finally { q.close(); }
                    }
                    if (mime == null) mime = "application/octet-stream";
                    if (size > 200L * 1024 * 1024) { status(c, name + ": 200 MB'tan büyük, gönderilmedi"); continue; }
                    InputStream in = c.getContentResolver().openInputStream(u);
                    if (in == null) continue;
                    java.io.File tmp = null;
                    if (size <= 0) {   // size unknown: copy it here first, so the pieces can be counted
                        tmp = new java.io.File(c.getCacheDir(), "send.tmp");
                        java.io.FileOutputStream o2 = new java.io.FileOutputStream(tmp);
                        byte[] b2 = new byte[65536]; int r2;
                        try { while ((r2 = in.read(b2)) > 0) o2.write(b2, 0, r2); } finally { o2.close(); in.close(); }
                        size = tmp.length();
                        in = new java.io.FileInputStream(tmp);
                    }
                    int n = (int) Math.max(1, (size + PIECE - 1) / PIECE);
                    String id = Long.toString(System.currentTimeMillis(), 36) + k;
                    try {
                        byte[] buf = new byte[PIECE];
                        int i = 0;
                        while (true) {
                            int got = 0, r;
                            while (got < PIECE && (r = in.read(buf, got, PIECE - got)) > 0) got += r;
                            boolean lastPiece = got < PIECE || i == n - 1;
                            if (got == 0 && i > 0) break;
                            JSONObject o = new JSONObject().put("t", "file").put("id", id).put("name", name).put("mime", mime)
                                    .put("use", use).put("i", i).put("n", lastPiece ? i + 1 : Math.max(n, i + 2))
                                    .put("data", Base64.encodeToString(buf, 0, got, Base64.NO_WRAP));
                            if (!LinkService.sendNow(o)) throw new IllegalStateException("teyp bağlı değil");
                            i++;
                            status(c, k + "/" + uris.size() + " · " + name + " · %" + Math.min(100, i * 100 / Math.max(1, n)));
                            if (lastPiece) break;
                        }
                    } finally { in.close(); if (tmp != null) tmp.delete(); }
                }
                status(c, uris.size() + " dosya gönderildi, teyp onayı bekleniyor…");
            } catch (Exception e) {
                status(c, "Gönderilemedi: " + e.getMessage());
            } finally { busy = false; }
        } }, "file-send").start();
    }

    static void status(Context c, String s) {
        LinkService.prefs(c).edit().putString("fileSt", s).putLong("fileAt", System.currentTimeMillis()).apply();
    }
}
