package com.thecarlauncher.util;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;
import java.util.zip.GZIPOutputStream;

/**
 * Drive recorder: while the engine answers over OBD, one JSON line per second with every live value
 * (speed, rpm, temperatures, voltage, air, pedal, rail pressure...), the OBD link quality, the phone /
 * Android Auto / sound state, CPU temperature, and the events that happened in that second.
 * No location, no song titles. The trip ends after 90 s without engine data; the file then goes to
 * MYDS Telefon (saved into its Downloads) or waits until the phone links.
 * Files: files/trips/surus-yyyyMMdd-HHmm.jsonl, last 15 kept.
 */
public final class TripLog {
    private static TripLog I;
    public static synchronized void start(Context c) { if (I == null) I = new TripLog(c.getApplicationContext()); }
    public static TripLog get() { return I; }

    private final Context app;
    private final Handler h;
    private final File dir;
    private Writer out;
    private File cur;
    private long startAt, startEl, lastEngineAt, lastEvAt, rows, engineSince;   // *El, lastEngineAt, engineSince: monotonic clock (the unit boots with its clock at 16.07.2025)
    private volatile String pending = "";   // a finished trip not yet delivered to the phone

    private TripLog(Context c) {
        app = c;
        dir = new File(c.getFilesDir(), "trips");
        dir.mkdirs();
        pending = Prefs.str(c, "trip_pending", "");
        HandlerThread t = new HandlerThread("TripLog");
        t.start();
        h = new Handler(t.getLooper());
        h.postDelayed(tick, 3000);
    }

    private final Runnable tick = new Runnable() {
        public void run() {
            h.postDelayed(this, 1000);
            try { step(); } catch (Throwable e) { EventLog.add("SYS", "error", "sürüş kaydı: " + e); }
        }
    };

    private void step() throws Exception {
        long now = System.currentTimeMillis(), el = android.os.SystemClock.elapsedRealtime();
        ObdHub ob = ObdHub.get();
        boolean engine = ob != null && ob.rpm() > 0;
        if (engine) { lastEngineAt = el; if (engineSince == 0) engineSince = el; } else if (out == null) engineSince = 0;
        if (out == null && engine && el - engineSince >= 5000) open(now, el);
        if (out != null) {
            write(now, el, ob);
            if (el - lastEngineAt > 90000) close();
        }
        if (!pending.isEmpty() && PhoneLink.connected() && out == null) deliver(new File(dir, pending));
    }

    private void open(long now, long el) {
        try {
            String name = "surus-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date(now)) + ".jsonl";
            cur = new File(dir, name);
            out = new OutputStreamWriter(new FileOutputStream(cur), StandardCharsets.UTF_8);
            startAt = now; startEl = el; rows = 0; lastEvAt = now - 60000;
            JSONObject head = new JSONObject().put("kind", "MyDS sürüş kaydı").put("v", 1).put("start", now)
                    .put("app", appVersion()).put("adapter", ObdHub.get() == null ? "" : ObdHub.get().adapter())
                    .put("unit", android.os.Build.MODEL).put("android", android.os.Build.VERSION.SDK_INT);
            out.write(head.toString() + "\n");
            EventLog.add("SYS", "info", "sürüş kaydı başladı: " + name);
            prune();
        } catch (Exception e) { out = null; }
    }

    private void write(long now, long el, ObdHub ob) throws Exception {
        JSONObject o = new JSONObject();
        o.put("t", (el - startEl) / 1000);
        if (ob != null) {
            JSONObject j = ob.json();
            o.put("obd", j.optBoolean("ok")).put("gap", j.optInt("gapMs")).put("drops", j.optInt("drops"));
            o.put("st", j.optString("st"));
            o.put("v", j.optJSONObject("v"));
            long age = ob.rpmAge();
            if (age >= 0) o.put("rpmAge", age);
        }
        if (PhoneLink.connected() && PhoneLink.locFresh()) o.put("gps", Math.round(PhoneLink.spd * 3.6f));
        if (CanLive.canAt > 0 && now - CanLive.canAt < 5000) {
            JSONObject can = new JSONObject();
            if (CanLive.cpRpm > 0) can.put("rpm", CanLive.cpRpm);
            if (CanLive.l100 >= 0) can.put("l100", CanLive.l100);
            if (CanLive.range >= 0) can.put("range", CanLive.range);
            if (!Float.isNaN(CanLive.outdoor)) can.put("out", CanLive.outdoor);
            o.put("can", can);
        }
        if (CanboxTrip.lastRange > 0 && now - CanboxTrip.lastAt < 300000) o.put("carRange", CanboxTrip.lastRange);
        o.put("link", PhoneLink.connected()).put("aa", ZLinkWatch.connected()).put("play", PhoneLink.playing);
        float cpu = Vitals.cpuTemp();
        if (cpu > 0) o.put("cpu", Math.round(cpu));
        Sentinel s = Sentinel.get();
        if (s != null) o.put("score", s.score());
        JSONArray ev = new JSONArray();
        long newest = lastEvAt;
        for (EventLog.E e : EventLog.since(now - lastEvAt + 1000)) {
            if (e.t <= lastEvAt || e.text.startsWith("sürüş kaydı")) continue;
            ev.put(e.mod + " " + e.type + " " + e.text);
            newest = Math.max(newest, e.t);
        }
        lastEvAt = newest;
        if (ev.length() > 0) o.put("ev", ev);
        out.write(o.toString() + "\n");
        if (++rows % 10 == 0) out.flush();
    }

    private void close() {
        try { out.close(); } catch (Exception ignored) { }
        out = null;
        long durMs = android.os.SystemClock.elapsedRealtime() - startEl;
        long min = (durMs - 90000) / 60000;
        // the clock may have been set (network time) during the drive: name the file by the real start
        try {
            String real = "surus-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date(System.currentTimeMillis() - durMs)) + ".jsonl";
            if (!real.equals(cur.getName())) { File f = new File(dir, real); if (!f.exists() && cur.renameTo(f)) cur = f; }
        } catch (Throwable ignored) { }
        EventLog.add("SYS", "info", "sürüş kaydı bitti: " + cur.getName() + " · " + Math.max(0, min) + " dk");
        if (rows < 30) { cur.delete(); return; }   // a start and stop in the car park
        pending = cur.getName();
        Prefs.put(app, "trip_pending", pending);
        engineSince = 0;
    }

    /** Sends a trip to MYDS Telefon in pieces; the phone saves it into Downloads. */
    private boolean deliver(File f) {
        if (!f.exists()) { pending = ""; Prefs.put(app, "trip_pending", ""); return false; }
        try {
            byte[] gz = gzip(f);
            String b64 = android.util.Base64.encodeToString(gz, android.util.Base64.NO_WRAP);
            int size = 24000, n = (b64.length() + size - 1) / size;
            for (int i = 0; i < n; i++) {
                JSONObject o = new JSONObject().put("t", "trip").put("name", f.getName()).put("i", i).put("n", n)
                        .put("d", b64.substring(i * size, Math.min(b64.length(), (i + 1) * size)));
                if (!PhoneLink.send(o)) return false;
                Thread.sleep(30);
            }
            EventLog.add("LINK", "info", "sürüş kaydı telefona gönderildi: " + f.getName());
            if (f.getName().equals(pending)) { pending = ""; Prefs.put(app, "trip_pending", ""); }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static byte[] gzip(File f) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (GZIPOutputStream z = new GZIPOutputStream(b); FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[16384];
            int r;
            while ((r = in.read(buf)) > 0) z.write(buf, 0, r);
        }
        return b.toByteArray();
    }

    private File[] files() {
        File[] fs = dir.listFiles();
        if (fs == null) return new File[0];
        Arrays.sort(fs, new Comparator<File>() { public int compare(File a, File b) { return b.getName().compareTo(a.getName()); } });
        return fs;
    }

    private void prune() { File[] fs = files(); for (int i = 15; i < fs.length; i++) fs[i].delete(); }

    private String appVersion() {
        try { return app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    // ---- console: surus · surus gonder [ad] · surus oku <ad>
    public String command(String a) {
        String[] w = a.trim().split("\\s+");
        if (w[0].isEmpty()) {
            StringBuilder b = new StringBuilder(out != null ? "KAYIT SÜRÜYOR: " + cur.getName() + " · " + rows + " sn\n" : "Şu an kayıt yok (motor çalışınca başlar)\n");
            if (!pending.isEmpty()) b.append("Telefona gönderilmeyi bekliyor: ").append(pending).append('\n');
            for (File f : files()) b.append(f.getName()).append("  ").append(f.length() / 1024).append(" KB\n");
            return b.toString();
        }
        final File f = w.length > 1 ? new File(dir, new File(w[1]).getName()) : (files().length > 0 ? files()[0] : null);
        if (f == null || !f.exists()) return "Kayıt bulunamadı.";
        if (w[0].equals("gonder")) {
            if (!PhoneLink.connected()) return "Telefon bağlı değil.";
            h.post(new Runnable() { public void run() { deliver(f); } });
            return f.getName() + " telefona gönderiliyor.";
        }
        if (w[0].equals("oku")) {
            try (FileInputStream in = new FileInputStream(f)) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[16384]; int r;
                while ((r = in.read(buf)) > 0) b.write(buf, 0, r);
                return b.toString("UTF-8");
            } catch (Exception e) { return "Okunamadı: " + e; }
        }
        return "surus · surus gonder [ad] · surus oku [ad]";
    }

    /** For the phone's "send the last trip" button. */
    public void sendLast() {
        h.post(new Runnable() { public void run() { File[] fs = files(); if (fs.length > 0) deliver(fs[0]); } });
    }

    public boolean recording() { return out != null; }

    /** Any file to the phone the same way (gzip pieces); it lands in the phone's Download/MyDS. */
    public void sendFile(final File f) { h.post(new Runnable() { public void run() { deliver(f); } }); }

    /** The newest drive recording (null when there is none). */
    public File lastFile() { File[] fs = files(); for (File f : fs) if (f.getName().endsWith(".jsonl")) return f; return fs.length > 0 ? fs[0] : null; }

    // ---- Winulator telemetry: list, read and export recorded drives
    public String listJson() {
        org.json.JSONArray a = new org.json.JSONArray();
        for (File f : files()) if (f.getName().endsWith(".jsonl")) a.put(f.getName() + "|" + f.length());
        return a.toString();
    }

    public String read(String name) {
        File f = new File(dir, new File(name).getName());
        if (!f.exists() || f.length() > 6_000_000) return "";
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream(); byte[] buf = new byte[16384]; int r;
            while ((r = in.read(buf)) > 0) b.write(buf, 0, r);
            return b.toString("UTF-8");
        } catch (Exception e) { return ""; }
    }

    /** Converts a drive to CSV (one row per second, the main values) and sends it to MYDS Telefon. */
    public String exportCsv(String name) {
        String txt = read(name);
        if (txt.isEmpty()) return "Kayıt bulunamadı.";
        String[] cols = {"speed", "rpm", "cool", "iat", "volt", "maf", "map", "baro", "rail", "load", "amb"};
        StringBuilder b = new StringBuilder("t_s,gps_kmh,obd_ok,gap_ms");
        for (String c : cols) b.append(',').append(c);
        b.append(",events\n");
        for (String line : txt.split("\n")) {
            try {
                JSONObject o = new JSONObject(line);
                if (!o.has("t")) continue;
                JSONObject v = o.optJSONObject("v");
                b.append(o.optLong("t")).append(',').append(o.has("gps") ? String.valueOf(o.optInt("gps")) : "").append(',').append(o.optBoolean("obd") ? 1 : 0).append(',').append(o.optInt("gap"));
                for (String c : cols) b.append(',').append(v != null && v.has(c) ? String.valueOf(v.optDouble(c)) : "");
                org.json.JSONArray ev = o.optJSONArray("ev");
                b.append(',').append(ev == null ? "" : "\"" + ev.join(" | ").replace("\"", "'") + "\"").append('\n');
            } catch (Exception ignored) { }
        }
        final File f = new File(dir, new File(name).getName().replace(".jsonl", ".csv"));
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(b.toString().getBytes(StandardCharsets.UTF_8)); } catch (Exception e) { return "Yazılamadı: " + e; }
        if (!PhoneLink.connected()) return f.getName() + " hazır; telefon bağlanınca \"Son sürüş kaydını al\" ile değil, buradan tekrar gönder.";
        h.post(new Runnable() { public void run() { deliver(f); f.delete(); } });
        return f.getName() + " telefona gönderiliyor (İndirilenler › MyDS).";
    }
}
