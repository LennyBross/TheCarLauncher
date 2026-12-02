package com.thecarlauncher.phone;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Self update from the project's GitHub releases: the latest release says "phone versionCode: N"
 * and carries MYDS-Telefon.apk. Newer → download into a PackageInstaller session; Android then
 * asks the user to confirm the install (nothing installs silently).
 */
public final class Updater {
    private static final String LATEST = "https://api.github.com/repos/LennyBross/TheCarLauncher/releases/latest";
    public static volatile int newCode = -1;
    public static volatile String newName = "", apkUrl = "", state = "";

    /** Background check; true when a newer phone app is published. */
    public static boolean check(Context c) {
        try {
            String body = get(LATEST);
            JSONObject r = new JSONObject(body);
            Matcher m = Pattern.compile("phone versionCode:\\s*(\\d+)").matcher(r.optString("body"));
            Matcher n = Pattern.compile("phone versionName:\\s*([\\w.\\-]+)").matcher(r.optString("body"));
            if (!m.find()) return false;
            int code = Integer.parseInt(m.group(1));
            String url = "";
            org.json.JSONArray as = r.optJSONArray("assets");
            for (int i = 0; as != null && i < as.length(); i++)
                if ("MYDS-Telefon.apk".equals(as.getJSONObject(i).optString("name"))) url = as.getJSONObject(i).optString("browser_download_url");
            int mine = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
            if (code > mine && !url.isEmpty()) {
                newCode = code;
                newName = n.find() ? n.group(1) : String.valueOf(code);
                apkUrl = url;
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    /** Downloads and hands the APK to Android's installer (the user confirms). */
    public static void install(final Context c) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    state = "İndiriliyor…";
                    PackageInstaller pi = c.getPackageManager().getPackageInstaller();
                    PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                    int id = pi.createSession(p);
                    PackageInstaller.Session s = pi.openSession(id);
                    HttpURLConnection h = open(apkUrl);
                    try (InputStream in = h.getInputStream(); OutputStream out = s.openWrite("app.apk", 0, -1)) {
                        byte[] b = new byte[65536];
                        int k;
                        while ((k = in.read(b)) > 0) out.write(b, 0, k);
                        s.fsync(out);
                    }
                    Intent i = new Intent(c, Done.class);
                    int fl = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                    s.commit(PendingIntent.getBroadcast(c, 7, i, fl).getIntentSender());
                    state = "Kurulum onayı bekleniyor";
                } catch (Exception e) {
                    state = "Güncelleme olmadı: " + e.getMessage();
                }
            }
        }, "update").start();
    }

    /** Android asks us to show its confirmation screen. */
    public static class Done extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            if (i.getIntExtra(PackageInstaller.EXTRA_STATUS, 0) == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) { confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); c.startActivity(confirm); }
            } else if (i.getIntExtra(PackageInstaller.EXTRA_STATUS, 1) != PackageInstaller.STATUS_SUCCESS) {
                state = "Kurulmadı: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            }
        }
    }

    private static HttpURLConnection open(String u) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
        h.setConnectTimeout(10000);
        h.setReadTimeout(30000);
        h.setInstanceFollowRedirects(true);
        h.setRequestProperty("User-Agent", "MYDS-Telefon");
        return h;
    }

    private static String get(String u) throws Exception {
        HttpURLConnection h = open(u);
        h.setRequestProperty("Accept", "application/vnd.github+json");
        try (InputStream in = h.getInputStream()) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int k;
            while ((k = in.read(b)) > 0) bo.write(b, 0, k);
            return bo.toString("UTF-8");
        }
    }
}
