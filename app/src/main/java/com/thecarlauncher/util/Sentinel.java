package com.thecarlauncher.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Handler;
import android.os.HandlerThread;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * MYDS SENTINEL: watches the modules every 2 s, writes every change to the EventLog, recognises known
 * problems with fixed rules (no cloud, no guessing), repairs the safe ones by itself and keeps a record.
 *
 * Repair levels:
 *  1 automatic and safe: reconnect the OBD adapter, free memory caches;
 *  2 controlled: restart a module — only after level 1 failed;
 *  3 the user decides: updates, settings, anything not undoable. Sentinel only explains and suggests.
 * Never: writing to the car (ECU coding, clearing codes), changing Android permissions, deleting user data,
 * or changing its own rules. A repair that failed three times in a row is not tried again by itself.
 */
public final class Sentinel {
    private static Sentinel I;

    public static synchronized void start(Context c) {
        if (I == null) {
            I = new Sentinel(c.getApplicationContext());
            // Carmate suspicion test: once per start, as soon as the engine runs (read-only, ~30 s)
            final Context app = c.getApplicationContext();
            final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
            h.postDelayed(new Runnable() {
                int tries;
                public void run() {
                    ObdHub ob = ObdHub.get();
                    if (ob != null && ob.rpm() > 0) SuspectTest.start(app, null);
                    else if (++tries < 60) h.postDelayed(this, 10000);
                }
            }, 60000);
        }
    }

    public static Sentinel get() { return I; }

    // ---- one known problem (deduplicated by rule)
    static final class Issue {
        final String id, rule, module;
        String symptom = "", cause = "", checks = "", action = "", result = "";
        long first, last;
        int count;
        boolean open = true;
        Issue(String id, String rule, String module) { this.id = id; this.rule = rule; this.module = module; }

        JSONObject json() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id).put("rule", rule).put("mod", module).put("symptom", symptom).put("cause", cause)
                        .put("checks", checks).put("action", action).put("result", result)
                        .put("first", first).put("last", last).put("count", count).put("open", open);
            } catch (Exception ignored) { }
            return o;
        }
    }

    private final Context app;
    private final Handler h;
    private final SharedPreferences sp;
    private final Map<String, Issue> issues = new LinkedHashMap<>();
    private int seq, fixesOk, fixesTried;
    private long startedAt = System.currentTimeMillis();

    // last seen state, to log only changes
    private Boolean wasObdOk, wasLink, wasAa, wasNet, wasBt;
    private String wasNetName = "";
    private long obdOkSince, obdLostAt, mediaSilentSince;

    // repair bookkeeping per rule
    private final Map<String, Long> lastFix = new LinkedHashMap<>();
    private final Map<String, Integer> failRun = new LinkedHashMap<>();
    private final Map<String, Long> verifyAt = new LinkedHashMap<>();

    private Sentinel(Context c) {
        app = c;
        sp = c.getSharedPreferences("sentinel", Context.MODE_PRIVATE);
        fixesOk = sp.getInt("fixesOk", 0);
        fixesTried = sp.getInt("fixesTried", 0);
        EventLog.init(c);
        EventLog.add("SENTINEL", "info", "başladı");
        HandlerThread t = new HandlerThread("sentinel", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        t.start();
        h = new Handler(t.getLooper());
        h.postDelayed(new Runnable() {
            public void run() {
                try { tick(); } catch (Throwable e) { EventLog.add("SENTINEL", "error", e.toString()); }
                h.postDelayed(this, 2000);
            }
        }, 4000);
    }

    // ---- watching

    private void tick() {
        long now = System.currentTimeMillis();
        ObdHub ob = ObdHub.get();
        String mode = ob == null ? "off" : ob.mode();
        boolean obdWanted = ob != null && !"off".equals(mode);
        boolean obdOk = ob != null && ob.connected();
        boolean link = PhoneLink.connected();
        boolean aa = aaActive();
        boolean bt = btOn();
        NetworkInfo ni = null;
        try { ni = ((ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE)).getActiveNetworkInfo(); } catch (Throwable ignored) { }
        boolean net = ni != null && ni.isConnected();
        String netName = ni == null ? "" : ni.getTypeName();

        if (PsaDiag.busy()) obdOk = wasObdOk != null && wasObdOk;   // the PSA test holds the adapter: not an outage
        if (wasObdOk == null || wasObdOk != obdOk) {
            EventLog.add("OBD", obdOk ? "up" : "down", (obdOk ? "veri geliyor" : "veri yok") + (ob != null && !ob.status().isEmpty() ? " · " + ob.status() : ""));
            if (obdOk) obdOkSince = now; else obdLostAt = now;
        }
        if (wasLink == null || wasLink != link) EventLog.add("LINK", link ? "up" : "down", link ? "telefon bağlı (" + PhoneLink.via + ")" : "telefon bağlantısı yok");
        if (wasAa == null || wasAa != aa) EventLog.add("AA", aa ? "up" : "down", aa ? "Android Auto açık" : "Android Auto kapalı");
        if (wasBt == null || wasBt != bt) EventLog.add("BT", bt ? "up" : "down", bt ? "Bluetooth açık" : "Bluetooth kapalı");
        if (wasNet == null || wasNet != net || !netName.equals(wasNetName)) EventLog.add("WIFI", "change", net ? "ağ: " + netName : "ağ yok");
        wasObdOk = obdOk; wasLink = link; wasAa = aa; wasBt = bt; wasNet = net; wasNetName = netName;

        // R1: OBD data stopped although the adapter was working (engine on, adapter chosen)
        // (not when the car was switched off: then the adapter is left to sleep on purpose)
        String ost = ob == null ? "" : ob.status().toLowerCase(Locale.ROOT);
        boolean carOff = ost.contains("araç kapa") || ost.contains("kontak") || ost.contains("uyku");
        if (obdWanted && !obdOk && !carOff && !PsaDiag.busy() && obdLostAt > 0 && obdOkSince > 0 && now - obdLostAt > 8000 && now - obdLostAt < 10 * 60000 && bt) {
            Issue i = issue("obd-stall", "OBD", "OBD verisi durdu",
                    "Adaptör çalışıyordu, sonra veri kesildi." + chain(obdLostAt),
                    "Bluetooth açık; OBD seçili; son veri " + (now - obdLostAt) / 1000 + " sn önce");
            repair(i, 60000, new Runnable() { public void run() { ObdHub o = ObdHub.get(); if (o != null) o.reconnect(); } },
                    "OBD adaptörüne yeniden bağlanıldı", 20000);
        } else if (obdOk) {
            verified("obd-stall", true);
            close("obd-stall");
            close("obd-none");
        }
        // R2: OBD chosen but never answers (car off, adapter asleep, or another app holds it)
        if (obdWanted && !obdOk && !carOff && now - startedAt > 120000 && obdOkSince == 0) {
            issue("obd-none", "OBD", "OBD adaptörü cevap vermiyor",
                    "Kontak kapalı olabilir, adaptör uykuda olabilir ya da başka bir uygulama (Car Scanner, telefon) adaptörü tutuyor olabilir.",
                    "Bluetooth " + (bt ? "açık" : "KAPALI") + "; durum: " + (ob == null ? "-" : ob.status()));
        }
        // R3: the phone link dropped right after Android Auto changed the Wi-Fi
        if (wasLink != null && !link && aa) {
            List<EventLog.E> ev = EventLog.since(30000);
            boolean linkDown = false, aaUp = false;
            for (EventLog.E e : ev) { if ("LINK".equals(e.mod) && "down".equals(e.type)) linkDown = true; if ("AA".equals(e.mod) && "up".equals(e.type)) aaUp = true; }
            if (linkDown && aaUp) issue("link-aa", "LINK", "Android Auto açılınca telefon bağlantısı koptu",
                    "Kablosuz Android Auto telefonu teybin Wi-Fi'sine alıyor; MYDS Telefon o ağda teybi yeniden arar (1.3.1+)." + chain(now - 30000),
                    "Android Auto açık; telefon bağlantısı yok");
        } else if (link) close("link-aa");
        // R4: the phone says it plays, the unit plays nothing (song info but no sound)
        AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        boolean unitSound = am != null && am.isMusicActive();
        boolean phonePlays = PhoneLink.mediaActive() && PhoneLink.playing;
        if (phonePlays && !unitSound && !aa) {
            if (mediaSilentSince == 0) mediaSilentSince = now;
            if (now - mediaSilentSince > 8000) {
                Issue i = issue("media-silent", "MEDIA", "Şarkı bilgisi var, ses yok",
                        "Telefon çalıyor ama teypte ses yok. Bu teypte telefonun Bluetooth sesi teybin kendi BT müzik uygulamasından (com.tw.bt) geçiyor; o uygulama \"duraklatılmış\" kalınca ses hoparlöre gelmiyor.",
                        "telefon: çalıyor; teyp: ses yok; Bluetooth " + (bt ? "açık" : "kapalı"));
                repair(i, 60000, new Runnable() { public void run() { com.thecarlauncher.media.MediaHub.get(app).repairBluetoothAudio(); } },
                        "teybin BT müzik uygulaması açılıp çal komutu gönderildi", 8000);
            }
        } else { mediaSilentSince = 0; if (unitSound) { verified("media-silent", true); close("media-silent"); } }
        // R5: screen freezes (recorded by the StallWatch)
        // (logged by StallWatch itself; Modern drops the live map after two)
        // R6: memory
        Runtime rt = Runtime.getRuntime();
        long used = rt.totalMemory() - rt.freeMemory();
        if (used > rt.maxMemory() * 0.85) {
            Issue i = issue("mem-high", "SYS", "Bellek dolmak üzere", "MyDS'in kullanabileceği belleğin %85'i dolu.", "kullanılan " + used / 1048576 + " MB / " + rt.maxMemory() / 1048576 + " MB");
            repair(i, 300000, new Runnable() { public void run() { trimCaches(); } }, "önbellekler boşaltıldı", 10000);
        } else { verified("mem-high", true); close("mem-high"); }

        // pending verifications
        for (String r : new ArrayList<>(verifyAt.keySet())) {
            Long at = verifyAt.get(r);
            if (at != null && now > at) {
                Issue i = issues.get(r);
                boolean stillOpen = i != null && i.open && now - i.last < 4000;
                verified(r, !stillOpen);
            }
        }
    }

    private boolean aaActive() {
        try {
            if (ZLinkWatch.connected()) return true;
            String fg = AutoReturn.foreground(app);
            String pj = com.thecarlauncher.screens.ProjectionPublic.find(app);
            return fg != null && pj != null && fg.equals(pj);
        } catch (Throwable t) {
            return false;
        }
    }

    @SuppressWarnings("MissingPermission")
    private static boolean btOn() {
        try { android.bluetooth.BluetoothAdapter a = android.bluetooth.BluetoothAdapter.getDefaultAdapter(); return a != null && a.isEnabled(); } catch (Throwable t) { return false; }
    }

    /** Events in the minute before t that may explain a problem, as one readable chain. */
    private static String chain(long t) {
        StringBuilder b = new StringBuilder();
        for (EventLog.E e : EventLog.since(System.currentTimeMillis() - t + 60000)) {
            if (e.t > t + 2000 || "SENTINEL".equals(e.mod)) continue;
            if (b.length() > 0) b.append(" → ");
            b.append(e.text);
        }
        return b.length() == 0 ? "" : " Öncesinde: " + b + ".";
    }

    // ---- issues and repairs

    private synchronized Issue issue(String rule, String module, String symptom, String cause, String checks) {
        long now = System.currentTimeMillis();
        Issue i = issues.get(rule);
        if (i == null || !i.open) {
            if (i == null) { i = new Issue(String.format(Locale.ROOT, "S-%03d", ++seq), rule, module); issues.put(rule, i); i.first = now; }
            i.open = true;
            i.count++;
            i.symptom = symptom; i.cause = cause; i.checks = checks;
            EventLog.add("SENTINEL", "error", i.id + " " + symptom);
        }
        i.last = now;
        return i;
    }

    private synchronized void close(String rule) {
        Issue i = issues.get(rule);
        if (i != null && i.open) { i.open = false; EventLog.add("SENTINEL", "info", i.id + " çözüldü: " + i.symptom); }
    }

    /** Level-1 repair, at most once per gap; stops after three failures in a row. */
    private synchronized void repair(Issue i, long gap, Runnable fix, String what, long verifyAfter) {
        long now = System.currentTimeMillis();
        Integer fr = failRun.get(i.rule);
        if (fr != null && fr >= 3) { i.action = "otomatik onarım durduruldu (3 kez işe yaramadı) — kullanıcıya bırakıldı"; return; }
        Long lf = lastFix.get(i.rule);
        if (lf != null && now - lf < gap) return;
        lastFix.put(i.rule, now);
        try { fix.run(); } catch (Throwable t) { EventLog.add("SENTINEL", "error", "onarım hatası: " + t); }
        fixesTried++;
        i.action = what;
        i.result = "kontrol ediliyor…";
        verifyAt.put(i.rule, now + verifyAfter);
        EventLog.add("SENTINEL", "fix", i.id + " " + what);
        save();
    }

    private synchronized void verified(String rule, boolean ok) {
        if (verifyAt.remove(rule) == null) return;
        Issue i = issues.get(rule);
        if (ok) { fixesOk++; failRun.put(rule, 0); } else failRun.put(rule, (failRun.get(rule) == null ? 0 : failRun.get(rule)) + 1);
        if (i != null) i.result = ok ? "işe yaradı" : "işe yaramadı";
        EventLog.add("SENTINEL", ok ? "fix" : "error", (i == null ? rule : i.id) + " onarım " + (ok ? "başarılı" : "başarısız"));
        save();
    }

    private void save() { sp.edit().putInt("fixesOk", fixesOk).putInt("fixesTried", fixesTried).apply(); }

    private void trimCaches() {
        try { com.thecarlauncher.media.ArtLoader.trim(); } catch (Throwable ignored) { }
        System.gc();
    }

    // ---- what the panel, the phone and the assistant read

    public synchronized int score() {
        int s = 100;
        for (Issue i : issues.values()) if (i.open) s -= "obd-stall".equals(i.rule) || "media-silent".equals(i.rule) ? 20 : 10;
        int stalls = 0;
        for (EventLog.E e : EventLog.since(30 * 60000)) if ("UI".equals(e.mod) && "error".equals(e.type)) stalls++;
        s -= Math.min(30, stalls * 10);
        float t = Vitals.cpuTemp();
        if (t > 80) s -= 10;
        return Math.max(0, Math.min(100, s));
    }

    public synchronized JSONObject state() {
        JSONObject o = new JSONObject();
        try {
            ObdHub ob = ObdHub.get();
            Runtime rt = Runtime.getRuntime();
            o.put("score", score());
            o.put("obd", ob != null && ob.connected()).put("obdSt", ob == null ? "" : ob.status()).put("obdMode", ob == null ? "off" : ob.mode());
            if (ob != null) o.put("adapter", ob.adapter()).put("gapMs", ob.gapMs()).put("drops", ob.drops());
            o.put("link", PhoneLink.connected()).put("aa", aaActive()).put("bt", btOn());
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            o.put("sound", am != null && am.isMusicActive());
            o.put("cpuT", Vitals.cpuTemp()).put("load", Vitals.load()).put("mem", Vitals.memory(app));
            o.put("heap", (rt.totalMemory() - rt.freeMemory()) / 1048576).put("heapMax", rt.maxMemory() / 1048576);
            o.put("fixesOk", fixesOk).put("fixesTried", fixesTried);
            JSONArray a = new JSONArray();
            for (Issue i : issues.values()) a.put(i.json());
            o.put("issues", a);
            o.put("events", EventLog.json(40));
            o.put("stalls", StallWatch.report().isEmpty() ? 0 : StallWatch.report().split("== ").length - 1);
        } catch (Exception ignored) { }
        return o;
    }

    /** "Sorunları tespit et ve güvenli olanları düzelt": runs the level-1 repairs now and reports what really happened. */
    public String fixNow() {
        StringBuilder b = new StringBuilder();
        ObdHub ob = ObdHub.get();
        if (ob != null && !"off".equals(ob.mode()) && !ob.connected()) {
            ob.reconnect();
            b.append("OBD bağlı değildi, yeniden bağlanmayı başlattım. Sonucu 20 saniye içinde panelde göreceksin.\n");
            EventLog.add("SENTINEL", "fix", "kullanıcı isteğiyle OBD yeniden bağlantı");
        }
        Runtime rt = Runtime.getRuntime();
        long before = (rt.totalMemory() - rt.freeMemory()) / 1048576;
        trimCaches();
        long after = (rt.totalMemory() - rt.freeMemory()) / 1048576;
        b.append("Önbellekleri boşalttım: ").append(before).append(" MB → ").append(after).append(" MB.\n");
        boolean any = false;
        synchronized (this) { for (Issue i : issues.values()) if (i.open && !i.rule.startsWith("obd") && !i.rule.equals("mem-high")) { any = true; b.append("Kendim düzeltemediğim: ").append(i.symptom).append(" — ").append(i.cause).append('\n'); } }
        if (!any && b.length() == 0) b.append("Açık bir sorun yok, her şey yolunda görünüyor.");
        return b.toString().trim();
    }

    /** The assistant: plain Turkish answers built from the real state (no internet needed). */
    public String ask(String q) {
        String s = q == null ? "" : q.toLowerCase(new Locale("tr"));
        JSONObject st = state();
        if (s.matches(".*(düzelt|onar|kontrol et|tespit).*")) return fixNow();
        if (s.contains("obd") || s.contains("motor") || s.contains("adaptör")) {
            if (st.optBoolean("obd")) return "OBD bağlı (" + st.optString("adapter") + "), motor verileri geliyor. Devir okuması ortalama " + st.optInt("gapMs") + " ms'de bir; bu oturumda " + st.optInt("drops") + " kopma.";
            if ("off".equals(st.optString("obdMode"))) return "OBD kapalı: Ayarlar → Araç → OBD adaptörü'nden adaptörü seçmen gerekiyor.";
            Issue i = issues.get("obd-stall");
            if (i == null || !i.open) i = issues.get("obd-none");
            return "OBD şu an veri vermiyor. " + (i != null && i.open ? i.cause + " " + (i.action.isEmpty() ? "" : "Yaptığım: " + i.action + " (" + i.result + ").") : "Kontak açık mı ve Car Scanner kapalı mı, kontrol et; ben yeniden bağlanmayı denerim (\"düzelt\" yaz).");
        }
        if (s.contains("bluetooth")) return "Bluetooth " + (st.optBoolean("bt") ? "açık" : "kapalı") + ". " + (st.optBoolean("obd") ? "OBD adaptörü Bluetooth üzerinden bağlı." : "OBD adaptörüyle veri alışverişi yok.");
        if (s.contains("wifi") || s.contains("wi-fi") || s.contains("ağ") || s.contains("telefon")) return "Telefon bağlantısı " + (st.optBoolean("link") ? "var" : "yok") + "; Android Auto " + (st.optBoolean("aa") ? "açık" : "kapalı") + ". " + (st.optBoolean("aa") && !st.optBoolean("link") ? "Android Auto açıkken telefon teybin Wi-Fi'sinde olur; MYDS Telefon 1.3.1+ teybi orada kendisi bulur." : "");
        if (s.contains("müzik") || s.contains("ses") || s.contains("çalmıyor")) {
            Issue i = issues.get("media-silent");
            if (i != null && i.open) return i.symptom + ". " + i.cause + " Teybin kendi Bluetooth müzik ekranını bir kez açmayı dene; telefonda MYDS Telefon → Müzik → \"Ses raporu al\" ile ayrıntılı rapor alırım.";
            return st.optBoolean("sound") ? "Teypte şu an ses çalıyor, ses yolunda bir sorun görmüyorum." : "Teypte şu an çalan ses yok. Bir şarkı başlatınca ses gelmezse \"müzik neden çalmıyor\" diye tekrar sor.";
        }
        if (s.contains("hata") || s.contains("sorun")) {
            StringBuilder b = new StringBuilder();
            synchronized (this) { for (Issue i : issues.values()) b.append(i.id).append(i.open ? " (açık) " : " (çözüldü) ").append(i.symptom).append(i.action.isEmpty() ? "" : " → " + i.action + ": " + i.result).append('\n'); }
            return b.length() == 0 ? "Kayıtlı bir hata yok." : b.toString().trim();
        }
        if (s.contains("bugün") || s.contains("çözdün")) return fixesTried == 0 ? "Henüz bir onarım yapmadım." : fixesTried + " onarım denedim, " + fixesOk + " tanesi işe yaradı.";
        if (s.contains("optimize") || s.contains("hızlan") || s.contains("performans")) return fixNow() + "\nİşlemci sıcaklığı " + Math.round(st.optDouble("cpuT")) + "°C, yük " + st.optString("load") + ".";
        // default: status
        return "Sistem sağlık puanım " + st.optInt("score") + "/100. OBD " + (st.optBoolean("obd") ? "bağlı" : "bağlı değil") + ", telefon " + (st.optBoolean("link") ? "bağlı" : "bağlı değil")
                + ", Android Auto " + (st.optBoolean("aa") ? "açık" : "kapalı") + ". İşlemci " + Math.round(st.optDouble("cpuT")) + "°C. "
                + (openCount() == 0 ? "Açık sorun yok." : openCount() + " açık sorun var, \"son hataları göster\" yaz.");
    }

    private synchronized int openCount() { int n = 0; for (Issue i : issues.values()) if (i.open) n++; return n; }

    /** Text report: state, issues, last events, freezes, crash log. No personal data. */
    public String report() {
        StringBuilder b = new StringBuilder("MYDS SENTINEL raporu · ").append(new java.util.Date()).append("\n\n");
        b.append(ask("durum")).append("\n\n== Sorunlar\n").append(ask("son hatalar")).append("\n\n== Olaylar (son 120)\n").append(EventLog.tail(120));
        String st = StallWatch.report();
        if (!st.isEmpty()) b.append("\n== Donmalar\n").append(st.length() > 4000 ? st.substring(0, 4000) : st);
        try { String cr = CrashLog.read(app); if (cr != null && !cr.isEmpty()) b.append("\n== Çökmeler\n").append(cr.length() > 4000 ? cr.substring(0, 4000) : cr); } catch (Throwable ignored) { }
        try { b.append("\n\n== Hi-Fi\n").append(com.thecarlauncher.media.Tone.get(app).diag()); } catch (Throwable ignored) { }
        String sp = SuspectTest.last(app);
        b.append("\n\n").append(sp.isEmpty() ? "== ŞÜPHE TESTİ (Carmate): henüz çalışmadı; motor çalışınca 1 dk sonra kendiliğinden başlar, 30 sn sürer." : sp);
        return b.toString();
    }
}
