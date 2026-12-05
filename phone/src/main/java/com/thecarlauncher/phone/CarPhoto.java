package com.thecarlauncher.phone;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * The owner's car picture on the phone's vehicle card. It comes from the unit (the cut-out side
 * photo the owner put on the USB stick) or is picked on the phone; it stays in the app's files.
 */
final class CarPhoto {
    private CarPhoto() {}

    private static File file(Context c) { return new File(c.getFilesDir(), "car.png"); }

    static String data(Context c) {
        File f = file(c);
        if (!f.exists()) return "";
        try {
            InputStream in = new java.io.FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[16384]; int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            return "data:image/png;base64," + Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
        } catch (Exception e) { return ""; }
    }

    /** From the unit: base64 PNG; kept unless the owner picked one on the phone. */
    static void fromUnit(Context c, String b64) {
        if (LinkService.prefs(c).getBoolean("carPicked", false)) return;
        try {
            byte[] png = Base64.decode(b64, Base64.DEFAULT);
            if (png.length < 100 || png.length > 8_000_000) return;
            FileOutputStream fo = new FileOutputStream(file(c)); fo.write(png); fo.close();
        } catch (Exception ignored) { }
    }

    /** The picked photo goes to the unit, which uses it as the car picture in every theme. */
    static void sendToUnit(Context c) {
        if (!LinkService.prefs(c).getBoolean("carPicked", false)) return;
        String d = data(c);
        if (d.isEmpty()) return;
        try { LinkService.send(new org.json.JSONObject().put("t", "carPhoto").put("png", d.substring(d.indexOf(',') + 1))); } catch (Exception ignored) { }
    }

    /** Picked on the phone: scaled to 1200 px, PNG keeps a transparent background. */
    static boolean fromPick(Context c, Uri uri) {
        try {
            InputStream in = c.getContentResolver().openInputStream(uri);
            Bitmap b = BitmapFactory.decodeStream(in); in.close();
            if (b == null) return false;
            float f = Math.min(1f, 1200f / Math.max(b.getWidth(), b.getHeight()));
            if (f < 1f) b = Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * f), Math.round(b.getHeight() * f), true);
            FileOutputStream fo = new FileOutputStream(file(c)); b.compress(Bitmap.CompressFormat.PNG, 100, fo); fo.close();
            LinkService.prefs(c).edit().putBoolean("carPicked", true).apply();
            sendToUnit(c);
            return true;
        } catch (Exception e) { return false; }
    }
}
