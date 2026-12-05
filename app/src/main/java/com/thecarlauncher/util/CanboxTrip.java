package com.thecarlauncher.util;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Message;

/**
 * The car's own range, from the canbox: the unit's Topway channel 0x501 carries the canbox frames, and
 * frame 0x33 (the PSA trip computer page, seen in the Carmate test on 05.12: FFFF 01AE 0000…) holds
 * [instant consumption, 2 bytes — FFFF when standing][range in km, 2 bytes]. 0x01AE = 430 km.
 * Listening only: the channel is opened for reading, nothing is ever sent towards the car.
 */
public final class CanboxTrip {
    private CanboxTrip() {}
    private static Object tw;
    private static HandlerThread ht;
    public static volatile int lastRange = -1;
    public static volatile long lastAt;
    public static volatile String status = "kapalı";

    public static synchronized void start() {
        if (tw != null) return;
        try {
            TwSniff.exempt();
            Class<?> k = Class.forName("android.tw.john.TWUtil");
            Object o = k.getConstructor().newInstance();
            int rc = (Integer) k.getMethod("open", short[].class).invoke(o, (Object) new short[]{(short) 0x501});
            if (rc != 0) { status = "open rc=" + rc; return; }
            k.getMethod("start").invoke(o);
            ht = new HandlerThread("canboxtrip"); ht.start();
            Handler h = new Handler(ht.getLooper()) {
                @Override public void handleMessage(Message m) {
                    try {
                        if ((m.what & 0xFFFF) != 0x501 || (m.arg1 & 0xFFFF) != 0x33 || !(m.obj instanceof byte[])) return;
                        byte[] b = (byte[]) m.obj;
                        if (b.length < 4) return;
                        int r = ((b[2] & 0xFF) << 8) | (b[3] & 0xFF);
                        if (r == 0xFFFF || r <= 0 || r >= 2000) return;
                        lastRange = r; lastAt = System.currentTimeMillis();
                    } catch (Throwable ignored) { }
                }
            };
            k.getMethod("addHandler", String.class, Handler.class).invoke(o, "mydstrip", h);
            tw = o;
            status = "açık";
        } catch (Throwable t) {
            status = "hata " + (t.getCause() != null ? t.getCause() : t);
        }
    }
}
