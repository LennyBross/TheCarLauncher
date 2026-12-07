package com.thecarlauncher.util;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Files sent from MYDS Telefon, in pieces ("file" messages: id, name, mime, i of n, base64 data, use).
 * When the last piece is in, the file goes where the unit's own apps find it:
 * pictures → Pictures/MYDS, music → Music/MYDS, video → Movies/MYDS, anything else → Download/MYDS,
 * and the media scanner is told. use = "car": a picture also becomes the car picture in every theme.
 * The phone gets "fileOk" or "fileErr" back.
 */
public final class FileIn {

    private FileIn() { }

    private static final long MAX = 200L * 1024 * 1024;   // one file
    private static final Map<String, Part> PARTS = new HashMap<>();

    private static final class Part {
        File tmp; FileOutputStream out; long size; int next;
    }

    public static synchronized void onChunk(Context c, JSONObject o) {
        String id = o.optString("id"), name = clean(o.optString("name", "dosya"));
        int i = o.optInt("i"), n = o.optInt("n", 1);
        try {
            Part p = PARTS.get(id);
            if (i == 0) {
                if (p != null) close(p);
                p = new Part();
                File dir = new File(c.getCacheDir(), "in"); dir.mkdirs();
                p.tmp = new File(dir, id.replaceAll("[^A-Za-z0-9_-]", "") + ".part");
                p.out = new FileOutputStream(p.tmp);
                PARTS.put(id, p);
            }
            if (p == null || i != p.next) throw new IllegalStateException("parça sırası bozuk (" + i + ")");
            byte[] b = Base64.decode(o.optString("data"), Base64.DEFAULT);
            p.size += b.length;
            if (p.size > MAX) throw new IllegalStateException("dosya 200 MB'tan büyük");
            p.out.write(b);
            p.next++;
            if (i < n - 1) return;
            p.out.close();
            PARTS.remove(id);
            File dest = place(c, p.tmp, name, o.optString("mime"));
            String use = o.optString("use");
            boolean car = false;
            if ("car".equals(use) && o.optString("mime").startsWith("image/") && dest.length() < 20 * 1024 * 1024) {
                byte[] all = read(dest);
                OwnCarPhoto.fromPhone(c, all);
                car = true;
            }
            PhoneLink.send(new JSONObject().put("t", "fileOk").put("id", id).put("name", name)
                    .put("path", dest.getAbsolutePath()).put("car", car));
            toast(c, (car ? "Araç görseli güncellendi: " : "Telefondan geldi: ") + name);
            try { EventLog.add("LINK", "info", "telefondan dosya: " + name + " (" + (dest.length() / 1024) + " KB)"); } catch (Throwable ignored) { }
        } catch (Throwable e) {
            Part p = PARTS.remove(id);
            if (p != null) { close(p); p.tmp.delete(); }
            try { PhoneLink.send(new JSONObject().put("t", "fileErr").put("id", id).put("name", name).put("err", String.valueOf(e.getMessage()))); } catch (Throwable ignored) { }
        }
    }

    private static File place(Context c, File tmp, String name, String mime) throws Exception {
        String sub = mime.startsWith("image/") ? Environment.DIRECTORY_PICTURES
                : mime.startsWith("audio/") ? Environment.DIRECTORY_MUSIC
                : mime.startsWith("video/") ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_DOWNLOADS;
        File dir = new File(Environment.getExternalStoragePublicDirectory(sub), "MYDS");
        if (!dir.isDirectory() && !dir.mkdirs()) dir = new File(c.getExternalFilesDir(null), "Gelen");
        dir.mkdirs();
        File dest = new File(dir, name);
        int dot = name.lastIndexOf('.');
        for (int k = 2; dest.exists(); k++)
            dest = new File(dir, dot > 0 ? name.substring(0, dot) + " (" + k + ")" + name.substring(dot) : name + " (" + k + ")");
        if (!tmp.renameTo(dest)) {   // another volume: copy
            FileInputStream in = new FileInputStream(tmp); FileOutputStream out = new FileOutputStream(dest);
            byte[] buf = new byte[65536]; int r;
            try { while ((r = in.read(buf)) > 0) out.write(buf, 0, r); } finally { in.close(); out.close(); }
            tmp.delete();
        }
        MediaScannerConnection.scanFile(c, new String[]{dest.getAbsolutePath()}, new String[]{mime.isEmpty() ? null : mime}, null);
        return dest;
    }

    private static String clean(String n) {
        n = n.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (n.isEmpty() || n.startsWith(".")) n = "dosya" + n;
        return n.length() > 120 ? n.substring(n.length() - 120) : n;
    }

    private static byte[] read(File f) throws Exception {
        byte[] b = new byte[(int) f.length()];
        FileInputStream in = new FileInputStream(f);
        try { int o = 0, r; while (o < b.length && (r = in.read(b, o, b.length - o)) > 0) o += r; } finally { in.close(); }
        return b;
    }

    private static void close(Part p) { try { p.out.close(); } catch (Throwable ignored) { } }

    private static void toast(final Context c, final String s) {
        new Handler(Looper.getMainLooper()).post(new Runnable() { public void run() {
            try { Toast.makeText(c, s, Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) { }
        } });
    }

    static String sizeText(long b) { return b < 1024 * 1024 ? (b / 1024) + " KB" : String.format(Locale.US, "%.1f MB", b / 1048576.0); }
}
