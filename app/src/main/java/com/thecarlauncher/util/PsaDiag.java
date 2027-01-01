package com.thecarlauncher.util;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * PSA's own diagnostic data, read through the ELM327 — READ ONLY.
 *
 * The identifiers and their layout come from PSA-RE (github.com/prototux/PSA-RE, Apache License 2.0),
 * compiled into assets/psa/catalog.json by tools/psa_catalog.py. Only these services are ever sent:
 * session open/close (KWP 10 C0 / 10 81, 81 / 82), read 21 LID (KWP), read 22 DID (UDS) and read faults 17 FF 00.
 * Nothing is written, coded, reset, cleared or tested on the car.
 *
 * The DS4's 1.6 e-HDi engine ECU (SID807) speaks PSA KWP on 6A8/688: it gives the real turbo pressure
 * (the OBD MAP PID stops at 255 kPa), the particle filter (soot, ash, distance since regeneration,
 * additive tank) and more. Whether it answers through this car's gateway is what the probe finds out.
 */
public final class PsaDiag {

    private PsaDiag() { }

    /** Short Turkish names for the values worth showing; the rest keep PSA-RE's English text. */
    private static final Map<String, String> TR = new LinkedHashMap<>();
    static {
        TR.put("ENGINE_SPEED", "Devir");
        TR.put("ENGINE_STATUS", "Motor durumu");
        TR.put("TURBO_PRESSURE_MEASURED", "Turbo basıncı (ölçülen)");
        TR.put("TURBO_PRESSURE_REFERENCE_VALUE", "Turbo basıncı (istenen)");
        TR.put("ATMOSPHERIC_PRESSURE", "Atmosfer basıncı");
        TR.put("AIR_TEMPERATURE_INLET_MANIFOLD", "Emme manifoldu sıcaklığı");
        TR.put("AIR_TEMPERATURE_AIR_FLOW_SENSOR", "Hava debimetresi sıcaklığı");
        TR.put("TURBO_POSITION_REFERENCE_VALUE", "Turbo kanat konumu (istenen)");
        TR.put("TOTAL_WEIGHT_SOOT_PARTICLE_FILTER", "DPF is yükü");
        TR.put("ASH_LEVEL_PARTICLE_FILTER", "DPF kül seviyesi");
        TR.put("DISTANCE_REMAINING_BEFORE_REPLACEMENT_PARTICLE", "DPF değişimine kalan");
        TR.put("DIFFERENCE_PRESSURE_BETWEEN_PARTICULATE_EMISSION", "DPF fark basıncı");
        TR.put("VOLUME_ADDITIVE_TANK", "Katkı deposu hacmi (Eolys)");
        TR.put("AMOUNT_ADDITIVE_ADDITIVE_TANK", "Katkı deposunda kalan (Eolys)");
        TR.put("PARTICLE_FILTER_UPSTREAM_TEMPERATURE", "DPF giriş sıcaklığı");
        TR.put("STATUS_REGENERATION", "DPF rejenerasyonu");
        TR.put("AUTHORISATION_OF_REGENERATION", "Rejenerasyon izni");
        TR.put("MINIMUM_ADDITIVE_LEVEL", "Katkı en düşük seviye");
        TR.put("DISTANCE_TRAVELLED_SINCE_LAST_REGENERATION", "Son rejenerasyondan beri");
        TR.put("AVERAGE_DISTANCE_BETWEEN_LAST_10_REGENERATIONS", "Ortalama rejenerasyon aralığı");
        TR.put("COOLANT_TEMPERATURE", "Motor suyu");
        TR.put("AIR_CONDITIONING_CIRCUIT_PRESSURE", "Klima gaz basıncı");
        TR.put("FAN_ASSEMBLY_SPEED_MEASUREMENT", "Fan hızı");
        TR.put("VEHICLE_SPEED", "Hız");
        TR.put("CLUTCH_PEDAL", "Debriyaj pedalı");
        TR.put("PRINCIPAL_BRAKE_PEDAL", "Fren pedalı");
        TR.put("ACCELERATOR_PEDAL_POSITION", "Gaz pedalı");
    }

    private static volatile long busyUntil;

    /** True while a probe holds the adapter (the normal OBD rounds pause): SENTINEL must not "repair" that. */
    public static boolean busy() { return System.currentTimeMillis() < busyUntil; }

    private static volatile String last = "";
    private static volatile JSONObject lastJson = new JSONObject();

    public static String last() { return last; }
    public static JSONObject lastJson() { return lastJson; }

    /** The whole probe: a few seconds to about a minute when nothing answers. Call off the main thread. */
    private static final java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean();

    public static String probe(Context c) {
        if (!running.compareAndSet(false, true)) return "PSA testi zaten sürüyor, bitince sonucu gönderecek. Bir kez basman yeterli.";
        try { return probe0(c); } finally { running.set(false); }
    }

    private static String probe0(Context c) {
        StringBuilder sb = new StringBuilder("MyDS · PSA okuma testi (yalnız okuma)\n");
        sb.append("Kaynak: PSA-RE (prototux/PSA-RE), Apache 2.0\n");
        JSONObject res = new JSONObject();
        busyUntil = System.currentTimeMillis() + 5 * 60000;
        try {
            if (com.catarapatara.Obd.raw("ATI") == null) return done(sb.append("\nOBD adaptörü bağlı değil: kontak açıkken, OBD bağlıyken tekrar dene.\n"), res);
            JSONObject cat = catalog(c);
            JSONArray ecus = cat.getJSONArray("ecus");
            for (int e = 0; e < ecus.length(); e++) {
                JSONObject ecu = ecus.getJSONObject(e);
                sb.append("\n== ").append(ecu.getString("name")).append(" · ").append(ecu.getString("proto"))
                        .append(" ").append(ecu.getString("tx")).append('/').append(ecu.getString("rx")).append(" ==\n");
                res.put(ecu.getString("key"), "KWP-PSA2000".equals(ecu.getString("proto")) ? kwp(ecu, sb) : uds(ecu, sb));
            }
            // the BSI did not answer UDS: ask its identification in PSA KWP (cabin opener 10 C0, then 81)
            sb.append("\n== BSI · KWP-PSA2000 752/652 (yalnız kimlik) ==\n");
            String bh = "ATSH752;ATCRA652;ATH0;ATCAF1;ATFCSH752;ATFCSD300000;ATFCSM1;";
            for (String[] o : new String[][]{{"10C0", "1081"}, {"81", "82"}}) {
                String r = com.catarapatara.Obd.raw(bh + o[0] + ";2180");
                sb.append(o[0]).append(": ").append(oneLine(r)).append('\n');
                String b = answer(r, "2180");
                if (b != null && b.startsWith("6180")) { com.catarapatara.Obd.raw(bh + o[1]); sb.append("→ BSI KWP konuşuyor (").append(o[0]).append(")\n"); break; }
            }
        } catch (Throwable t) {
            sb.append("\nHATA: ").append(t).append('\n');
        } finally {
            try { com.catarapatara.Obd.raw(com.catarapatara.Obd.restoreCmds()); } catch (Throwable ignored) { }
            busyUntil = System.currentTimeMillis() + 5000;   // a few seconds for the normal rounds to come back
        }
        return done(sb, res);
    }

    private static String done(StringBuilder sb, JSONObject res) {
        last = sb.toString(); lastJson = res;
        try { EventLog.add("obd", "psa", "PSA okuma testi bitti"); } catch (Throwable ignored) { }
        return last;
    }

    // ---- KWP (engine): find an opener that works, read every LID, close

    private static JSONObject kwp(JSONObject ecu, StringBuilder sb) throws Exception {
        JSONObject out = new JSONObject();
        String head = head(ecu);
        JSONArray items = ecu.getJSONArray("items");
        String probeLid = "21" + items.getJSONObject(0).getString("id");
        // 1) plain read, 2) PSA cabin session 10 C0, 3) start communication 81 (powertrain on the IS bus)
        String[][] openers = {{"", ""}, {"10C0;", "1081"}, {"81;", "82"}};
        String[] use = null;
        for (String[] o : openers) {
            String r = com.catarapatara.Obd.raw(head + o[0] + probeLid);
            String body = answer(r, probeLid);
            sb.append("deneme ").append(o[0].isEmpty() ? "doğrudan" : o[0].replace(";", "")).append(": ").append(oneLine(r)).append('\n');
            if (body != null && body.startsWith("61")) { use = o; break; }
        }
        if (use == null) { sb.append("→ cevap yok. Bu beyne bu adresten ulaşılamıyor.\n"); out.put("ok", false); return out; }
        out.put("ok", true); out.put("opener", use[0].isEmpty() ? "direct" : use[0].replace(";", ""));
        JSONObject vals = new JSONObject();
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.getJSONObject(i);
            String req = "21" + it.getString("id");
            String r = com.catarapatara.Obd.raw(head + use[0] + req);
            String body = answer(r, req);
            if (body == null || !body.startsWith("61" + it.getString("id"))) { sb.append(req).append(": ").append(oneLine(r)).append('\n'); continue; }
            decode(it, hexToBytes(body.substring(4)), vals, sb);
        }
        // stored faults: READ only (17 FF 00). Clearing (14) is never sent.
        String fr = com.catarapatara.Obd.raw(head + use[0] + "17FF00");
        String fb = answer(fr, "17FF00");
        JSONArray faults = new JSONArray();
        if (fb != null && fb.startsWith("57") && fb.length() >= 4) {
            JSONObject names = ecu.optJSONObject("dtcs");
            int n = Integer.parseInt(fb.substring(2, 4), 16);
            sb.append("-- Kayıtlı arıza kodları: ").append(n).append('\n');
            for (int i = 0; i < n && 4 + i * 6 + 6 <= fb.length(); i++) {
                int v = Integer.parseInt(fb.substring(4 + i * 6, 8 + i * 6), 16);
                String code = "PCBU".charAt(v >> 14) + String.format(Locale.US, "%04X", v & 0x3FFF);
                String st = fb.substring(8 + i * 6, 10 + i * 6);
                String name = names == null ? "" : names.optString(code, "");
                faults.put(new JSONObject().put("code", code).put("status", st).put("name", name));
                sb.append("   ").append(code).append(" (durum ").append(st).append(") ").append(name).append('\n');
            }
        } else sb.append("17FF00: ").append(oneLine(fr)).append('\n');
        out.put("faults", faults);
        if (!use[1].isEmpty()) com.catarapatara.Obd.raw(head + use[1]);
        out.put("values", vals);
        return out;
    }

    // ---- UDS (BSI): ask a handful, stop early when the first three stay silent

    private static JSONObject uds(JSONObject ecu, StringBuilder sb) throws Exception {
        JSONObject out = new JSONObject(), vals = new JSONObject();
        String head = head(ecu);
        JSONArray items = ecu.getJSONArray("items");
        int silent = 0, got = 0;
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.getJSONObject(i);
            String req = "22" + it.getString("id");
            String r = com.catarapatara.Obd.raw(head + req);
            String body = answer(r, req);
            if (body == null || !body.startsWith("62" + it.getString("id"))) {
                sb.append(req).append(": ").append(oneLine(r)).append('\n');
                if (++silent >= 3 && got == 0) { sb.append("→ ilk üç soruya cevap yok, durdu.\n"); break; }
                continue;
            }
            got++;
            decode(it, hexToBytes(body.substring(6)), vals, sb);
        }
        out.put("ok", got > 0); out.put("values", vals);
        return out;
    }

    /** Address the ECU; long answers need our flow control frames to go to its request id. */
    private static String head(JSONObject ecu) throws Exception {
        String tx = ecu.getString("tx");
        return "ATSH" + tx + ";ATCRA" + ecu.getString("rx") + ";ATH0;ATCAF1;ATFCSH" + tx + ";ATFCSD300000;ATFCSM1;";
    }

    // ---- answers

    /** The reassembled hex answer to `req` in a raw transcript ("cmd → answer" lines), or null. */
    static String answer(String transcript, String req) {
        if (transcript == null) return null;
        for (String line : transcript.split("\n")) {
            int a = line.indexOf(" → ");
            if (a < 0 || !line.substring(0, a).trim().equalsIgnoreCase(req)) continue;
            return reassemble(line.substring(a + 3));
        }
        return null;
    }

    /** ELM output (single frame "61C7..." or multi-frame "02A 0:61CA.. 1:..") to one hex string. */
    static String reassemble(String r) {
        String up = r.toUpperCase(Locale.ROOT);
        if (up.contains("NO DATA") || up.contains("ERROR") || up.contains("STOPPED") || up.contains("?")) return null;
        StringBuilder hex = new StringBuilder();
        int len = -1;
        for (String t : up.trim().split("\\s+")) {
            if (t.isEmpty()) continue;
            int colon = t.indexOf(':');
            if (colon > 0) { hex.append(t.substring(colon + 1).replaceAll("[^0-9A-F]", "")); continue; }
            String h = t.replaceAll("[^0-9A-F]", "");
            if (len < 0 && hex.length() == 0 && h.length() == 3) { len = Integer.parseInt(h, 16); continue; }
            hex.append(h);
        }
        String s = hex.toString();
        if (len > 0 && s.length() > len * 2) s = s.substring(0, len * 2);
        if (s.startsWith("7F")) return s;   // negative answer, kept for the transcript
        return s.isEmpty() ? null : s;
    }

    static byte[] hexToBytes(String h) {
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        return b;
    }

    /** PSA bit notation "<byte>.<bit>[-<byte>.<bit>]": bytes from 1, bits 7 (first sent) to 0, big endian. */
    static long field(byte[] d, String bits) {
        String[] p = bits.split("-");
        int g0 = pos(p[0]), g1 = p.length > 1 ? (p[1].equals("n") ? d.length * 8 - 1 : pos(p[1])) : g0;
        if (g1 >= d.length * 8 || g1 < g0) return Long.MIN_VALUE;
        long v = 0;
        for (int g = g0; g <= g1; g++) v = (v << 1) | ((d[g / 8] >> (7 - g % 8)) & 1);
        return v;
    }

    private static int pos(String s) {
        String[] q = s.split("\\.");
        return (Integer.parseInt(q[0]) - 1) * 8 + (7 - Integer.parseInt(q[1]));
    }

    static int width(String bits) {
        String[] p = bits.split("-");
        return p.length > 1 && !p[1].equals("n") ? pos(p[1]) - pos(p[0]) + 1 : 1;
    }

    private static void decode(JSONObject it, byte[] d, JSONObject vals, StringBuilder sb) throws Exception {
        JSONArray ps = it.getJSONArray("params");
        sb.append("-- ").append(it.getString("id")).append(' ').append(it.optString("en")).append('\n');
        for (int i = 0; i < ps.length(); i++) {
            JSONObject p = ps.getJSONObject(i);
            String type = p.optString("type", "uint");
            if (type.equals("bytes") || type.equals("str") || type.equals("bcd")) {
                String txt = text(d, p.getString("bits"), type);
                if (txt == null) continue;
                vals.put(p.getString("k"), txt);
                sb.append("   ").append(label(p)).append(": ").append(txt).append('\n');
                continue;
            }
            long raw = field(d, p.getString("bits"));
            if (raw == Long.MIN_VALUE) continue;
            int w0 = width(p.getString("bits"));
            if (w0 >= 8 && w0 < 63 && raw == (1L << w0) - 1 && p.optJSONObject("values") == null) {   // all ones: "not available"
                sb.append("   ").append(label(p)).append(": —\n");
                continue;
            }
            if (type.equals("sint")) { int w = width(p.getString("bits")); if (w < 64 && (raw >> (w - 1) & 1) == 1) raw -= (1L << w); }
            String shown;
            JSONObject vmap = p.optJSONObject("values");
            if (vmap != null && vmap.has(String.valueOf(raw))) {
                shown = vmap.getString(String.valueOf(raw));
                vals.put(p.getString("k"), raw);
            } else {
                double v = raw * p.optDouble("factor", 1) + p.optDouble("offset", 0);
                if (p.getString("k").equals("OIL_TEMPERATURE") && (v > 150 || v < -40)) {   // the DV6C has no oil temperature sensor: the ECU sends a fixed 205
                    sb.append("   ").append(label(p)).append(": — (bu motorda ölçülmüyor)\n");
                    continue;
                }
                vals.put(p.getString("k"), v);
                shown = (v == Math.rint(v) ? String.valueOf((long) v) : String.format(Locale.US, "%.3f", v)) + (p.has("units") ? " " + p.getString("units") : "");
            }
            sb.append("   ").append(label(p)).append(": ").append(shown).append('\n');
        }
    }

    private static String text(byte[] d, String bits, String type) {
        String[] p = bits.split("-");
        int a = Integer.parseInt(p[0].split("\\.")[0]) - 1;
        int b = p.length > 1 ? (p[1].equals("n") ? d.length - 1 : Integer.parseInt(p[1].split("\\.")[0]) - 1) : a;
        if (a >= d.length) return null;
        b = Math.min(b, d.length - 1);
        StringBuilder s = new StringBuilder();
        for (int i = a; i <= b; i++) {
            if (type.equals("str")) { char ch = (char) (d[i] & 0xFF); if (ch >= 32 && ch < 127) s.append(ch); }
            else s.append(String.format(Locale.US, "%02X", d[i] & 0xFF));
        }
        return s.toString().trim();
    }

    private static String label(JSONObject p) {
        String k = p.optString("k");
        String t = TR.get(k);
        return t != null ? t : p.optString("en", k);
    }

    private static String oneLine(String r) {
        if (r == null) return "cevap yok (adaptör meşgul)";
        String s = r.replace('\n', ' ').replaceAll("\\s+", " ").trim();
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }

    private static JSONObject catalog(Context c) throws Exception {
        InputStream in = c.getAssets().open("psa/catalog.json");
        try {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            return new JSONObject(o.toString("UTF-8"));
        } finally { in.close(); }
    }
}
