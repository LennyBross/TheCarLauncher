package com.thecarlauncher.util;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import java.util.UUID;

/**
 * Link to the "MYDS Telefon" app on the driver's phone, like Android Auto but in our own screens:
 * the phone sends what it is playing (Spotify, YouTube Music, anything with a media session),
 * the cover, Google Maps' turn-by-turn card and its position; MYDS sends its state back and
 * takes remote commands (open a screen, theme, engine sound, brightness…).
 *
 * Two ways in, whichever works: Bluetooth (RFCOMM, the phone is already paired with the unit)
 * and Wi-Fi (TCP 47321, found by NSD as "_myds._tcp" when both are on one network, e.g. the
 * phone's hotspot). Wi-Fi needs the 4-digit code the unit hands out over Bluetooth (or shows in
 * its settings), so no stranger on the same network can drive it. Messages are one JSON per line.
 */
public final class PhoneLink {
    public static final UUID UUID_LINK = UUID.fromString("6d796473-7068-6f6e-6500-000000000001");
    public static final int PORT = 47321;
    public static final String P_CODE = "phone_link_code";

    /** Remote "open this" from the phone (set by the theme screen). */
    public interface Remote { void open(String what); }
    public static volatile Remote remote;
    /** Unit state for the phone (set by the theme screen). */
    public interface Source { JSONObject snapshot(); }
    public static volatile Source source;

    private static PhoneLink sInstance;
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Session cur;

    // ---- what the phone told us
    public static volatile String title = "", artist = "", app_ = "", appPkg = "", phoneName = "", via = "";
    public static volatile boolean playing;
    public static volatile long pos, dur, posAt, mediaAt, seenAt;
    public static volatile Bitmap art;
    public static volatile int artId;
    public static volatile String navDist = "", navText = "", navEta = "";
    public static volatile Bitmap navArrow;
    public static volatile int navId;
    public static volatile long navAt;
    public static volatile double lat = Double.NaN, lon = Double.NaN;
    public static volatile float spd, brg;
    public static volatile long locAt;

    public static synchronized void start(Context c) {
        if (sInstance != null) return;
        sInstance = new PhoneLink(c.getApplicationContext());
    }

    public static String code(Context c) {
        String k = Prefs.str(c, P_CODE, null);
        if (k == null || k.length() != 4) {
            k = String.format(java.util.Locale.US, "%04d", new Random().nextInt(10000));
            Prefs.put(c, P_CODE, k);
        }
        return k;
    }

    private PhoneLink(Context c) {
        app = c;
        code(c);
        new Thread(new Runnable() { public void run() { btLoop(); } }, "phone-bt").start();
        new Thread(new Runnable() { public void run() { tcpLoop(); } }, "phone-tcp").start();
        new Thread(new Runnable() { public void run() { dialLoop(); } }, "phone-dial").start();
        main.postDelayed(tick, 1000);
    }

    // ---- public helpers for the screens

    public static boolean connected() {
        PhoneLink p = sInstance;
        return p != null && p.cur != null && System.currentTimeMillis() - seenAt < 3500;
    }

    /** The phone has something to show in the player (playing now, or paused in the last 15 min). */
    public static boolean mediaActive() {
        return connected() && !title.isEmpty() && (playing || System.currentTimeMillis() - mediaAt < 15 * 60000);
    }

    public static long position() {
        return playing ? pos + (System.currentTimeMillis() - posAt) : pos;
    }

    public static boolean navActive() { return connected() && System.currentTimeMillis() - navAt < 20000 && !navDist.isEmpty(); }

    public static boolean locFresh() { return System.currentTimeMillis() - locAt < 5000 && !Double.isNaN(lat); }

    /** Media key to the phone: play / pause / prev / next; pkg = start this player on the phone. */
    public static boolean control(String what, String pkg) {
        try {
            JSONObject o = new JSONObject().put("t", "ctl").put("a", what);
            if (pkg != null) o.put("pkg", pkg);
            return send(o);
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean send(JSONObject o) {
        PhoneLink p = sInstance;
        Session s = p == null ? null : p.cur;
        return s != null && s.write(o.toString());
    }

    // ---- sessions

    private final Runnable tick = new Runnable() {
        public void run() {
            main.postDelayed(this, 1000);
            Session s = cur;
            Source src = source;
            if (s == null) return;
            try {
                JSONObject st = src != null ? src.snapshot() : new JSONObject();
                st.put("t", "state");
                s.write(st.toString());
            } catch (Throwable ignored) {
            }
        }
    };

    @SuppressWarnings("MissingPermission")
    private void btLoop() {
        while (true) {
            try {
                BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
                if (a == null) return;
                if (!a.isEnabled()) { Thread.sleep(10000); continue; }
                BluetoothServerSocket ss = a.listenUsingInsecureRfcommWithServiceRecord("MYDS", UUID_LINK);
                try {
                    while (true) {
                        final BluetoothSocket s = ss.accept();
                        final String name = s.getRemoteDevice() == null ? "" : s.getRemoteDevice().getName();
                        new Thread(new Runnable() {
                            public void run() { serve(new Session(s, "bt", name), true); }
                        }, "phone-bt-s").start();
                    }
                } finally {
                    try { ss.close(); } catch (Exception ignored) { }
                }
            } catch (Throwable e) {
                try { Thread.sleep(8000); } catch (InterruptedException ie) { return; }
            }
        }
    }

    private void tcpLoop() {
        while (true) {
            try (ServerSocket ss = new ServerSocket(PORT)) {
                registerNsd();
                while (true) {
                    final Socket s = ss.accept();
                    InetAddress ra = s.getInetAddress();
                    if (ra != null && !(ra.isSiteLocalAddress() || ra.isLinkLocalAddress() || ra.isLoopbackAddress())) { s.close(); continue; }
                    s.setTcpNoDelay(true);
                    new Thread(new Runnable() {
                        public void run() { serve(new Session(s, "wifi", ""), false); }
                    }, "phone-tcp-s").start();
                }
            } catch (Throwable e) {
                try { Thread.sleep(8000); } catch (InterruptedException ie) { return; }
            }
        }
    }

    public static final int PHONE_PORT = 47322;
    public static final String P_ADDR = "phone_addr";
    public static volatile String dialStatus = "", dialAddr = "";

    /**
     * The unit on the phone's hotspot: the phone is the gateway and listens on 47322, so MYDS
     * calls it (no discovery needed; the unit's own Bluetooth cannot carry the link).
     */
    @SuppressWarnings("deprecation")
    private void dialLoop() {
        while (true) {
            try { Thread.sleep(4000); } catch (InterruptedException e) { return; }
            if (connected()) continue;
            try {
                // An address typed in MyDS wins; else the Wi-Fi gateway (= the phone's hotspot).
                String ip = null;
                int port = PHONE_PORT;
                String manual = Prefs.str(app, P_ADDR, "").trim();
                if (!manual.isEmpty()) {
                    String[] hp = manual.split(":");
                    ip = hp[0].trim();
                    if (hp.length > 1) try { port = Integer.parseInt(hp[1].trim()); } catch (Exception ignored) { }
                } else {
                    android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) app.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                    int g = wm == null || !wm.isWifiEnabled() ? 0 : wm.getDhcpInfo().gateway;
                    if (g != 0) ip = (g & 255) + "." + ((g >> 8) & 255) + "." + ((g >> 16) & 255) + "." + ((g >> 24) & 255);
                }
                if (ip == null || ip.isEmpty()) { dialStatus = "Wi-Fi'ye bağlı değil"; dialAddr = ""; continue; }
                dialAddr = ip + ":" + port;
                dialStatus = "Aranıyor: " + dialAddr;
                Socket s = new Socket();
                s.connect(new java.net.InetSocketAddress(ip, port), 2500);
                s.setTcpNoDelay(true);
                s.setSoTimeout(5000); // the phone sends every second; silence = Wi-Fi gone
                seenAt = System.currentTimeMillis();
                dialStatus = "Bağlı: " + dialAddr;
                serve(new Session(s, "wifi", ""), true);
            } catch (Throwable e) {
                dialStatus = "Telefon bulunamadı: " + dialAddr;
            }
        }
    }

    private boolean nsdDone;

    private void registerNsd() {
        if (nsdDone) return;
        try {
            NsdServiceInfo si = new NsdServiceInfo();
            si.setServiceName("MYDS");
            si.setServiceType("_myds._tcp");
            si.setPort(PORT);
            NsdManager nm = (NsdManager) app.getSystemService(Context.NSD_SERVICE);
            nm.registerService(si, NsdManager.PROTOCOL_DNS_SD, new NsdManager.RegistrationListener() {
                public void onRegistrationFailed(NsdServiceInfo s, int e) { nsdDone = false; }
                public void onUnregistrationFailed(NsdServiceInfo s, int e) { }
                public void onServiceRegistered(NsdServiceInfo s) { }
                public void onServiceUnregistered(NsdServiceInfo s) { }
            });
            nsdDone = true;
        } catch (Throwable ignored) {
        }
    }

    private void serve(Session s, boolean trusted) {
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(s.in, StandardCharsets.UTF_8), 65536);
            if (trusted) {
                cur = s;
                s.write(new JSONObject().put("t", "hello").put("code", code(app)).put("unit", "MYDS").toString());
            }
            String line;
            while ((line = r.readLine()) != null) {
                if (line.length() > 2_000_000) continue;
                JSONObject o;
                try { o = new JSONObject(line); } catch (Exception e) { continue; }
                String t = o.optString("t");
                if (!trusted) {
                    if ("hello".equals(t) && code(app).equals(o.optString("code"))) {
                        trusted = true;
                        cur = s;
                        s.write(new JSONObject().put("t", "hello").put("ok", true).put("unit", "MYDS").toString());
                        // the owner's car picture (side view from the USB stick) for the phone's vehicle card
                        try {
                            String d = OwnCarPhoto.angleData(app, "yan");
                            if (d.isEmpty()) d = OwnCarPhoto.angleData(app, "on");
                            if (!d.isEmpty()) s.write(new JSONObject().put("t", "car").put("png", d.substring(d.indexOf(',') + 1)).toString());
                        } catch (Throwable ignored) { }
                    } else {
                        s.write("{\"t\":\"hello\",\"ok\":false}");
                        break;
                    }
                    continue;
                }
                cur = s;
                seenAt = System.currentTimeMillis();
                via = s.kind;
                handle(o, s);
            }
        } catch (Throwable ignored) {
        } finally {
            s.close();
            if (cur == s) cur = null;
        }
    }

    private void handle(JSONObject o, Session s) {
        long now = System.currentTimeMillis();
        switch (o.optString("t")) {
            case "hello":
                phoneName = o.optString("name", s.name);
                break;
            case "ping":
                break;
            case "file":   // a picture, song or any file from the phone, in pieces (FileIn puts it where the unit's apps see it)
                FileIn.onChunk(app, o);
                break;
            case "carPhoto":   // the owner picked the car picture on the phone: it becomes the side view everywhere
                try {
                    OwnCarPhoto.fromPhone(app, android.util.Base64.decode(o.optString("png"), android.util.Base64.DEFAULT));
                } catch (Throwable ignored) { }
                break;
            case "media":
                title = o.optString("title");
                artist = o.optString("artist");
                app_ = o.optString("app");
                appPkg = o.optString("pkg");
                playing = o.optBoolean("playing");
                pos = o.optLong("pos");
                dur = o.optLong("dur");
                posAt = now;
                if (!title.isEmpty()) mediaAt = now;
                break;
            case "art": {
                byte[] b = decode(o.optString("jpg"));
                art = b == null ? null : BitmapFactory.decodeByteArray(b, 0, b.length);
                artId = o.optString("jpg").hashCode();
                break;
            }
            case "nav": {
                navDist = o.optString("dist");
                navText = o.optString("text");
                navEta = o.optString("eta");
                navAt = o.optBoolean("end") ? 0 : now;
                if (o.has("arrow")) {
                    byte[] b = decode(o.optString("arrow"));
                    navArrow = b == null ? null : BitmapFactory.decodeByteArray(b, 0, b.length);
                    navId++;
                }
                break;
            }
            case "loc":
                lat = o.optDouble("lat", Double.NaN);
                lon = o.optDouble("lon", Double.NaN);
                spd = (float) o.optDouble("spd", 0);
                brg = (float) o.optDouble("brg", 0);
                locAt = now;
                break;
            case "open": {
                final String what = o.optString("what");
                if (reportVerb(what)) break;
                final Remote r = remote;
                if (r != null && !what.isEmpty()) main.post(new Runnable() { public void run() { r.open(what); } });
                break;
            }
            case "obd": {
                // The ELM327 read by the phone (the unit's Bluetooth does not see it).
                ObdHub h = ObdHub.get();
                if (h != null) h.fromPhone(o);
                break;
            }
            case "pref":
                // a few switches the phone may flip
                String k = o.optString("key");
                if ("aa_return".equals(k)) Prefs.put(app, AutoReturn.P_ON, o.optBoolean("value", true));
                break;
        }
    }

    /** Requests from MYDS Telefon that must work whatever screen the unit shows (Android Auto too). */
    private boolean reportVerb(final String what) {
        final Context c = app;
        Runnable job;
        switch (what) {
            // every report the owner can ask for is the one report now (sound, SENTINEL, Hi-Fi, engine ECU,
            // drives …): one file, never several
            case "sesraporu": case "sentinelrapor": case "eqtest": case "psatest": case "suphetesti": case "surusgonder":
            case "tamrapor": job = onePackage(c); break;
            default: return false;
        }
        new Thread(job, "report").start();
        return true;
    }

    /** The one report, from anywhere on the unit (SENTINEL's button, a page, the phone). */
    public static void onePackage() {
        final PhoneLink p = sInstance;
        if (p != null) new Thread(p.onePackage(p.app), "report").start();
    }

    private Runnable onePackage(final Context c) {
        return new Runnable() { public void run() {
                // ONE file with everything: the report, the last drive recording and a copy of the factory
                // EQ app (for the Hi-Fi work). It lands in the phone's Download/MyDS and the phone opens
                // "share" by itself, so the owner only picks where to send it.
                TripLog t = TripLog.get();
                java.io.File pk = new java.io.File(c.getCacheDir(), "MyDS-paket-"
                        + new java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(new java.util.Date()) + ".txt");
                try (java.io.Writer w = new java.io.OutputStreamWriter(new java.io.FileOutputStream(pk), "UTF-8")) {
                    w.write(fullReport(c));
                    // every drive of the last 24 hours (at least the newest one), up to 12 MB in all
                    java.util.List<java.io.File> drives = t == null ? new java.util.ArrayList<java.io.File>() : t.recentFiles(24L * 3600_000);
                    java.io.File lf = t == null ? null : t.lastFile();
                    if (drives.isEmpty() && lf != null) drives.add(lf);
                    long budget = 12_000_000;
                    for (java.io.File df : drives) {
                        if (df.length() > budget) { w.write("\n\n===== SÜRÜŞ KAYDI " + df.getName() + " sığmadı (" + df.length() / 1024 + " KB) =====\n"); continue; }
                        budget -= df.length();
                        w.write("\n\n===== SÜRÜŞ KAYDI " + df.getName() + " =====\n");
                        try (java.io.Reader in = new java.io.InputStreamReader(new java.io.FileInputStream(df), "UTF-8")) {
                            char[] b = new char[16384]; int r; while ((r = in.read(b)) > 0) w.write(b, 0, r);
                        }
                    }
                    // only the code of the factory EQ app (classes*.dex), not its pictures: small enough to carry
                    try {
                        java.io.File src = new java.io.File(c.getPackageManager().getApplicationInfo("com.tw.eq", 0).sourceDir);
                        w.write("\n\n===== com.tw.eq kodu · " + src.getPath() + " · " + src.length() / 1024 + " KB =====\n");
                        int dexN = 0;
                        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(src)) {
                            java.util.Enumeration<? extends java.util.zip.ZipEntry> en = z.entries();
                            while (en.hasMoreElements()) {
                                java.util.zip.ZipEntry e = en.nextElement();
                                if (!e.getName().matches("classes\\d*\\.dex")) continue;
                                dexN++;
                                w.write("===== dex " + e.getName() + " base64 =====\n");
                                try (java.io.InputStream in = z.getInputStream(e)) {
                                    byte[] b = new byte[57 * 1000]; int r, n;
                                    while (true) {
                                        n = 0; while (n < b.length && (r = in.read(b, n, b.length - n)) > 0) n += r;
                                        if (n == 0) break;
                                        w.write(Base64.encodeToString(b, 0, n, Base64.NO_WRAP)); w.write('\n');
                                        if (n < b.length) break;
                                    }
                                }
                            }
                        }
                        // an odex/vdex install keeps the code beside the apk instead
                        if (dexN == 0) {
                            java.io.File dir = src.getParentFile(); StringBuilder l = new StringBuilder();
                            java.io.File[] fs = dir == null ? null : dir.listFiles();
                            if (fs != null) for (java.io.File f : fs) l.append(f.getName()).append(' ').append(f.length() / 1024).append(" KB; ");
                            java.io.File[] sub = dir == null ? null : new java.io.File(dir, "oat").listFiles();
                            if (sub != null) for (java.io.File d : sub) { java.io.File[] g = d.listFiles(); if (g != null) for (java.io.File f : g) l.append("oat/").append(d.getName()).append('/').append(f.getName()).append(' ').append(f.length() / 1024).append(" KB; "); }
                            w.write("apk içinde kod yok (dex 0). Klasör: " + l + "\n");
                        }
                        w.write("===== son =====\n");
                    } catch (Throwable e) { w.write("\n\n===== com.tw.eq alınamadı: " + e + " =====\n"); }
                } catch (Throwable e) { sendDiag(fullReport(c)); return; }
                if (t != null) t.sendFile(pk); else sendDiag(fullReport(c));
        } };
    }

    /**
     * Everything the separate report buttons gave, in one text: SENTINEL, screen freezes, sound, Hi-Fi/EQ test,
     * and the engine ECU (a fresh PSA read only while standing still with OBD up, else the last one).
     * The drives of the last 24 hours follow in the same file (see onePackage).
     */
    static String fullReport(Context c) {
        StringBuilder r = new StringBuilder();
        String ver = "?";
        try { ver = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Throwable ignored) { }
        r.append("MyDS RAPOR · ").append(ver).append(" · ")
                .append(new java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", new java.util.Locale("tr")).format(new java.util.Date())).append("\n");
        section(r, "SENTINEL", new Section() { public String get() { Sentinel s = Sentinel.get(); return s == null ? "henüz başlamadı" : s.report(); } });
        section(r, "SON 100 / 1000 / 5000 KM", new Section() { public String get() { return TripLog.kmReport(c); } });
        section(r, "MOTOR SESİ", new Section() { public String get() {
            MotorSesi m = MotorSesi.get(c);
            return "ayar: " + m.settings() + "\ndurum: " + m.state() + "\nçekirdek: " + Runtime.getRuntime().availableProcessors()
                    + " · güçlü teyp: " + MotorSesi.strongUnit(c)
                    + "\n(canlıda tickMs/tickMax ses döngüsünün ms'si; tickMax 30'u sık geçerse ses kesilir. autoLow=true ise kendini hafifletmiş)";
        } });
        section(r, "EKRAN DONMALARI", new Section() { public String get() { String d = StallWatch.report(); return d.isEmpty() ? "donma kaydı yok" : d; } });
        section(r, "SES", new Section() { public String get() { return AudioReport.build(c); } });
        section(r, "HI-FI / EQ TESTİ", new Section() { public String get() throws Exception {
            final com.thecarlauncher.media.Tone t = com.thecarlauncher.media.Tone.get(c);
            final java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
            t.probe(new Runnable() { public void run() { done.countDown(); } });
            done.await(12, java.util.concurrent.TimeUnit.SECONDS);
            return t.diag();
        } });
        // The music on this unit may bypass Android's effects (Bluetooth / Android Auto audio goes through the
        // head unit's own DSP). The DSP is reached through the vendor's audio API: list what it offers, and what
        // the factory sound app calls, so the EQ can be moved onto it. Read only: nothing is called here.
        section(r, "TEYPİN KENDİ SES İŞLEMCİSİ (DSP) — keşif", new Section() { public String get() {
            StringBuilder d = new StringBuilder();
            d.append(cut(RemoteSupport.classDump("android.audio.AudioEffect"), 6000)).append("\n");
            java.util.regex.Pattern eqApp = java.util.regex.Pattern.compile("(?i)(eq|sound|audio|dsp|amp|effect)");
            for (android.content.pm.PackageInfo pi : c.getPackageManager().getInstalledPackages(0)) {
                String n = pi.packageName;
                if (!(n.startsWith("com.tw.") || n.startsWith("com.android.") || n.startsWith("android.")) || !eqApp.matcher(n).find()) continue;
                d.append("\n-- uygulama: ").append(n).append(" v").append(pi.versionName).append("\n");
                if (n.startsWith("com.tw.")) {
                    d.append(cut(RemoteSupport.dexStrings(c, n + " (?i)(AudioEffect|setEq|setEQ|setBass|setTreble|setMid|setLoud|setTone|setBand|equaliz|dsp|subwoofer|setSound|setParameters|TWUtil|asp3702|=%d|eq_|_eq|band)"), 5000)).append("\n");
                    d.append(cut(appClasses(c, n), 9000)).append("\n");
                }
            }
            return d.toString();
        } });
        section(r, "MOTOR BEYNİ (PSA, yalnız okuma)", new Section() { public String get() {
            ObdHub h = ObdHub.get();
            boolean parked = h != null && h.connected() && h.speed() >= 0 && h.speed() < 1;
            if (parked) return PsaDiag.probe(c);
            String last = PsaDiag.last();
            return last.isEmpty() ? "yapılmadı (araç dururken ve OBD bağlıyken rapor alınca kendisi okur)" : "(son okuma)\n" + last;
        } });
        r.append("\nSon sürüş kaydı ayrı dosya olarak geliyor.");
        return r.toString();
    }

    private interface Section { String get() throws Exception; }

    /**
     * Read-only look inside another installed app (the factory EQ): its classes whose names speak of sound,
     * with their methods and constants. Classes are loaded WITHOUT running their code (initialize = false);
     * only compile-time constants are read.
     */
    static String appClasses(Context c, String pkg) {
        StringBuilder b = new StringBuilder();
        try {
            Context pc = c.createPackageContext(pkg, Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            ClassLoader cl = pc.getClassLoader();
            String apk = c.getPackageManager().getApplicationInfo(pkg, 0).sourceDir;
            @SuppressWarnings("deprecation") dalvik.system.DexFile dx = new dalvik.system.DexFile(apk);
            java.util.regex.Pattern want = java.util.regex.Pattern.compile("(?i)(eq|dsp|asp|audio|sound|tw|util|effect|amp)");
            java.util.Enumeration<String> en = dx.entries();
            int shown = 0;
            while (en.hasMoreElements() && shown < 30) {
                String cn = en.nextElement();
                if (!cn.startsWith(pkg) && !cn.startsWith("android.tw") && !cn.contains(".tw.")) continue;
                if (!want.matcher(cn.substring(cn.lastIndexOf('.') + 1)).find() && !cn.contains("Util")) continue;
                try {
                    Class<?> k = Class.forName(cn, false, cl);
                    b.append("\n# ").append(cn).append('\n');
                    for (java.lang.reflect.Method m : k.getDeclaredMethods()) {
                        StringBuilder sig = new StringBuilder("  ").append(m.getName()).append('(');
                        Class<?>[] ps = m.getParameterTypes();
                        for (int i = 0; i < ps.length; i++) sig.append(i > 0 ? "," : "").append(ps[i].getSimpleName());
                        b.append(sig).append(") → ").append(m.getReturnType().getSimpleName()).append('\n');
                    }
                    for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                        int mo = f.getModifiers();
                        if (!java.lang.reflect.Modifier.isStatic(mo) || !java.lang.reflect.Modifier.isFinal(mo)) continue;
                        Class<?> t = f.getType();
                        if (!(t.isPrimitive() || t == String.class)) continue;
                        try { f.setAccessible(true); b.append("  = ").append(f.getName()).append(" ").append(f.get(null)).append('\n'); } catch (Throwable ignored) { }
                    }
                    shown++;
                } catch (Throwable e) { b.append("\n# ").append(cn).append(" (okunamadı: ").append(e.getClass().getSimpleName()).append(")\n"); }
            }
        } catch (Throwable e) { b.append("sınıflar okunamadı: ").append(e); }
        return b.toString();
    }

    private static String cut(String s, int max) { return s == null ? "" : s.length() <= max ? s : s.substring(0, max) + "\n…(kısaltıldı)"; }

    private static void section(StringBuilder r, String title, Section s) {
        r.append("\n\n===== ").append(title).append(" =====\n");
        try { r.append(s.get()); } catch (Throwable e) { r.append("alınamadı: ").append(e); }
    }

    private static void sendDiag(String text) {
        try { send(new JSONObject().put("t", "diag").put("text", text)); } catch (Throwable ignored) { }
    }

    private static byte[] decode(String b64) {
        try { return b64 == null || b64.isEmpty() ? null : Base64.decode(b64, Base64.DEFAULT); } catch (Exception e) { return null; }
    }

    private static final class Session {
        final Object sock;
        final InputStream in;
        final OutputStream out;
        final String kind, name;

        Session(Object sock, String kind, String name) {
            this.sock = sock;
            this.kind = kind;
            this.name = name == null ? "" : name;
            InputStream i = null;
            OutputStream o = null;
            try {
                if (sock instanceof BluetoothSocket) { i = ((BluetoothSocket) sock).getInputStream(); o = ((BluetoothSocket) sock).getOutputStream(); }
                else { i = ((Socket) sock).getInputStream(); o = ((Socket) sock).getOutputStream(); }
            } catch (Exception ignored) {
            }
            in = i;
            out = o;
        }

        private static final java.util.concurrent.ExecutorService TX = java.util.concurrent.Executors.newSingleThreadExecutor();

        /** Queued: sockets may not be written from the main thread. */
        boolean write(final String line) {
            if (out == null) return false;
            TX.execute(new Runnable() { public void run() { writeNow(line); } });
            return true;
        }

        synchronized boolean writeNow(String line) {
            try {
                out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
                return true;
            } catch (Exception e) {
                close();
                return false;
            }
        }

        void close() {
            try {
                if (sock instanceof BluetoothSocket) ((BluetoothSocket) sock).close();
                else ((Socket) sock).close();
            } catch (Exception ignored) {
            }
        }
    }
}
