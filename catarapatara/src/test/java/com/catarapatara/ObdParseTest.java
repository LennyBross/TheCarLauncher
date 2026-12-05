package com.catarapatara;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** ELM327 answers as the DS4 gives them (engine 7E8 and gearbox 7E9 both reply to broadcast requests). */
public class ObdParseTest {

    @Test public void voltsPlain() { assertEquals(14.8f, Obd.volts("14.8V"), 0.01f); }

    @Test public void voltsIgnoresLateEngineReply() {
        // a late "410C0C3A" in the same buffer used to be glued onto the digits
        assertEquals(12.6f, Obd.volts("410C0C3A\r12.6V\r"), 0.01f);
    }

    @Test public void voltsRejectsNonsense() {
        assertTrue(Float.isNaN(Obd.volts("NO DATA")));
        assertTrue(Float.isNaN(Obd.volts("41.0V")));
        assertTrue(Float.isNaN(Obd.volts(null)));
    }

    @Test public void bitmapJoinsBothUnits() {
        // engine: 01-20 with 05,0B,0C,0D,10…; gearbox: a short list. Either order must give the engine's PIDs.
        String engine = "4100BE3FA813", gearbox = "410018000001";
        long a = Obd.bitmap(gearbox + "\r" + engine + "\r", 0x00);
        long b = Obd.bitmap(engine + "\r" + gearbox + "\r", 0x00);
        assertEquals(a, b);
        assertEquals(0xBE3FA813L | 0x18000001L, a);
    }

    @Test public void bitmapNone() { assertEquals(-1L, Obd.bitmap("NO DATA", 0x20)); }

    @Test public void dataRpm() {
        int[] v = Obd.data("410C0C5E", 0x0C, 2);
        assertEquals(0x0C, v[0]);
        assertEquals(0x5E, v[1]);
        assertEquals(791.5f, ((v[0] << 8) | v[1]) / 4f, 0.01f);
    }

    @Test public void dataMissing() { assertNull(Obd.data("NO DATA", 0x05, 1)); }

    @Test public void pendingAndPermanentCodes() {
        assertEquals("P0401", Obd.codes("47 01 04 01", "47"));
        assertEquals("", Obd.codes("4A 00", "4A"));
        assertEquals("P0401,P2463", Obd.codes("43 02 04 01 24 63"));
    }
}
