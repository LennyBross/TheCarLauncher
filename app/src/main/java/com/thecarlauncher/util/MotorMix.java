package com.thecarlauncher.util;

/**
 * Motor sesi, sound side: plays the recorded loops at any rpm. The 2 nearest rpm points × on / off
 * throttle are pitched to the exact rpm and crossfaded with constant-power curves (cos/sin), like
 * the loop engines in racing games. Lifting off at high revs adds overrun crackle.
 *
 * Pure Java (no Android): MotorLoops feeds it on the unit, the desktop renderer uses the same code.
 */
public final class MotorMix {
    private final short[][][] loop;      // [rpm point][0 = on, 1 = off]
    private final float[] rpmPts;
    private final int pts, sr;
    private final float[][] phase, gain;
    private final float lr0, lrN, idle;
    private final java.util.Random rnd = new java.util.Random(7);
    private float thrSlow, crackleLeft, burstLeft, burstAmp, burstDecay, gapLeft;
    private float rz1, rz2, ra1, ra2, thump, thumpPh;

    public MotorMix(short[][][] loop, float[] rpmPts, int sr, float idle) {
        this.loop = loop; this.rpmPts = rpmPts; this.sr = sr; this.idle = idle;
        pts = rpmPts.length;
        phase = new float[pts][2]; gain = new float[pts][2];
        lr0 = (float) Math.log(rpmPts[0]); lrN = (float) Math.log(rpmPts[pts - 1]);
    }

    /** Fills mix (raw sample units, not yet scaled by the volume) for rpm and throttle 0…1. */
    public void render(float rpm, float thr, float pops, float[] mix) {
        int block = mix.length;
        float x = ((float) Math.log(Math.max(rpmPts[0], Math.min(rpmPts[pts - 1], rpm))) - lr0) / (lrN - lr0) * (pts - 1);
        int i0 = Math.min(pts - 2, (int) x);
        float w = x - i0;
        float gOn = (float) Math.sin(thr * Math.PI / 2), gOff = (float) Math.cos(thr * Math.PI / 2);
        float gLo = (float) Math.cos(w * Math.PI / 2), gHi = (float) Math.sin(w * Math.PI / 2);
        java.util.Arrays.fill(mix, 0f);
        for (int i = 0; i < pts; i++) for (int t = 0; t < 2; t++) {
            float want = (i == i0 ? gLo : i == i0 + 1 ? gHi : 0f) * (t == 0 ? gOn : gOff);
            float g = gain[i][t];
            if (g < 1e-4f && want < 1e-4f) { gain[i][t] = 0; continue; }
            short[] a = loop[i][t];
            int L = a.length;
            if (L < 2) continue;
            float rate = rpm / rpmPts[i], ph = phase[i][t], dg = (want - g) / block;
            for (int n = 0; n < block; n++) {
                int k = (int) ph; float fr = ph - k;
                int k1 = k + 1 == L ? 0 : k + 1;
                mix[n] += (a[k] + (a[k1] - a[k]) * fr) * g;
                g += dg;
                ph += rate; if (ph >= L) ph -= L;
            }
            phase[i][t] = ph; gain[i][t] = want;
        }
        crackle(rpm, thr, pops, mix);
    }

    // overrun crackle: the demand fell fast while the engine was revving → short noise bursts through a resonator + a low thump
    private void crackle(float rpm, float thr, float pops, float[] mix) {
        int block = mix.length;
        thrSlow += (thr - thrSlow) * 0.02f * (block / 240f);
        if (pops > 0.01f && crackleLeft <= 0 && thrSlow - thr > 0.3f && rpm > idle * 2.0f) {
            crackleLeft = sr * (0.6f + 0.9f * pops) * (0.7f + rnd.nextFloat() * 0.6f);
            gapLeft = 0;
        }
        if (crackleLeft <= 0 && burstLeft <= 0) return;
        for (int n = 0; n < block; n++) {
            if (burstLeft <= 0 && crackleLeft > 0 && --gapLeft <= 0) {
                boolean big = rnd.nextFloat() < 0.18f;
                burstLeft = sr * (big ? 0.035f : 0.006f + rnd.nextFloat() * 0.012f);
                burstAmp = 9000f * pops * (big ? 1.6f : 0.35f + rnd.nextFloat() * 0.65f) * Math.min(1f, crackleLeft / (sr * 0.4f) + 0.3f);
                burstDecay = (float) Math.exp(-1.0 / (sr * (big ? 0.012f : 0.003f)));
                gapLeft = sr * (0.015f + rnd.nextFloat() * (big ? 0.12f : 0.07f));
                if (big) { thump = burstAmp * 0.9f; thumpPh = 0; }
                double f0 = 900 + rnd.nextFloat() * 1700, r = 0.93;
                ra1 = (float) (2 * r * Math.cos(2 * Math.PI * f0 / sr)); ra2 = (float) (-r * r);
            }
            float nz = 0;
            if (burstLeft > 0) { nz = (rnd.nextFloat() * 2 - 1) * burstAmp; burstAmp *= burstDecay; burstLeft--; }
            float y = nz * 0.08f + ra1 * rz1 + ra2 * rz2;
            rz2 = rz1; rz1 = y;
            float th = 0;
            if (thump > 1) { th = (float) Math.sin(thumpPh) * thump; thumpPh += 2 * Math.PI * 70 / sr; thump *= 0.9985f; }
            mix[n] += y + th;
            if (crackleLeft > 0) crackleLeft--;
        }
    }
}
