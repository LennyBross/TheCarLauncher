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
    private volatile String pending = "";
    private boolean paused;
    private long pausedAt;
    private static final long PAUSE_MAX = 20 * 60000L;   // a finished trip not yet delivered to the phone

    private TripLog(Context c) {
        app = c;
        dir = new File(c.getFilesDir(), "trips");
        dir.mkdirs();
        pending = Prefs.str(c, "trip_pending", "");
        HandlerThread t = new HandlerThread("TripLog");
        t.start();
        h = new Handler(t.getLooper());
        h.postDelayed(tick, 3000);
        h.post(new Runnable() { public void run() { try { backfill(); } catch (Throwable ignored) { } } });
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
            // engine off (stop-start, fuel, a break): the recording waits instead of ending, so one
            // journey stays one file; it ends only after 20 minutes without the engine
            boolean off = el - lastEngineAt > 90000;
            if (off && !paused) { paused = true; pausedAt = el; out.flush(); EventLog.add("SYS", "info", "sürüş kaydı bekliyor (motor durdu)"); }
            if (!off && paused) { paused = false; EventLog.add("SYS", "info", "sürüş kaydı devam: " + (el - pausedAt) / 60000 + " dk ara"); }
            if (!paused) { clockCheck(now, el); write(now, el, ob); km(now, ob); }
            else if (el - pausedAt > PAUSE_MAX) close();
        }
        if (!pending.isEmpty() && PhoneLink.connected() && out == null) deliver(new File(dir, pending));
    }

    /** The unit boots with its clock at 16.07.2025 and gets the real time later: as soon as the clock
     *  jumps, the running recording is renamed to its real start so reports and "son 24 saat" find it. */
    private void clockCheck(long now, long el) {
        long expect = startAt + (el - startEl);
        if (Math.abs(now - expect) < 600000) return;
        startAt = now - (el - startEl);
        kmT0 += now - expect;
        try {
            String real = "surus-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date(startAt)) + ".jsonl";
            if (real.equals(cur.getName()) || new File(dir, real).exists()) return;
            out.close();
            File f = new File(dir, real);
            String old = cur.getName();
            if (cur.renameTo(f)) cur = f;
            out = new OutputStreamWriter(new FileOutputStream(cur, true), StandardCharsets.UTF_8);
            if (old.equals(pending)) { pending = ""; Prefs.put(app, "trip_pending", ""); }
            EventLog.add("SYS", "info", "saat ayarlandı: sürüş kaydı " + old + " → " + cur.getName());
        } catch (Exception e) {
            try { if (out == null) out = new OutputStreamWriter(new FileOutputStream(cur, true), StandardCharsets.UTF_8); } catch (Exception ignored) { }
        }
    }

    private void open(long now, long el) {
        if (resume(now, el)) return;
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

    /** MyDS or the unit restarted during a journey: carry on in the same file if it ended under 20 min ago. */
    private boolean resume(long now, long el) {
        try {
            File[] fs = files(); File last = null;
            for (File f : fs) if (f.getName().startsWith("surus-") && f.getName().endsWith(".jsonl")) { last = f; break; }
            if (last == null) return false;
            long ago = now - last.lastModified();
            if (ago < 0 || ago > PAUSE_MAX) return false;
            long lastT = 0;
            try (java.io.RandomAccessFile r = new java.io.RandomAccessFile(last, "r")) {
                long len = r.length(), from = Math.max(0, len - 8192); r.seek(from);
                byte[] b = new byte[(int) (len - from)]; r.readFully(b);
                String[] ls = new String(b, StandardCharsets.UTF_8).split("\n");
                for (int i = ls.length - 1; i >= 0; i--) try { lastT = new JSONObject(ls[i]).getLong("t"); break; } catch (Exception ignored) { }
            }
            cur = last;
            out = new OutputStreamWriter(new FileOutputStream(cur, true), StandardCharsets.UTF_8);
            startEl = el - (lastT * 1000 + ago); startAt = now - (el - startEl); rows = Math.max(rows, 30); lastEvAt = now - 60000;
            if (cur.getName().equals(pending)) { pending = ""; Prefs.put(app, "trip_pending", ""); }
            paused = false;
            EventLog.add("SYS", "info", "sürüş kaydı devam (yeniden başlama sonrası): " + cur.getName() + " · " + ago / 60000 + " dk ara");
            return true;
        } catch (Exception e) { out = null; return false; }
    }

    // ---- per-kilometre summary, kept across journeys (km.jsonl, newest 6000 km) ----
    private double kmDist, kmSpd, kmRpm, kmCool, kmBoost, kmL100; private int kmN, kmCruise, kmRpmMax, kmL100N; private long kmT0;
    private int kmSinceMin = -1, kmSinceLast = -1; private double kmSoot = -1;
    private void km(long now, ObdHub ob) {
        if (ob == null) return;
        JSONObject v; try { v = ob.json().optJSONObject("v"); } catch (Exception e) { return; }
        double l = CanLive.l100 >= 0 && CanLive.canAt > 0 && now - CanLive.canAt < 5000 ? CanLive.l100 : -1;
        kmAdd(now, v, l);
    }

    /** Older recordings (before 5.32.3) go into the km summary once, so 100/1000/5000 km start full. */
    private void backfill() {
        File f = new File(app.getFilesDir(), "km.jsonl");
        if (f.exists() || Prefs.bool(app, "km_backfill", false)) return;
        Prefs.put(app, "km_backfill", true);
        File[] fs = files(); int n = 0;
        for (int i = fs.length - 1; i >= 0; i--) {
            if (!fs[i].getName().startsWith("surus-") || !fs[i].getName().endsWith(".jsonl")) continue;
            if (out != null && fs[i].equals(cur)) continue;
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(fs[i]), StandardCharsets.UTF_8))) {
                long start = 0; String l;
                while ((l = r.readLine()) != null) try {
                    JSONObject o = new JSONObject(l);
                    if (o.has("start")) { start = o.getLong("start"); continue; }
                    JSONObject v = o.optJSONObject("v"); if (v == null) continue;
                    JSONObject can = o.optJSONObject("can");
                    kmAdd(start + o.optLong("t") * 1000, v, can != null ? can.optDouble("l100", -1) : -1);
                } catch (Exception ignored) { }
                n++;
            } catch (Exception ignored) { }
            kmDist = kmSpd = kmRpm = kmCool = kmBoost = kmL100 = 0; kmN = kmCruise = kmRpmMax = kmL100N = 0; kmSinceMin = -1; kmSoot = -1;
        }
        if (n > 0) EventLog.add("SYS", "info", "km özeti: eski " + n + " sürüş kaydı eklendi");
    }

    private void kmAdd(long now, JSONObject v, double l100) {
        if (v == null || !v.has("speed")) return;
        double spd = v.optDouble("speed", 0);
        if (kmN == 0) kmT0 = now;
        kmN++; kmDist += spd / 3600.0; kmSpd += spd; kmRpm += v.optDouble("rpm", 0);
        kmRpmMax = Math.max(kmRpmMax, v.optInt("rpm", 0)); kmCool += v.optDouble("cool", 0);
        kmBoost = Math.max(kmBoost, v.optDouble("engBoost", 0));
        if (v.optInt("engCruiseOn", 0) == 1) kmCruise++;
        if (l100 >= 0) { kmL100 += l100; kmL100N++; }
        if (v.has("dpfSinceKm")) { int sk = v.optInt("dpfSinceKm"); kmSinceMin = kmSinceMin < 0 ? sk : Math.min(kmSinceMin, sk); kmSinceLast = sk; }
        if (v.has("dpfSoot")) kmSoot = v.optDouble("dpfSoot");
        if (kmDist < 1.0) return;
        try {
            JSONObject o = new JSONObject().put("at", kmT0).put("sec", kmSec(now - kmT0, kmN))
                    .put("spd", Math.round(kmSpd / kmN)).put("rpm", Math.round(kmRpm / kmN)).put("rpmMax", kmRpmMax)
                    .put("cool", Math.round(kmCool / kmN)).put("boost", Math.round(kmBoost)).put("cruise", Math.round(100.0 * kmCruise / kmN));
            if (kmL100N > 0) o.put("l100", Math.round(kmL100 / kmL100N * 10) / 10.0);
            if (kmSinceLast >= 0) o.put("dpfSince", kmSinceLast);
            if (kmSoot >= 0) o.put("soot", kmSoot);
            File f = new File(app.getFilesDir(), "km.jsonl");
            try (Writer w = new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8)) { w.write(o.toString() + "\n"); }
            if (f.length() > 1_200_000) trimKm(f);
        } catch (Exception ignored) { }
        kmDist = kmSpd = kmRpm = kmCool = kmBoost = kmL100 = 0; kmN = kmCruise = kmRpmMax = kmL100N = 0; kmSinceMin = -1; kmSoot = -1;
    }
    /** One summary line is one km, sampled once a second: a clock jump cannot make it take hours. */
    private static long kmSec(long wallMs, int samples) {
        long s = wallMs / 1000;
        return s < 0 || Math.abs(s - samples) > 60 ? samples : s;
    }

    private static void trimKm(File f) throws Exception {
        java.util.List<String> ls = java.nio.file.Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
        if (ls.size() > 6000) java.nio.file.Files.write(f.toPath(), ls.subList(ls.size() - 6000, ls.size()), StandardCharsets.UTF_8);
    }

    /** "Last 100 / 1000 / 5000 km" for the report. */
    public static String kmReport(Context c) {
        File f = new File(c.getFilesDir(), "km.jsonl");
        java.util.List<JSONObject> km = new java.util.ArrayList<>();
        try { for (String l : java.nio.file.Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) try { km.add(new JSONObject(l)); } catch (Exception ignored) { } } catch (Exception e) { }
        if (km.isEmpty()) return "henüz kayıt yok";
        StringBuilder r = new StringBuilder("kayıtlı: " + km.size() + " km (eski sürüş kayıtları dahil)\n");
        SimpleDateFormat df = new SimpleDateFormat("dd.MM.yyyy", Locale.US);
        for (int w : new int[]{100, 1000, 5000}) {
            int n = Math.min(w, km.size());
            java.util.List<JSONObject> s = km.subList(km.size() - n, km.size());
            long sec = 0; double rpm = 0, cool = 0, cruise = 0, l100 = 0; int l100n = 0, rpmMax = 0, boost = 0, regen = 0, prev = -1, hot = 0;
            for (JSONObject o : s) {
                long ks = o.optLong("sec"); double sp = o.optDouble("spd", 0);
                if (ks < 0 || ks > 1800) ks = sp >= 1 ? Math.round(3600 / sp) : 0;   // written across a clock jump (before 5.37.1)
                sec += ks; rpm += o.optDouble("rpm"); cool += o.optDouble("cool"); cruise += o.optDouble("cruise");
                rpmMax = Math.max(rpmMax, o.optInt("rpmMax")); boost = Math.max(boost, o.optInt("boost"));
                if (o.has("l100")) { l100 += o.optDouble("l100"); l100n++; }
                if (o.optInt("cool") >= 100) hot++;
                int ds = o.optInt("dpfSince", -1);
                if (ds >= 0) { if (prev >= 0 && ds + 20 < prev) regen++; prev = ds; }
            }
            r.append("\n== son ").append(w).append(" km").append(n < w ? " (şimdilik " + n + " km var)" : "").append('\n');
            long from = s.get(0).optLong("at"), to = s.get(n - 1).optLong("at");
            for (JSONObject o : s) { long at = o.optLong("at"); if (at <= to && to - at < 400L * 86400000) { from = at; break; } }   // skip lines stamped with the boot clock
            r.append("  ").append(df.format(new Date(from))).append(" → ").append(df.format(new Date(to))).append('\n');
            r.append("  sürüş süresi: ").append(sec / 3600).append(" sa ").append(sec % 3600 / 60).append(" dk · ortalama hız ")
             .append(sec > 0 ? Math.round(n * 3600.0 / sec) : 0).append(" km/s\n");
            r.append("  devir: ortalama ").append(Math.round(rpm / n)).append(" · en yüksek ").append(rpmMax).append('\n');
            r.append("  hız sabitleyici: sürenin %").append(Math.round(cruise / n)).append('\n');
            r.append("  motor suyu ortalama ").append(Math.round(cool / n)).append(" °C · 100 °C üstü km: ").append(hot).append('\n');
            r.append("  turbo en yüksek: ").append(boost).append(" mbar mutlak\n");
            if (l100n > 0) r.append("  yakıt (araç bilgisayarı): ").append(Math.round(l100 / l100n * 10) / 10.0).append(" L/100 km\n");
            r.append("  DPF temizliği: ").append(regen).append(" kez");
            JSONObject a = s.get(0), b = s.get(n - 1);
            if (a.has("soot") && b.has("soot")) r.append(" · is ").append(a.optDouble("soot")).append(" → ").append(b.optDouble("soot")).append(" g/l");
            r.append('\n');
        }
        return r.toString();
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
        out = null; boolean wasPaused = paused; paused = false;
        long durMs = android.os.SystemClock.elapsedRealtime() - startEl - (wasPaused ? android.os.SystemClock.elapsedRealtime() - pausedAt : 0);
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

    private void prune() { File[] fs = files(); for (int i = 30; i < fs.length; i++) fs[i].delete(); }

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

    /** Drive recordings changed in the last {@code ms}, oldest first (for the one report). */
    public java.util.List<File> recentFiles(long ms) {
        java.util.List<File> l = new java.util.ArrayList<>();
        long since = System.currentTimeMillis() - ms;
        for (File f : files()) if (f.getName().startsWith("surus-") && f.getName().endsWith(".jsonl") && f.lastModified() >= since) l.add(0, f);
        return l;
    }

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
