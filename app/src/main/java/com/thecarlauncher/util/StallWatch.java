package com.thecarlauncher.util;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * The black box: a background thread checks every second that the main thread still answers. When it
 * has been stuck for 2 s (Android shows "not responding" at 5 s) the main thread's stack is written down
 * once per stall, kept in stalls.txt (last few), readable from the console ("donma") and sent to the
 * phone app, so a freeze can be reported without remote access.
 */
public final class StallWatch {
    private static final long LIMIT = 2000;
    private static volatile long beat;
    private static volatile String last = "";
    private static File file;
    private static Thread th;
    /** Told on each recorded stall (from the watchdog thread). */
    public static volatile Runnable onStall;

    private static Context app;

    public static synchronized void start(Context c) {
        if (th != null) return;
        app = c.getApplicationContext();
        file = new File(c.getFilesDir(), "stalls.txt");
        try { if (file.exists()) last = new String(java.nio.file.Files.readAllBytes(file.toPath()), "UTF-8"); } catch (Throwable ignored) { }
        final Handler main = new Handler(Looper.getMainLooper());
        final Runnable tick = new Runnable() { public void run() { beat = android.os.SystemClock.uptimeMillis(); } };
        beat = android.os.SystemClock.uptimeMillis();
        th = new Thread(new Runnable() {
            public void run() {
                boolean reported = false;
                while (true) {
                    main.post(tick);
                    try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
                    long stuck = android.os.SystemClock.uptimeMillis() - beat;
                    if (stuck > LIMIT && !reported) {
                        reported = true;
                        record(stuck);
                    } else if (stuck < LIMIT) {
                        reported = false;
                    }
                }
            }
        }, "myds-stallwatch");
        th.setDaemon(true);
        th.start();
    }

    /** What MyDS shows right now (theme page, live map), set by the theme screen: says where a freeze happened. */
    public static volatile String where = "";

    /** Version and drawing mode at the time of a freeze (does lite help?). */
    private static String drawMode() {
        if (app == null) return "";
        String v = "";
        try { v = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName; } catch (Throwable ignored) { }
        boolean lite = false;
        try { lite = Prefs.bool(app, "ui_lite", false); } catch (Throwable ignored) { }
        return " · " + v + (lite ? " · sade çizim açık" : " · sade çizim kapalı");
    }

    private static void record(long stuck) {
        StringBuilder b = new StringBuilder();
        b.append("== ").append(new SimpleDateFormat("dd.MM HH:mm:ss", Locale.US).format(new Date()))
                .append("  ana iş parçacığı ").append(stuck).append(" ms takıldı · ").append(where.isEmpty() ? "?" : where)
                .append(drawMode()).append('\n');
        for (StackTraceElement e : Looper.getMainLooper().getThread().getStackTrace()) b.append("  at ").append(e).append('\n');
        String rep = b.toString();
        String all = rep + "\n" + last;
        if (all.length() > 12000) all = all.substring(0, 12000);
        last = all;
        try (FileOutputStream o = new FileOutputStream(file)) { o.write(all.getBytes("UTF-8")); } catch (Throwable ignored) { }
        try { PhoneLink.send(new JSONObject().put("t", "diag").put("text", rep)); } catch (Throwable ignored) { }
        EventLog.add("UI", "error", "ekran " + stuck + " ms dondu · " + (where.isEmpty() ? "?" : where));
        Runnable r = onStall;
        if (r != null) try { r.run(); } catch (Throwable ignored) { }
    }

    /** The recorded stalls, newest first ("" when none). */
    public static String report() { return last; }

    public static void clear() {
        last = "";
        try { if (file != null) file.delete(); } catch (Throwable ignored) { }
    }

    private StallWatch() { }
}
