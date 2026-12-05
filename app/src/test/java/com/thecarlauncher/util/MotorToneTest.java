package com.thecarlauncher.util;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MotorToneTest {
    /** dB of a sine through the chain (unit volume, small level so the limiter stays out). */
    private static double gainDb(double hz, float bass, float bright, int sr) {
        MotorTone t = new MotorTone(sr);
        t.set(bass, bright);
        int n = sr; float[] x = new float[n];
        for (int i = 0; i < n; i++) x[i] = (float) (1000 * Math.sin(2 * Math.PI * hz * i / sr));
        t.process(x, n, 1f);
        double e = 0; for (int i = n / 2; i < n; i++) e += x[i] * x[i];
        double rms = Math.sqrt(e / (n / 2));
        return 20 * Math.log10(rms / (1000 / Math.sqrt(2)));
    }

    @Test public void subRumbleIsCut() {
        assertTrue(gainDb(30, 1f, 0f, 44100) < -12);
        assertTrue(gainDb(30, 1f, 0f, 24000) < -12);
    }

    @Test public void midsStayAsTheyAre() {
        double g = gainDb(1000, 1f, 0f, 44100);
        assertTrue(Math.abs(g) < 1.0);
    }

    @Test public void bassAndBrightnessMove() {
        assertTrue(gainDb(120, 0.35f, 0f, 44100) < gainDb(120, 1f, 0f, 44100) - 4);
        assertTrue(gainDb(6000, 1f, 1f, 44100) > 5);
    }

    @Test public void limiterKeepsInRange() {
        MotorTone t = new MotorTone(44100); t.set(1f, 1f);
        float[] x = new float[4410];
        for (int i = 0; i < x.length; i++) x[i] = (float) (60000 * Math.sin(2 * Math.PI * 500 * i / 44100.0));
        t.process(x, x.length, 1f);
        for (float v : x) assertTrue(Math.abs(v) <= 32767.5f);
    }
}
