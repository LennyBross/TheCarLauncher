package com.thecarlauncher.util;

import android.app.ActivityManager;
import android.content.Context;

import java.io.File;
import java.io.FileReader;
import java.io.BufferedReader;
import java.util.Locale;

/** Head unit health for the Diagnostics page: CPU temperature, load, free memory. Read on demand, no service. */
public final class Vitals {
    private Vitals() { }

    /** Highest CPU-ish thermal zone in °C, or -1 when the unit hides them. */
    public static float cpuTemp() {
        float best = -1;
        File[] zones = new File("/sys/class/thermal").listFiles();
        if (zones == null) return -1;
        for (File z : zones) {
            if (!z.getName().startsWith("thermal_zone")) continue;
            String type = read(new File(z, "type")).toLowerCase(Locale.ROOT);
            if (type.length() > 0 && !(type.contains("cpu") || type.contains("soc") || type.contains("tsens") || type.contains("ap") || type.contains("board"))) continue;
            try {
                float v = Float.parseFloat(read(new File(z, "temp")).trim());
                if (v > 1000) v /= 1000f;          // millidegrees
                if (v > 0 && v < 150) best = Math.max(best, v);
            } catch (Exception ignored) { }
        }
        return best;
    }

    /** "1,2 · 8 çekirdek" style: the 1-minute load average and the core count. */
    public static String load() {
        String l = read(new File("/proc/loadavg"));
        int cores = Runtime.getRuntime().availableProcessors();
        if (l.length() == 0) return cores + " cores";
        return l.split(" ")[0] + " / " + cores;
    }

    public static String memory(Context c) {
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return (mi.availMem >> 20) + " / " + (mi.totalMem >> 20) + " MB" + (mi.lowMemory ? " !" : "");
        } catch (Exception e) {
            return "—";
        }
    }

    private static String read(File f) {
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String s = r.readLine();
            return s == null ? "" : s;
        } catch (Exception e) {
            return "";
        }
    }
}
