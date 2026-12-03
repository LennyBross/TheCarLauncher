package com.thecarlauncher.util;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * Diagnostic Logger: one timeline of what happened across the modules (OBD, Bluetooth, Wi-Fi, phone link,
 * Android Auto, media, screen), so a chain like "Android Auto started → Wi-Fi changed → OBD stopped" can be
 * seen. Last 600 events in memory, appended to events.log (rotated at 256 KB, one old copy kept).
 * No personal data: no song titles, no addresses, no codes.
 */
public final class EventLog {
    public static final class E {
        public final long t; public final String mod, type, text;
        E(long t, String m, String ty, String tx) { this.t = t; mod = m; type = ty; text = tx; }
    }

    private static final int MAX = 600;
    private static final long FILE_MAX = 256 * 1024;
    private static final ArrayDeque<E> ring = new ArrayDeque<>();
    private static File file;

    public static synchronized void init(Context c) {
        if (file == null) file = new File(c.getFilesDir(), "events.log");
    }

    /** module: OBD, BT, WIFI, LINK, AA, MEDIA, UI, SYS, SENTINEL · type: up, down, change, error, fix, info */
    public static void add(String module, String type, String text) {
        E e = new E(System.currentTimeMillis(), module, type, text == null ? "" : text);
        synchronized (EventLog.class) {
            ring.addLast(e);
            while (ring.size() > MAX) ring.removeFirst();
            write(e);
        }
    }

    private static void write(E e) {
        if (file == null) return;
        try {
            if (file.length() > FILE_MAX) {
                File old = new File(file.getParentFile(), "events.old.log");
                old.delete();
                file.renameTo(old);
            }
            try (FileOutputStream o = new FileOutputStream(file, true)) { o.write((line(e) + "\n").getBytes("UTF-8")); }
        } catch (Throwable ignored) { }
    }

    public static String line(E e) {
        return new SimpleDateFormat("dd.MM HH:mm:ss", Locale.US).format(new Date(e.t)) + "  " + pad(e.mod) + " " + pad(e.type) + " " + e.text;
    }

    private static String pad(String s) { return (s + "        ").substring(0, Math.max(8, s.length())); }

    /** Events of the last ms milliseconds, oldest first. */
    public static synchronized List<E> since(long ms) {
        long from = System.currentTimeMillis() - ms;
        List<E> out = new ArrayList<>();
        for (E e : ring) if (e.t >= from) out.add(e);
        return out;
    }

    /** The last n events as text, newest last. */
    public static synchronized String tail(int n) {
        StringBuilder b = new StringBuilder();
        int skip = Math.max(0, ring.size() - n), i = 0;
        for (Iterator<E> it = ring.iterator(); it.hasNext(); i++) { E e = it.next(); if (i >= skip) b.append(line(e)).append('\n'); }
        return b.toString();
    }

    public static synchronized JSONArray json(int n) {
        JSONArray a = new JSONArray();
        int skip = Math.max(0, ring.size() - n), i = 0;
        for (E e : ring) {
            if (i++ < skip) continue;
            try { a.put(new JSONObject().put("t", e.t).put("m", e.mod).put("y", e.type).put("x", e.text)); } catch (Exception ignored) { }
        }
        return a;
    }

    private EventLog() { }
}
