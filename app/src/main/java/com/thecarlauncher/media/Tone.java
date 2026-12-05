package com.thecarlauncher.media;

import android.content.Context;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;
import android.media.audiofx.Virtualizer;

import com.thecarlauncher.util.Prefs;

import java.util.ArrayList;
import java.util.List;

/**
 * Bass / mid / treble like the factory "Duboki - Srednji - Visoki" page, each -9…+9.
 * Mapped onto Android's band equalizer for the built-in player and, where the head unit
 * allows it, the global output mix (session 0) so other apps and Bluetooth audio follow too.
 */
public final class Tone {
    public static final int MIN = -9, MAX = 9;
    /** One step = 1 dB, in millibels. */
    private static final int STEP_MB = 100;
    private static final String P_BASS = "tone_bass", P_MID = "tone_mid", P_TREBLE = "tone_treble";
    private static Tone sInstance;

    private final Context app;
    private final List<Equalizer> eqs = new ArrayList<>();
    private final List<Integer> sessions = new ArrayList<>();
    private int bass, mid, treble;

    // ---- HiFi: a 10-point curve on top of bass/mid/treble, plus bass boost, stage width, loudness ----
    public static final int[] F = {32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
    public static final int CMIN = -12, CMAX = 12;
    private final float[] curve = new float[10];
    private int boost, width, loud;        // 0..100 each
    private String preset = "flat";
    private final List<BassBoost> bbs = new ArrayList<>();
    private final List<Virtualizer> vzs = new ArrayList<>();
    private final List<LoudnessEnhancer> lds = new ArrayList<>();

    /**
     * Presets tuned for the DS4's factory Denon system (door woofers, dash mids/tweeters, sub in the boot),
     * dB at F[] = 32 Hz … 16 kHz. Shapes follow common graphic-EQ practice (e.g. the Equalizer APO /
     * AutoEq community curves), softened for a car cabin that already lifts the low end.
     */
    public static final String[][] PRESET_NAMES = {
            {"flat", "Düz"}, {"denon", "Denon Hi-Fi"}, {"live", "Canlı performans"}, {"electronic", "Elektronik"},
            {"rock", "Rock"}, {"blues", "Blues"}, {"jazz", "Caz"}, {"pop", "Pop"}, {"hiphop", "Hip-hop"},
            {"classic", "Klasik"}, {"acoustic", "Akustik"}, {"turkish", "Türk müziği"}, {"vocal", "Vokal / Podcast"},
            {"bass", "Bas"}, {"night", "Gece (kısık seste dolgun)"}, {"road", "Otoyol"}};
    private static float[] presetCurve(String id) {
        switch (id) {
            //                         32    64   125   250   500    1k    2k    4k    8k   16k
            case "denon":      return new float[]{3.5f, 3f, 2f, .5f, -.5f, 0f, -1f, .5f, 1.5f, 2.5f};
            case "live":       return new float[]{2f, 2.5f, 1.5f, 0f, -1f, .5f, 2f, 2.5f, 2.5f, 2f};     // room, open stage, crowd air
            case "electronic": return new float[]{5f, 4.5f, 2f, 0f, -2f, -.5f, 1f, 2f, 3.5f, 4f};     // deep sub, scooped mids, crisp top
            case "rock":       return new float[]{3.5f, 3f, 1.5f, -1f, -1.5f, .5f, 2.5f, 3f, 2.5f, 2f};  // kick, guitars forward, cymbals
            case "blues":      return new float[]{2f, 2.5f, 2f, 1f, .5f, 1.5f, 2f, 1f, 0f, -.5f};      // warm low-mids, guitar & voice body
            case "jazz":       return new float[]{2f, 1.5f, 1f, 1.5f, -1f, -1f, 0f, 1f, 2f, 2.5f};     // upright bass, brushes
            case "pop":        return new float[]{1f, 2f, 2.5f, 1f, -.5f, -.5f, .5f, 1.5f, 2f, 2f};
            case "hiphop":     return new float[]{5.5f, 5f, 2.5f, 1f, -1f, -.5f, 1f, .5f, 1.5f, 2f};
            case "classic":    return new float[]{2f, 1.5f, 1f, 0f, 0f, 0f, -.5f, 0f, 1f, 1.5f};
            case "acoustic":   return new float[]{1f, 1.5f, 1.5f, 1f, .5f, 1f, 1.5f, 2f, 1.5f, 1f};
            case "turkish":    return new float[]{2f, 2f, 1.5f, .5f, 0f, 1f, 2f, 1.5f, 1f, .5f};      // darbuka / bağlama attack, vocals
            case "vocal":      return new float[]{-3f, -2f, -1f, .5f, 1.5f, 2.5f, 3f, 2f, .5f, -1f};
            case "bass":       return new float[]{6f, 5.5f, 4f, 1.5f, 0f, 0f, 0f, .5f, 1f, 1f};
            case "night":      return new float[]{5f, 4.5f, 3f, 1f, 0f, 0f, .5f, 1.5f, 3f, 3.5f};
            case "road":       return new float[]{4f, 4f, 3f, 1f, 0f, .5f, 1.5f, 2f, 2f, 1.5f};     // tyre/wind noise masks lows and presence
            default:           return new float[10];
        }
    }
    private static int[] presetFx(String id) {   // boost, width, loudness
        switch (id) {
            case "denon": return new int[]{15, 20, 0};
            case "live": return new int[]{10, 55, 0};
            case "electronic": return new int[]{35, 30, 0};
            case "rock": return new int[]{20, 20, 0};
            case "blues": return new int[]{10, 15, 0};
            case "jazz": return new int[]{5, 25, 0};
            case "hiphop": return new int[]{45, 15, 0};
            case "acoustic": return new int[]{0, 20, 0};
            case "bass": return new int[]{45, 10, 0};
            case "night": return new int[]{25, 15, 25};
            case "road": return new int[]{20, 15, 15};
            default: return new int[]{0, 0, 0};
        }
    }

    // ---- sound focus (Sürücü / Tüm yolcular) through the head unit's own channel attenuation ----
    private String focus = "all";
    public synchronized boolean focus(String f) {
        focus = "driver".equals(f) ? "driver" : "all";
        Prefs.of(app).edit().putString("hifi_focus", focus).apply();
        boolean ok = applyFocus();
        amp();
        return ok || bridge();
    }
    private boolean applyFocus() {
        try {
            // Same call the factory CAN app makes: attenuation per channel (FL, FR, RL, RR), 0 = full.
            Class<?> c = Class.forName("android.audio.AudioEffect");
            Object ae = c.getMethod("getInstance").invoke(null);
            java.lang.reflect.Method m = c.getMethod("setBalance", int.class, int.class, int.class, int.class);
            if ("driver".equals(focus)) m.invoke(ae, 0, 3, 4, 6); else m.invoke(ae, 0, 0, 0, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
    public static boolean hasFocus() {
        try { Class.forName("android.audio.AudioEffect").getMethod("setBalance", int.class, int.class, int.class, int.class); return true; }
        catch (Throwable t) { return false; }
    }

    // ---- speed-dependent volume (Hıza bağlı ses): +1 step per N km/h above 40 ----
    private int svc;          // 0 off, 1..3
    private int added = 0, lastSet = -1;
    public synchronized void svc(int level) { svc = Math.max(0, Math.min(3, level)); Prefs.of(app).edit().putInt("hifi_svc", svc).apply(); amp(); }
    public synchronized void speed(float kmh) {
        android.media.AudioManager am = (android.media.AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        if (am == null || bridge()) return;   // with the CAN bridge the amplifier does speed volume itself
        int cur = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
        if (lastSet >= 0 && cur != lastSet) added = 0;          // the driver turned the knob: that is the new base
        int want = 0;
        if (svc > 0 && kmh > 40) want = Math.min(svc + 1, (int) ((kmh - 40) / (svc == 3 ? 20 : svc == 2 ? 28 : 40)) + (kmh > 50 ? 1 : 0));
        if (want == added) { lastSet = cur; return; }
        int base = cur - added;
        int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
        int v = Math.max(0, Math.min(max, base + want));
        try { am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, v, 0); } catch (Throwable ignored) { }
        added = v - base; lastSet = v;
    }

    private boolean globalTried;
    /** Player sessions waiting for an equalizer until a tone is actually set. */
    private final List<Integer> pending = new ArrayList<>();

    public static synchronized Tone get(Context c) {
        if (sInstance == null) sInstance = new Tone(c.getApplicationContext());
        return sInstance;
    }

    private Tone(Context c) {
        app = c;
        bass = Prefs.integer(c, P_BASS, 0);
        mid = Prefs.integer(c, P_MID, 0);
        treble = Prefs.integer(c, P_TREBLE, 0);
        try {
            String cv = Prefs.str(c, "hifi_curve", null);
            if (cv != null) { String[] p = cv.split(","); for (int i = 0; i < 10 && i < p.length; i++) curve[i] = Float.parseFloat(p[i]); }
        } catch (Exception ignored) { }
        boost = Prefs.integer(c, "hifi_boost", 0); width = Prefs.integer(c, "hifi_width", 0); loud = Prefs.integer(c, "hifi_loud", 0);
        preset = Prefs.str(c, "hifi_preset", "flat");
        focus = Prefs.str(c, "hifi_focus", "all");
        svc = Prefs.integer(c, "hifi_svc", 0);
        smartOn = Prefs.bool(c, "hifi_smart", false);
        smart = new SmartEq(c, this);
        if ("driver".equals(focus)) applyFocus();
        // Other players (the unit's Bluetooth music app, Spotify…) announce their audio sessions:
        // the tone follows them too, not only the launcher's own player.
        android.content.IntentFilter f = new android.content.IntentFilter(
                android.media.audiofx.AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION);
        f.addAction(android.media.audiofx.AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION);
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) c.registerReceiver(sessions(), f, Context.RECEIVER_EXPORTED);
            else c.registerReceiver(sessions(), f);
        } catch (Exception ignored) {
        }
        if (!flat()) attachGlobal();
        try {
            android.content.BroadcastReceiver ack = new android.content.BroadcastReceiver() {
                @Override public void onReceive(Context c, android.content.Intent i) {
                    ampSt = i.getBooleanExtra("ok", false) ? "Denon amfisi ayarlandı" : "Amfi: " + i.getStringExtra("st");
                }
            };
            android.content.IntentFilter af = new android.content.IntentFilter("com.thecarlauncher.AMP_ACK");
            if (android.os.Build.VERSION.SDK_INT >= 33) c.registerReceiver(ack, af, Context.RECEIVER_EXPORTED); else c.registerReceiver(ack, af);
        } catch (Exception ignored) { }
    }

    private android.content.BroadcastReceiver sessions() {
        return new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(Context c, android.content.Intent i) {
                int id = i.getIntExtra(android.media.audiofx.AudioEffect.EXTRA_AUDIO_SESSION, -1);
                if (id <= 0) return;
                if (android.media.audiofx.AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION.equals(i.getAction())) detach(id);
                else if (!sessions.contains(id) && !pending.contains(id)) attach(id);
            }
        };
    }

    /** Called at launcher start: with a tone set, the whole output (Bluetooth music too) gets it. */
    public void init() {
        if (!flat()) attachGlobal();
        if (smartOn) smart.start();
        // the amplifier forgets nothing, but a new canbox session may: send our state once after start
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() { public void run() { if (!flat() || !"all".equals(focus)) amp(); } }, 8000);
    }

    public int bass() { return bass; }
    public int mid() { return mid; }
    public int treble() { return treble; }

    /** True once at least one equalizer accepted the settings. */
    public boolean available() {
        attachGlobal();
        return !eqs.isEmpty();
    }

    public void set(int bass, int mid, int treble) {
        this.bass = clamp(bass);
        this.mid = clamp(mid);
        this.treble = clamp(treble);
        Prefs.of(app).edit().putInt(P_BASS, this.bass).putInt(P_MID, this.mid).putInt(P_TREBLE, this.treble).apply();
        if (!flat()) {
            for (Integer id : new ArrayList<>(pending)) create(id);
            pending.clear();
            attachGlobal();
        }
        apply();
        amp();
    }

    public void reset() { set(0, 0, 0); }

    private static int clamp(int v) { return Math.max(MIN, Math.min(MAX, v)); }

    private boolean flat() {
        if (smartOn) return false;
        if (bass != 0 || mid != 0 || treble != 0 || boost != 0 || width != 0 || loud != 0) return false;
        for (float v : curve) if (Math.abs(v) > .05f) return false;
        return true;
    }

    // ---------------------------------------------------------------- Akıllı EQ
    private boolean smartOn;
    private SmartEq smart;
    public synchronized void smart(boolean on) {
        smartOn = on;
        Prefs.put(app, "hifi_smart", on);
        if (on) {
            for (Integer id : new ArrayList<>(pending)) create(id);
            pending.clear();
            attachGlobal();
            smart.start();
        } else smart.stop();
        apply();
    }
    /** SmartEq moved its corrections: re-apply the curves (no amp frame: it is the digital side). */
    synchronized void smartChanged() {
        for (int i = eqs.size() - 1; i >= 0; i--) {
            try { apply(eqs.get(i)); } catch (Throwable t) { eqs.remove(i); sessions.remove(i); }
        }
    }

    // ---------------------------------------------------------------- HiFi API (ses.html)
    public synchronized org.json.JSONObject json() {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            attachGlobal();
            org.json.JSONArray c = new org.json.JSONArray(), f = new org.json.JSONArray(), dev = new org.json.JSONArray(), pr = new org.json.JSONArray();
            for (int i = 0; i < 10; i++) { c.put(curve[i]); f.put(F[i]); }
            Equalizer e = eqs.isEmpty() ? null : eqs.get(0);
            if (e != null) {
                for (short b = 0; b < e.getNumberOfBands(); b++) dev.put(e.getCenterFreq(b) / 1000);
                short[] r = e.getBandLevelRange();
                o.put("devMin", r[0] / 100).put("devMax", r[1] / 100);
            }
            for (String[] p : PRESET_NAMES) pr.put(new org.json.JSONArray().put(p[0]).put(p[1]));
            o.put("ok", e != null).put("curve", c).put("freqs", f).put("devBands", dev).put("presets", pr).put("preset", preset)
                    .put("boost", boost).put("width", width).put("loud", loud)
                    .put("bass", bass).put("mid", mid).put("treble", treble)
                    .put("hasBoost", !bbs.isEmpty()).put("hasWidth", !vzs.isEmpty()).put("hasLoud", !lds.isEmpty())
                    .put("sessions", sessions.size()).put("focus", focus).put("hasFocus", hasFocus()).put("svc", svc).put("amp", bridge()).put("ampSt", ampSt).put("lost", lostControl)
                    .put("smart", smartOn).put("sLow", smart.low).put("sHigh", smart.high).put("sHead", smart.head)
                    .put("sLoud", smart.loudLow).put("sClips", smart.clipsShown).put("sListen", smart.listening)
                    .put("sLimiter", smart.limiterOn).put("sErr", smart.err).put("probe", probeLast);
        } catch (Exception ignored) { }
        return o;
    }

    public synchronized void preset(String id) {
        float[] c = presetCurve(id); int[] fx = presetFx(id);
        System.arraycopy(c, 0, curve, 0, 10);
        boost = fx[0]; width = fx[1]; loud = fx[2]; preset = id;   // bass / treble knobs stay as set
        save();
    }

    public synchronized void bassTreble(int b, int t) {
        bass = clamp(b); treble = clamp(t); save();
    }

    public synchronized void band(int i, float db) {
        if (i < 0 || i >= 10) return;
        curve[i] = Math.max(CMIN, Math.min(CMAX, Math.round(db * 2) / 2f));
        preset = "custom"; save();
    }

    public synchronized void fx(String which, int v) {
        v = Math.max(0, Math.min(100, v));
        if ("boost".equals(which)) boost = v; else if ("width".equals(which)) width = v; else if ("loud".equals(which)) loud = v;
        save();
    }

    // ---- the real Denon amplifier: its own DSP, set over CAN through the CataraPatara CAN bridge ----
    public static final String PKG_BRIDGE = "com.catarapatara.canbridge";
    private volatile String ampSt = "";
    private static int amp7(double v) { return (int) Math.max(0, Math.min(14, Math.round(7 + v))); }
    private static int ambience(String id) {   // the amp's own sound ambiences
        switch (id) {
            case "classic": case "acoustic": return 1;
            case "jazz": case "blues": return 2;
            case "rock": case "pop": case "live": case "turkish": return 3;
            case "vocal": return 4;
            case "electronic": case "hiphop": return 5;
            default: return 0;
        }
    }
    public boolean bridge() {
        try { app.getPackageManager().getPackageInfo(PKG_BRIDGE, 0); return true; } catch (Exception e) { return false; }
    }
    /** Sends the whole sound state to the amplifier (Raise 0xC5, same frame as the factory EQ page). */
    public synchronized void amp() {
        if (!bridge()) { ampSt = "CAN köprüsü yüklü değil"; return; }
        double lo = (curve[0] + curve[1] + curve[2]) / 3.0, mi = (curve[4] + curve[5] + curve[6]) / 3.0, hi = (curve[7] + curve[8] + curve[9]) / 3.0;
        int bassA = amp7((bass + lo * .75) * 7 / 9.0), trebA = amp7((treble + hi * .75) * 7 / 9.0), midA = amp7((mid + mi * .75) * 7 / 9.0);
        boolean loudOn = loud > 0 || "night".equals(preset);
        int sub = Math.max(0, Math.min(6, 3 + Math.round(boost / 34f)));
        byte[] p = {11, (byte) 0xC5, 7, 7, (byte) bassA, (byte) trebA, (byte) midA,
                (byte) ((loudOn ? 0x80 : 0) | (svc > 0 ? 0x40 : 0) | ambience(preset)),
                (byte) (("driver".equals(focus) ? 16 : 0) + sub), 1};
        try {
            android.content.Intent i = new android.content.Intent("com.catarapatara.canbridge.AMP")
                    .setClassName(PKG_BRIDGE, PKG_BRIDGE + ".BridgeService").putExtra("data", p);
            if (android.os.Build.VERSION.SDK_INT >= 26) app.startForegroundService(i); else app.startService(i);
            ampSt = "Denon amfisine gönderildi";
        } catch (Throwable t) {
            ampSt = "Amfiye gönderilemedi: " + t.getClass().getSimpleName();
        }
    }

    private void save() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 10; i++) { if (i > 0) sb.append(','); sb.append(curve[i]); }
        Prefs.of(app).edit().putString("hifi_curve", sb.toString()).putInt("hifi_boost", boost).putInt("hifi_width", width)
                .putInt("hifi_loud", loud).putString("hifi_preset", preset)
                .putInt(P_BASS, bass).putInt(P_MID, mid).putInt(P_TREBLE, treble).apply();
        if (!flat()) {
            for (Integer id : new ArrayList<>(pending)) create(id);
            pending.clear();
            attachGlobal();
        }
        apply();
        amp();
    }

    /** dB of the 10-point curve at frequency f (log-linear between points). */
    private float curveAt(double f) {
        double lf = Math.log(Math.max(F[0], Math.min(F[9], f)));
        for (int i = 0; i < 9; i++) {
            double a = Math.log(F[i]), b = Math.log(F[i + 1]);
            if (lf <= b) return (float) (curve[i] + (curve[i + 1] - curve[i]) * (lf - a) / (b - a));
        }
        return curve[9];
    }

    /**
     * Hooks the tone control onto an audio session (the built-in player's). With all tones at 0 no
     * equalizer is created: some head-unit audio HALs fail or stall on one, and a flat one does nothing.
     */
    public void attach(int sessionId) {
        if (flat()) {
            if (!pending.contains(sessionId)) pending.add(sessionId);
            return;
        }
        create(sessionId);
    }

    private void create(int sessionId) {
        try {
            Equalizer e = new Equalizer(PRIO, sessionId);
            watch(e);
            eqs.add(e);
            sessions.add(sessionId);
            apply(e);   // bass boost / width / loudness live on the global mix only (no per-session leftovers)
        } catch (Throwable ignored) {
            // No equalizer effect in this audio HAL.
        }
    }

    public void detach(int sessionId) {
        pending.remove(Integer.valueOf(sessionId));
        for (int i = eqs.size() - 1; i >= 0; i--) {
            if (sessions.get(i) != sessionId) continue;
            try {
                eqs.get(i).release();
            } catch (Throwable ignored) {
            }
            eqs.remove(i);
            sessions.remove(i);
        }
    }

    /**
     * Priority above the unit's own sound apps (its factory EQ, Carmate…): with priority 0 another app
     * held the global equalizer and the Denon Hi-Fi curves changed nothing.
     */
    private static final int PRIO = 1000;
    private volatile boolean lostControl;
    private int retakes;

    /** Another app took the equalizer: note it (shown on the page) and take it back a moment later. */
    private void watch(Equalizer e) {
        try {
            lostControl = !e.hasControl();
            e.setControlStatusListener(new android.media.audiofx.AudioEffect.OnControlStatusChangeListener() {
                @Override public void onControlStatusChange(android.media.audiofx.AudioEffect fx, boolean has) {
                    lostControl = !has;
                    if (!has) new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                        public void run() { synchronized (Tone.this) { if (retakes++ < 3) { globalTried = false; reattachGlobal(); } } }
                    }, 3000);
                }
            });
        } catch (Throwable ignored) { }
    }

    /** Drops the global equalizer we hold and makes a new one (it then gets control again). */
    private void reattachGlobal() {
        for (int i = eqs.size() - 1; i >= 0; i--) {
            if (sessions.get(i) != 0) continue;
            try { eqs.get(i).release(); } catch (Throwable ignored) { }
            eqs.remove(i); sessions.remove(i);
        }
        attachGlobal();
    }

    /** The global output mix: deprecated by Android but still honoured by most head-unit ROMs. */
    @SuppressWarnings("deprecation")
    public void attachGlobal() {
        if (globalTried) return;
        globalTried = true;
        try {
            Equalizer e = new Equalizer(PRIO, 0);
            watch(e);
            eqs.add(e);
            sessions.add(0);
            apply(e);
        } catch (Throwable ignored) {
        }
        try {
            extras(0);
        } catch (Throwable ignored) {
        }
    }

    /** Bass boost, virtualizer (stage width) and loudness enhancer on one session, where the unit has them. */
    private void extras(int sessionId) {
        try { BassBoost b = new BassBoost(PRIO, sessionId); bbs.add(b); } catch (Throwable ignored) { }
        try { Virtualizer v = new Virtualizer(PRIO, sessionId); vzs.add(v); } catch (Throwable ignored) { }
        try { LoudnessEnhancer l = new LoudnessEnhancer(sessionId); lds.add(l); } catch (Throwable ignored) { }
        applyFx();
    }

    private void applyFx() {
        for (int i = bbs.size() - 1; i >= 0; i--) {
            try { BassBoost b = bbs.get(i); if (b.getStrengthSupported()) b.setStrength((short) (boost * 6)); b.setEnabled(boost > 0); }
            catch (Throwable t) { bbs.remove(i); }
        }
        for (int i = vzs.size() - 1; i >= 0; i--) {
            try { Virtualizer v = vzs.get(i); if (v.getStrengthSupported()) v.setStrength((short) (width * 6)); v.setEnabled(width >= 30); }
            catch (Throwable t) { vzs.remove(i); }
        }
        for (int i = lds.size() - 1; i >= 0; i--) {
            // up to +8 dB make-up gain for quiet listening; the limiter inside keeps it from clipping
            try { LoudnessEnhancer l = lds.get(i); l.setTargetGain(loud * 8); l.setEnabled(loud > 0); }
            catch (Throwable t) { lds.remove(i); }
        }
    }

    private void apply() {
        applyFx();
        for (int i = eqs.size() - 1; i >= 0; i--) {
            try {
                apply(eqs.get(i));
            } catch (Throwable t) {
                eqs.remove(i); // released by the system
                sessions.remove(i);
            }
        }
    }

    /**
     * Each band gets a blend of bass (anchored at 80 Hz), mid (1 kHz) and treble (10 kHz),
     * interpolated on a log-frequency scale.
     */
    private void apply(Equalizer e) {
        short[] range = e.getBandLevelRange();
        int nb = e.getNumberOfBands();
        double[] lv = new double[nb];
        double top = 0;
        for (short b = 0; b < nb; b++) {
            double f = Math.log10(Math.max(20, e.getCenterFreq(b) / 1000.0));
            double lb = Math.log10(80), lm = Math.log10(1000), lt = Math.log10(10000);
            double level;
            if (f <= lb) level = bass;
            else if (f <= lm) level = bass + (mid - bass) * (f - lb) / (lm - lb);
            else if (f <= lt) level = mid + (treble - mid) * (f - lm) / (lt - lm);
            else level = treble;
            level += curveAt(e.getCenterFreq(b) / 1000.0);
            if (smartOn) level += smart.at(e.getCenterFreq(b) / 1000.0);
            if (probeLow != 0 && e.getCenterFreq(b) / 1000.0 < 300) level += probeLow;
            lv[b] = level; top = Math.max(top, level);
        }
        // Headroom: the equalizer only cuts. Boosting bands on a full-scale signal clipped (crackle on
        // bass hits); shifting the whole curve down by its highest band keeps the same shape without
        // clipping. The music gets a little quieter; the volume knob makes up for it cleanly.
        // Extra headroom for the bass boost effect, which adds gain of its own.
        double pre = top + (boost > 0 ? boost / 25.0 : 0) + (smartOn ? smart.head : 0);
        for (short b = 0; b < nb; b++) {
            int mb = (int) Math.round((lv[b] - pre) * STEP_MB);
            e.setBandLevel(b, (short) Math.max(range[0], Math.min(range[1], mb)));
        }
        e.setEnabled(!flat() || probeLow != 0);
    }

    // ---------------------------------------------------------------- EQ testi
    // Does the equalizer reach what the speakers play? While music plays: measure the bass / mid
    // balance of the output (Visualizer on the mix) for 2 s, cut everything below 300 Hz by 15 dB,
    // measure again, put it back. A working EQ shows ~10 dB less bass; ~0 means the unit's audio
    // path ignores it (the music bypasses Android's effects).
    private volatile double probeLow = 0;
    private volatile String probeLast = "";
    public String probeLast() { return probeLast; }

    public void probe(final Runnable done) {
        new Thread(new Runnable() { public void run() {
            String r;
            android.media.audiofx.Visualizer v = null;
            try {
                if (app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) { r = "yapılamadı: ses dinleme izni yok (Akıllı EQ'yu bir kez açınca istenir)"; }
                else {
                    synchronized (Tone.this) { for (Integer id : new ArrayList<>(pending)) create(id); pending.clear(); attachGlobal(); }
                    v = new android.media.audiofx.Visualizer(0);
                    v.setEnabled(false); v.setCaptureSize(Math.min(1024, android.media.audiofx.Visualizer.getCaptureSizeRange()[1])); v.setEnabled(true);
                    double a = lowMid(v, 2000);
                    probeLow = -15; smartChanged();
                    Thread.sleep(600);
                    double b = lowMid(v, 2000);
                    probeLow = 0; smartChanged();
                    if (Double.isNaN(a) || Double.isNaN(b)) r = "yapılamadı: müzik çalmıyor ya da teyp sesi dinletmiyor";
                    else {
                        double d = a - b;
                        r = String.format(java.util.Locale.ROOT, "bas %.1f dB değişti → ", d) + (d > 5 ? "EQ SESE ETKİ EDİYOR" : d > 2 ? "EQ zayıf etki ediyor" : "EQ SESE ULAŞMIYOR (teyp bu sesi Android efektlerinden geçirmiyor)");
                    }
                }
            } catch (Throwable t) { probeLow = 0; smartChanged(); r = "yapılamadı: " + t.getClass().getSimpleName(); }
            finally { try { if (v != null) { v.setEnabled(false); v.release(); } } catch (Throwable ignored) { } }
            probeLast = new java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.ROOT).format(new java.util.Date()) + " · " + r;
            if (done != null) done.run();
        } }, "eqprobe").start();
    }

    /** Average bass(40–200 Hz) / mid(400–2000 Hz) balance in dB over ms; NaN when it is quiet. */
    private static double lowMid(android.media.audiofx.Visualizer v, long ms) throws InterruptedException {
        int n = v.getCaptureSize(); byte[] f = new byte[n], w = new byte[n];
        double sr = v.getSamplingRate() / 1000.0, sum = 0; int k = 0;
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            Thread.sleep(80);
            if (v.getWaveForm(w) != android.media.audiofx.Visualizer.SUCCESS || v.getFft(f) != android.media.audiofx.Visualizer.SUCCESS) continue;
            double rms = 0; for (byte x : w) { int y = (x & 0xff) - 128; rms += y * y; }
            if (Math.sqrt(rms / n) < 5) continue;
            double pl = 0, pm = 0; int nl = 0, nm = 0;
            for (int i = 1; i < n / 2; i++) {
                double hz = i * sr / n, p = f[2 * i] * f[2 * i] + f[2 * i + 1] * f[2 * i + 1];
                if (hz >= 40 && hz < 200) { pl += p; nl++; } else if (hz >= 400 && hz < 2000) { pm += p; nm++; }
            }
            if (nl == 0 || nm == 0 || pm <= 0) continue;
            sum += 10 * Math.log10((pl / nl + 1e-9) / (pm / nm)); k++;
        }
        return k < 5 ? Double.NaN : sum / k;
    }

    /** For the report: what is attached, what the unit offers. */
    public String diag() {
        StringBuilder b = new StringBuilder();
        b.append("ayar: ").append(preset).append(" · bas ").append(bass).append(" tiz ").append(treble)
         .append(" · Akıllı EQ ").append(smartOn ? "açık" : "kapalı").append("\n");
        b.append("bağlı EQ: ").append(eqs.size()).append(" (oturumlar: ").append(sessions).append(", bekleyen: ").append(pending).append(")")
         .append(" · genel çıkış (0): ").append(sessions.contains(0) ? "bağlı" : "bağlı değil").append("\n");
        b.append("Denon amfi: ").append(bridge() ? (ampSt == null || ampSt.isEmpty() ? "köprü var" : ampSt) : "CAN köprüsü yok").append("\n");
        try {
            StringBuilder fx = new StringBuilder();
            for (android.media.audiofx.AudioEffect.Descriptor d : android.media.audiofx.AudioEffect.queryEffects()) fx.append(d.name).append(" · ");
            b.append("teybin ses efektleri: ").append(fx.length() == 0 ? "hiç yok" : fx).append("\n");
        } catch (Throwable t) { b.append("teybin ses efektleri: okunamadı\n"); }
        b.append("EQ testi: ").append(probeLast.isEmpty() ? "yapılmadı (müzik çalarken Hi-Fi > EQ testi)" : probeLast);
        return b.toString();
    }
}
