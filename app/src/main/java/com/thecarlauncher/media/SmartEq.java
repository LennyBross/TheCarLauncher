package com.thecarlauncher.media;

import android.content.Context;
import android.media.AudioManager;
import android.media.audiofx.Visualizer;
import android.os.Handler;
import android.os.Looper;

/**
 * Akıllı EQ: listens to what the unit is playing (Visualizer on the output mix, needs RECORD_AUDIO)
 * and steers the Hi-Fi curve on top of the chosen preset:
 *  - clipping: flat-topped waveform peaks (consecutive samples at full scale) raise the headroom
 *    1 dB at a time, up to 8 dB; after 30 s without any it gives 0.5 dB back
 *  - tonal balance: long-run (≈12 s) bass/mid and treble/mid energy is compared with a balanced
 *    reference (roughly a −3 dB/octave music spectrum, slightly bass-up for a cabin) and nudged
 *    toward it, at most −5…+3 dB bass and −4…+3 dB treble, 0.25 dB per step
 *  - low volume: more bass and some treble at low volume (equal-loudness), none above half volume
 *  - a limiter on the output (DynamicsProcessing, Android 9+) where the unit's audio HAL has one
 * Everything is slow and bounded, so it never pumps or jumps. Corrections are read by {@link Tone}.
 */
final class SmartEq {
    private final Context app;
    private final Tone tone;
    private final Handler h = new Handler(Looper.getMainLooper());
    private Visualizer v;
    private Object limiter;          // android.media.audiofx.DynamicsProcessing on API 28+
    private boolean running;
    volatile float low, high, head, loudLow, loudHigh;
    volatile int clipsShown;          // clips seen in the last minute (shown on the page)
    volatile String err = "";
    volatile boolean listening, limiterOn;
    private double emaLM = Double.NaN, emaHM = Double.NaN;
    private long lastClip, lastStep;
    private int clipWin;
    private final long[] clipTimes = new long[64];
    private int clipN;

    SmartEq(Context c, Tone t) { app = c; tone = t; }

    synchronized void start() {
        if (running) return;
        running = true;
        err = "";
        openVisualizer();
        startLimiter();
        h.post(tick);
    }

    private int retry;
    private void openVisualizer() {
        try {
            if (app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                err = "Ses dinleme izni yok"; listening = false;
            } else {
                v = new Visualizer(0);
                v.setEnabled(false);
                int[] r = Visualizer.getCaptureSizeRange();
                v.setCaptureSize(Math.min(1024, r[1]));
                v.setEnabled(true);
                listening = true; err = "";
            }
        } catch (Throwable t) {
            listening = false; err = "Ünite sesi dinletmiyor (" + t.getClass().getSimpleName() + ")";
        }
    }

    synchronized void stop() {
        running = false;
        h.removeCallbacks(tick);
        try { if (v != null) { v.setEnabled(false); v.release(); } } catch (Throwable ignored) { }
        v = null; listening = false;
        try { if (limiter != null) ((android.media.audiofx.AudioEffect) limiter).release(); } catch (Throwable ignored) { }
        limiter = null; limiterOn = false;
        low = high = head = loudLow = loudHigh = 0;
    }

    @android.annotation.TargetApi(28)
    private void startLimiter() {
        if (android.os.Build.VERSION.SDK_INT < 28) return;
        try {
            android.media.audiofx.DynamicsProcessing.Config cfg = new android.media.audiofx.DynamicsProcessing.Config.Builder(
                    android.media.audiofx.DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
                    false, 0, false, 0, false, 0, true).build();
            android.media.audiofx.DynamicsProcessing dp = new android.media.audiofx.DynamicsProcessing(1000, 0, cfg);
            // attack 1 ms, release 60 ms, ratio 10:1, threshold −1.5 dBFS, no post gain
            dp.setLimiterAllChannelsTo(new android.media.audiofx.DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1.5f, 0f));
            dp.setEnabled(true);
            limiter = dp; limiterOn = true;
        } catch (Throwable t) {
            limiterOn = false;
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            if (v == null && ++retry % 40 == 0) openVisualizer();   // permission granted later
            try { listen(); } catch (Throwable ignored) { }
            loudness();
            long now = System.currentTimeMillis();
            if (now - lastStep > 2000) { lastStep = now; step(now); }
            h.postDelayed(this, 250);
        }
    };

    private void listen() {
        if (v == null) return;
        int n = v.getCaptureSize();
        byte[] w = new byte[n];
        if (v.getWaveForm(w) != Visualizer.SUCCESS) return;
        // silence / pause: nothing to learn from
        double rms = 0;
        for (byte b : w) { int x = (b & 0xff) - 128; rms += x * x; }
        rms = Math.sqrt(rms / n);
        if (rms < 6) return;
        // flat tops: 3+ consecutive samples pinned at full scale = the wave was cut (clipping)
        int runs = 0, run = 0;
        for (byte b : w) {
            int x = b & 0xff;
            if (x >= 254 || x <= 1) { if (++run == 3) runs++; } else run = 0;
        }
        if (runs >= 2) clipWin++;

        byte[] f = new byte[n];
        if (v.getFft(f) != Visualizer.SUCCESS) return;
        double sr = v.getSamplingRate() / 1000.0;
        double pl = 0, pm = 0, ph = 0; int nl = 0, nm = 0, nh = 0;
        for (int k = 1; k < n / 2; k++) {
            double hz = k * sr / n;
            double re = f[2 * k], im = f[2 * k + 1], p = re * re + im * im;
            if (hz >= 40 && hz < 150) { pl += p; nl++; }
            else if (hz >= 300 && hz < 2000) { pm += p; nm++; }
            else if (hz >= 3000 && hz < 10000) { ph += p; nh++; }
        }
        if (nl == 0 || nm == 0 || nh == 0 || pm <= 0) return;
        double lm = 10 * Math.log10((pl / nl + 1e-9) / (pm / nm)), hm = 10 * Math.log10((ph / nh + 1e-9) / (pm / nm));
        emaLM = Double.isNaN(emaLM) ? lm : emaLM + 0.02 * (lm - emaLM);
        emaHM = Double.isNaN(emaHM) ? hm : emaHM + 0.02 * (hm - emaHM);
    }

    private static final double TARGET_LM = 9, TARGET_HM = -9;

    private void step(long now) {
        boolean changed = false;
        if (clipWin > 0) {
            if (head < 8) { head = Math.min(8, head + 1); changed = true; }
            lastClip = now;
            clipTimes[clipN++ % clipTimes.length] = now;
        } else if (head > 0 && now - lastClip > 30000) {
            head = Math.max(0, head - 0.5f); lastClip = now - 20000; changed = true;
        }
        clipWin = 0;
        int c = 0; for (long t : clipTimes) if (t > 0 && now - t < 60000) c++;
        clipsShown = c;
        if (!Double.isNaN(emaLM)) {
            float want = (float) Math.max(-5, Math.min(3, 0.5 * (TARGET_LM - emaLM)));
            float nl = low + Math.max(-0.25f, Math.min(0.25f, want - low));
            if (Math.abs(nl - low) > 0.01f) { low = nl; changed = true; }
        }
        if (!Double.isNaN(emaHM)) {
            float want = (float) Math.max(-4, Math.min(3, 0.5 * (TARGET_HM - emaHM)));
            float nh = high + Math.max(-0.25f, Math.min(0.25f, want - high));
            if (Math.abs(nh - high) > 0.01f) { high = nh; changed = true; }
        }
        if (changed) tone.smartChanged();
    }

    /** Equal-loudness: at low volume the ear loses bass first, then treble. */
    private void loudness() {
        try {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            float frac = am.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            float k = Math.max(0, (0.5f - frac) / 0.5f);
            float nl = Math.round(k * 4 * 4) / 4f, nh = Math.round(k * 1.5f * 4) / 4f;
            if (nl != loudLow || nh != loudHigh) { loudLow = nl; loudHigh = nh; tone.smartChanged(); }
        } catch (Throwable ignored) { }
    }

    /** dB to add at frequency f (Hz): shelves for bass (full below 120 Hz) and treble (full above 4 kHz). */
    float at(double f) {
        double lo = f <= 120 ? 1 : f >= 400 ? 0 : (Math.log(400 / f) / Math.log(400 / 120.0));
        double hi = f >= 4000 ? 1 : f <= 1500 ? 0 : (Math.log(f / 1500) / Math.log(4000 / 1500.0));
        return (float) (lo * (low + loudLow) + hi * (high + loudHigh));
    }
}
