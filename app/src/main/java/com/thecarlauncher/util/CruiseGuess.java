package com.thecarlauncher.util;

import java.util.ArrayDeque;

/**
 * The car does not tell MyDS when cruise control is on (neither the canbox nor the engine ECU),
 * but the drive recording shows it plainly: the speed holds within ±1 km/h for long stretches.
 * Guess "on" after 10 s held above 30 km/h; "off" when the speed leaves the set value by more than
 * 2 km/h or drops under 25. Also the dashboard offset: this DS4's speedometer reads about
 * 3.5 km/h above the real (OBD) speed: cruise "60" on the dash = 56-57 from OBD (04.12 drive).
 */
public final class CruiseGuess {
    private static final ArrayDeque<float[]> ring = new ArrayDeque<>();
    private static boolean on;
    private static float set;

    /** Real speed (km/h, from OBD) to what the dashboard shows. */
    public static float dash(android.content.Context c, float kmh) {
        float off = Prefs.integer(c, "speed_offset10", 35) / 10f;
        if (kmh <= 0 || off == 0) return kmh;
        return kmh + off * Math.min(1f, kmh / 20f);   // the full offset from 20 km/h up
    }

    public static synchronized void feed(float kmh) {
        long now = System.currentTimeMillis();
        if (!ring.isEmpty() && now - (long) ring.peekLast()[0] < 400) return;   // ~2 samples a second is plenty
        ring.addLast(new float[]{now, kmh});
        while (!ring.isEmpty() && now - (long) ring.peekFirst()[0] > 12000) ring.removeFirst();
        if (on) {
            float mx = -1, mn = 999;
            for (float[] p : ring) if (now - (long) p[0] <= 3000) { mx = Math.max(mx, p[1]); mn = Math.min(mn, p[1]); }
            if (kmh < 25 || Math.abs(mx - set) > 2 || Math.abs(mn - set) > 2) on = false;
            return;
        }
        if (kmh < 30 || ring.size() < 12 || now - (long) ring.peekFirst()[0] < 9500) return;
        float mx = -1, mn = 999, sum = 0; int n = 0;
        for (float[] p : ring) if (now - (long) p[0] <= 10000) { mx = Math.max(mx, p[1]); mn = Math.min(mn, p[1]); sum += p[1]; n++; }
        if (n >= 8 && mx - mn <= 1.2f) { on = true; set = sum / n; }
    }

    public static synchronized boolean on() { return on; }
    public static synchronized float set() { return set; }
}
