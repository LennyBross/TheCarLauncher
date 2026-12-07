package com.thecarlauncher.phone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The link to MYDS on the head unit, one JSON object per line (MYDS's PhoneLink protocol).
 *
 * Usual case: the unit sits on this phone's hotspot and calls us on 47322 (the phone is its Wi-Fi
 * gateway), so nothing has to be set up. Fallback: the unit's address typed in, we call it on
 * 47321 with the 4-digit code shown in MYDS.
 *
 * In: "state" (everything the car screen shows, once a second), "ctl" (play / pause / next / prev
 * for the phone's player). Out: "media" + "art" (what the phone plays), "open" (commands: theme,
 * screen, brightness, day / night…), "ping".
 */
public class LinkService extends Service {
    public static final int PHONE_PORT = 47322, UNIT_PORT = 47321;

    public interface Listener { void onState(JSONObject st); void onStatus(String s, boolean up); }

    public static volatile Listener listener;
    public static volatile JSONObject last = new JSONObject();
    public static volatile String status = "Teyp bekleniyor";
    public static volatile boolean up;

    private static volatile Socket cur;
    private static final ExecutorService TX = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean run = true;

    public static void start(Context c) {
        Intent i = new Intent(c, LinkService.class);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
    }

    public static SharedPreferences prefs(Context c) { return c.getSharedPreferences("link", 0); }

    /** Sends one message to the unit (queued off the main thread). False when not linked. */
    public static boolean send(final JSONObject o) {
        final Socket s = cur;
        if (s == null) return false;
        TX.execute(new Runnable() {
            public void run() {
                try {
                    synchronized (s) {
                        OutputStream out = s.getOutputStream();
                        out.write((o.toString() + "\n").getBytes(StandardCharsets.UTF_8));
                        out.flush();
                    }
                } catch (Exception e) {
                    try { s.close(); } catch (Exception ignored) { }
                }
            }
        });
        return true;
    }

    /** Sends now, on the caller's thread (big transfers: one piece in memory at a time). */
    public static boolean sendNow(JSONObject o) {
        Socket s = cur;
        if (s == null) return false;
        try {
            synchronized (s) {
                OutputStream out = s.getOutputStream();
                out.write((o.toString() + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            return true;
        } catch (Exception e) {
            try { s.close(); } catch (Exception ignored) { }
            return false;
        }
    }

    public static boolean open(String what) {
        try { return send(new JSONObject().put("t", "open").put("what", what)); } catch (Exception e) { return false; }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        startForeground(1, note("Teyp bekleniyor"));
        new Thread(new Runnable() { public void run() { listenLoop(); } }, "link-listen").start();
        new Thread(new Runnable() { public void run() { dialLoop(); } }, "link-dial").start();
        new Thread(new Runnable() { public void run() { pingLoop(); } }, "link-ping").start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) { return START_STICKY; }

    @Override
    public void onDestroy() {
        run = false;
        try { if (cur != null) cur.close(); } catch (Exception ignored) { }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    // ---- the unit calls us (we are its hotspot)
    private void listenLoop() {
        while (run) {
            try (ServerSocket ss = new ServerSocket()) {
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(PHONE_PORT));
                while (run) {
                    Socket s = ss.accept();
                    serve(s, null);
                }
            } catch (Exception e) {
                sleep(5000);
            }
        }
    }

    // ---- we call the unit: a typed-in address, or the network we share with it. With wireless
    // Android Auto the phone sits on the unit's own Wi-Fi (or Wi-Fi Direct group), so the unit is
    // that network's gateway; the code was learnt the last time the unit called us.
    private void dialLoop() {
        while (run) {
            sleep(5000);
            if (cur != null) continue;
            String ip = prefs(this).getString("ip", "").trim(), code = prefs(this).getString("code", "").trim();
            if (code.length() != 4) continue;
            java.util.LinkedHashSet<String> tries = new java.util.LinkedHashSet<>();
            if (!ip.isEmpty()) tries.add(ip);
            tries.addAll(gateways());
            // Wireless Android Auto puts the phone on the unit's Wi-Fi, which has no internet: Android
            // then keeps mobile data as the default network and a plain socket never reaches the unit.
            // So also dial each Wi-Fi network's own gateway through that network.
            java.util.List<Object[]> viaWifi = wifiGateways();
            for (Object[] g : viaWifi) {
                if (cur != null || !run) break;
                try {
                    Socket s = ((android.net.Network) g[1]).getSocketFactory().createSocket();
                    s.connect(new InetSocketAddress((String) g[0], UNIT_PORT), 1500);
                    serve(s, code);
                } catch (Exception e) {
                    // next candidate
                }
            }
            for (String a : tries) {
                if (cur != null || !run) break;
                try {
                    Socket s = new Socket();
                    s.connect(new InetSocketAddress(a, UNIT_PORT), 1500);
                    serve(s, code);
                } catch (Exception e) {
                    // next candidate
                }
            }
            if (cur == null && !ip.isEmpty()) setStatus("Teyp bulunamadı: " + ip, false);
        }
    }

    /** [gateway address, Network] for every Wi-Fi network the phone is on (also ones without internet). */
    private java.util.List<Object[]> wifiGateways() {
        java.util.List<Object[]> out = new java.util.ArrayList<>();
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            for (android.net.Network n : cm.getAllNetworks()) {
                android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc == null || !nc.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) continue;
                android.net.LinkProperties lp = cm.getLinkProperties(n);
                if (lp == null) continue;
                java.util.LinkedHashSet<String> gws = new java.util.LinkedHashSet<>();
                for (android.net.RouteInfo r : lp.getRoutes()) {
                    java.net.InetAddress g = r.getGateway();
                    if (g instanceof java.net.Inet4Address && !g.isAnyLocalAddress()) gws.add(g.getHostAddress());
                }
                for (android.net.LinkAddress la : lp.getLinkAddresses()) {
                    java.net.InetAddress ia = la.getAddress();
                    if (!(ia instanceof java.net.Inet4Address)) continue;
                    byte[] b = ia.getAddress();
                    String gw = (b[0] & 0xff) + "." + (b[1] & 0xff) + "." + (b[2] & 0xff) + ".1";
                    if (!gw.equals(ia.getHostAddress())) gws.add(gw);
                }
                for (String g : gws) out.add(new Object[]{g, n});
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /** Likely addresses of the unit: the Wi-Fi gateway and the owner of any Wi-Fi Direct group. */
    private java.util.List<String> gateways() {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            int g = wm == null || wm.getDhcpInfo() == null ? 0 : wm.getDhcpInfo().gateway;
            if (g != 0) out.add((g & 0xff) + "." + ((g >> 8) & 0xff) + "." + ((g >> 16) & 0xff) + "." + ((g >> 24) & 0xff));
        } catch (Throwable ignored) { }
        try {
            for (java.net.NetworkInterface ni : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String n = ni.getName();
                if (!n.startsWith("p2p") && !n.startsWith("wlan")) continue;
                for (java.net.InetAddress ia : java.util.Collections.list(ni.getInetAddresses())) {
                    if (!(ia instanceof java.net.Inet4Address) || !ia.isSiteLocalAddress()) continue;
                    byte[] b = ia.getAddress();
                    String gw = (b[0] & 0xff) + "." + (b[1] & 0xff) + "." + (b[2] & 0xff) + ".1";
                    if (!gw.equals(ia.getHostAddress())) out.add(gw);
                }
            }
        } catch (Throwable ignored) { }
        return out;
    }

    private void pingLoop() {
        while (run) {
            sleep(1000);
            if (cur == null) continue;
            // MYDS drops a silent link after 5 s: something every second (what we play, or a ping)
            JSONObject m = MediaWatch.mediaJson();
            try { send(m != null ? m : new JSONObject().put("t", "ping")); } catch (Exception ignored) { }
            JSONObject art = MediaWatch.artJsonIfNew();
            if (art != null) send(art);
            JSONObject nv = MediaWatch.navIfDue();
            if (nv != null) send(nv);
        }
    }

    private void serve(Socket s, String code) {
        try {
            if (cur != null) { try { cur.close(); } catch (Exception ignored) { } }
            cur = s;
            s.setTcpNoDelay(true);
            s.setSoTimeout(8000);
            JSONObject hello = new JSONObject().put("t", "hello").put("name", Build.MODEL);
            if (code != null) hello.put("code", code);
            send(hello);
            CarPhoto.sendToUnit(this);   // the picked car picture, for every theme on the unit
            MediaWatch.forceArt();
            setStatus("Bağlı · " + s.getInetAddress().getHostAddress(), true);
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8), 65536);
            String line;
            while (run && (line = r.readLine()) != null) {
                JSONObject o;
                try { o = new JSONObject(line); } catch (Exception e) { continue; }
                String t = o.optString("t");
                if ("state".equals(t)) {
                    last = o;
                    final Listener l = listener;
                    final JSONObject st = o;
                    if (l != null) main.post(new Runnable() { public void run() { l.onState(st); } });
                } else if ("diag".equals(t)) {
                    // a report from the unit (freeze, sound, SENTINEL): keep it so the user can share it.
                    // Reports that come within 30 min are kept together (a sound report must not wipe
                    // the SENTINEL report asked for a minute earlier).
                    android.content.SharedPreferences p = prefs(this);
                    String prev = p.getString("diag", ""), txt = o.optString("text");
                    boolean recent = System.currentTimeMillis() - p.getLong("diagAt", 0) < 30 * 60000;
                    String all = recent && !prev.isEmpty() && !prev.contains(txt) ? prev + "\n\n" + txt : txt;
                    if (all.length() > 400000) all = all.substring(all.length() - 400000);
                    p.edit().putString("diag", all).putLong("diagAt", System.currentTimeMillis()).apply();
                } else if ("fileOk".equals(t) || "fileErr".equals(t)) {
                    FileSend.status(this, "fileOk".equals(t)
                            ? (o.optBoolean("car") ? "Araç görseli oldu: " : "Teybe geldi: ") + o.optString("name") + "  →  " + o.optString("path").replace("/storage/emulated/0/", "")
                            : "Teyp kaydedemedi: " + o.optString("name") + " (" + o.optString("err") + ")");
                } else if ("trip".equals(t)) {
                    TripSave.piece(this, o.optString("name"), o.optInt("i"), o.optInt("n"), o.optString("d"));
                } else if ("car".equals(t)) {
                    CarPhoto.fromUnit(this, o.optString("png"));
                } else if ("ctl".equals(t)) {
                    MediaWatch.control(o.optString("a"));
                } else if ("hello".equals(t) && o.optString("code").length() == 4) {
                    // the unit called us and told its code: keep it for calling it back later
                    prefs(this).edit().putString("code", o.optString("code")).apply();
                } else if ("hello".equals(t) && o.has("ok") && !o.optBoolean("ok")) {
                    setStatus("Kod yanlış", false);
                    break;
                }
            }
        } catch (Exception ignored) {
        } finally {
            try { s.close(); } catch (Exception ignored) { }
            if (cur == s) { cur = null; setStatus("Teyp bekleniyor", false); }
        }
    }

    private void setStatus(final String st, final boolean isUp) {
        status = st;
        up = isUp;
        try { ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify(1, note(st)); } catch (Exception ignored) { }
        final Listener l = listener;
        if (l != null) main.post(new Runnable() { public void run() { l.onStatus(st, isUp); } });
    }

    private Notification note(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel("link", "Teyp bağlantısı", NotificationManager.IMPORTANCE_MIN));
            b = new Notification.Builder(this, "link");
        } else b = new Notification.Builder(this);
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return b.setSmallIcon(android.R.drawable.stat_sys_data_bluetooth).setContentTitle("MYDS").setContentText(text)
                .setContentIntent(pi).setOngoing(true).build();
    }

    private static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) { } }
}
