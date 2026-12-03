package com.catarapatara;

import java.util.Locale;

/**
 * What MyDS knows about an OBD adapter. The reference adapter is the Vgate iCar Pro 2S (Bluetooth 5.2,
 * maker: ELM327 v2.3 command set, sleeps by itself when the car is off). It shows two Bluetooth names:
 * "Android-Vlink" (classic SPP, the one to use on Android) and "IOS-Vlink" (BLE, meant for iPhones).
 * Measured on the DS4 (03.12.2026): ATZ answers "ELM327 v2.3"; ATSH/ATCRA/ATAT/ATST work; turning CAN
 * formatting off (ATCAF0) and sending a raw frame dropped its Bluetooth link, so rawFrames is false.
 */
public final class AdapterProfile {
    public final String key, label;
    /** Raw CAN frames with formatting off (ATCAF0) are safe on this adapter. */
    public final boolean rawFrames;
    /** Several PIDs in one request (010C49) and the "1 answer" suffix work. */
    public final boolean multiPid;
    /** The adapter sleeps by itself when nobody talks to it (MyDS stops talking when the car is off). */
    public final boolean autoSleep;

    private AdapterProfile(String key, String label, boolean raw, boolean multi, boolean sleep) {
        this.key = key; this.label = label; rawFrames = raw; multiPid = multi; autoSleep = sleep;
    }

    public static final AdapterProfile VGATE = new AdapterProfile("vgate", "Vgate iCar Pro", false, true, true);
    public static final AdapterProfile GENERIC = new AdapterProfile("elm", "ELM327", true, true, false);

    public static AdapterProfile detect(String btName, String atz) {
        String n = btName == null ? "" : btName.toLowerCase(Locale.ROOT);
        String z = atz == null ? "" : atz.toLowerCase(Locale.ROOT);
        if (n.contains("vlink") || n.contains("icar") || n.contains("vgate") || z.contains("vgate")) return VGATE;
        return GENERIC;
    }

    /** "IOS-Vlink" is the iPhone (BLE) face of a Vgate: on Android the classic "Android-Vlink" is the right one. */
    public static boolean iphoneOnly(String btName) {
        return btName != null && btName.toLowerCase(Locale.ROOT).startsWith("ios-vlink");
    }
}
