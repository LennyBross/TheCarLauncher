package com.catarapatara;

import static org.junit.Assert.*;

import org.junit.Test;

public class AdapterProfileTest {
    @Test public void vgateByName() {
        assertSame(AdapterProfile.VGATE, AdapterProfile.detect("Android-Vlink", "ELM327 v2.3"));
        assertSame(AdapterProfile.VGATE, AdapterProfile.detect("IOS-Vlink", ""));
        assertFalse(AdapterProfile.VGATE.rawFrames);
        assertTrue(AdapterProfile.VGATE.autoSleep);
    }
    @Test public void genericElm() {
        assertSame(AdapterProfile.GENERIC, AdapterProfile.detect("OBDII", "ELM327 v1.5"));
    }
    @Test public void iphoneName() {
        assertTrue(AdapterProfile.iphoneOnly("IOS-Vlink"));
        assertFalse(AdapterProfile.iphoneOnly("Android-Vlink"));
    }
}
