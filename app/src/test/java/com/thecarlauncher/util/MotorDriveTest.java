package com.thecarlauncher.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MotorDriveTest {
    private static final float DT = 240f / 44100f;

    private static MotorDrive drive() {
        MotorDrive d = new MotorDrive();
        d.range(780, 4300, 900, 9000, 1f);
        return d;
    }

    @Test public void idleMapsToVoiceIdle() { assertEquals(900, drive().toVoice(780), 1); }

    @Test public void followsWithoutOvershoot() {
        // a pull from idle to 3000 rpm in 2 s, readings every 150 ms like the ELM327, then steady
        MotorDrive d = drive();
        long t = 1000, next = 1000;
        float target = d.toVoice(3000), max = 0, loadMid = 0;
        for (int i = 0; i < 1000; i++) {
            t += 5;
            if (t >= next) {
                float car = t < 3000 ? 780 + (3000 - 780) * (t - 1000) / 2000f : 3000;
                d.reading(t, car, t < 3000 ? 0.8f : 0.3f);
                next = t + 150;
            }
            d.step(DT, t);
            max = Math.max(max, d.rpm());
            if (t == 2500) loadMid = d.load();
        }
        assertTrue("gas follows: " + loadMid, loadMid > 0.7f);
        assertTrue("overshoot " + max + " > " + target * 1.05f, max <= target * 1.05f);
        assertEquals(target, d.rpm(), target * 0.02f);
    }

    @Test public void lostDataSettlesToIdleThenFades() {
        MotorDrive d = drive();
        d.reading(1000, 3000, 0.5f);
        long t = 1000;
        for (int i = 0; i < 400; i++) { t += 5; d.step(DT, t); }          // 2 s, data stopped after the first
        assertTrue("still audible", d.volume() > 0.5f);
        for (int i = 0; i < 1800; i++) { t += 5; d.step(DT, t); }         // 11 s
        assertTrue("faded", d.volume() < 0.05f);
        assertTrue("near idle", d.rpm() < 1500);
    }

    @Test public void engineOffIsSilent() {
        MotorDrive d = drive();
        d.reading(1000, 0, 0);
        long t = 1000;
        for (int i = 0; i < 400; i++) { t += 5; d.step(DT, t); }
        assertTrue(d.volume() < 0.05f);
    }
}
