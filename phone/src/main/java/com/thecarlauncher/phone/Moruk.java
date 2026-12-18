package com.thecarlauncher.phone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.IBinder;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/**
 * "Moruk": the voice assistant (an ElevenLabs agent) running on the phone, which has the internet.
 * The phone's mic listens, the answer plays as media (so it goes to the car speakers through Android
 * Auto / Bluetooth). The car's live state from MyDS is passed in as context, and what the agent learns
 * about the people in the car is kept in a memory file and handed back at the start of the next talk.
 * The agent id and the API key are typed in by the owner and kept only on the phone.
 */
public class Moruk extends Service {

    public static volatile String status = "kapalı";
    public static volatile boolean on;
    public static volatile String lastHeard = "", lastSaid = "";
    public static volatile int level;

    private static final int SR = 16000;
    private static Moruk self;

    private OkHttpClient http;
    private WebSocket ws;
    private AudioRecord rec;
    private AudioTrack track;
    private Thread micThread, ctxThread;
    private volatile String convId;
    private volatile long speakingUntil, written, lastPlaying;

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("moruk", 0); }

    public static boolean configured(Context c) {
        SharedPreferences p = prefs(c);
        return !p.getString("agent", "").isEmpty() && !p.getString("key", "").isEmpty();
    }

    public static void save(Context c, String agent, String key) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (agent != null && !agent.trim().isEmpty()) e.putString("agent", agent.trim());
        if (key != null && !key.trim().isEmpty()) e.putString("key", key.trim());
        e.apply();
    }

    /** "own" = our own engine (phone ear + Gemini + phone voice), "eleven" = the ElevenLabs agent. */
    public static String engine(Context c) { return prefs(c).getString("engine", "own"); }

    public static void toggle(Context c) {
        boolean own = "own".equals(engine(c));
        if (on) { status = "kapalı"; stop(c); MorukOwn.stop(c); }
        else if (own) MorukOwn.start(c); else start(c);
    }

    public static boolean ready(Context c) { return "own".equals(engine(c)) ? MorukOwn.configured(c) : configured(c); }

    public static void start(Context c) {
        if (on) return;
        if (!configured(c)) { status = "önce ajan kimliği ve API anahtarı gir"; return; }
        status = "başlatılıyor…";
        try {
            Intent i = new Intent(c, Moruk.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Throwable t) { status = "başlatılamadı: " + t; }
    }

    public static void stop(Context c) { c.stopService(new Intent(c, Moruk.class)); }

    public static String memory(Context c) {
        try { return new String(java.nio.file.Files.readAllBytes(memFile(c).toPath()), StandardCharsets.UTF_8); } catch (Exception e) { return ""; }
    }

    public static void forget(Context c) { memFile(c).delete(); }

    static File memFile(Context c) { return new File(c.getFilesDir(), "moruk_hafiza.txt"); }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        self = this;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new NotificationChannel("moruk", "Moruk", NotificationManager.IMPORTANCE_LOW));
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "moruk") : new Notification.Builder(this);
        Notification n = b.setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("Moruk dinliyor").setOngoing(true).build();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            else startForeground(7, n);
        } catch (Throwable t) { status = "başlatılamadı: " + t; stopSelf(); return; }
        on = true;
        status = "bağlanıyor…";
        new Thread(new Runnable() { public void run() { connect(); } }).start();
    }

    @Override public int onStartCommand(Intent i, int f, int id) { return START_NOT_STICKY; }

    @Override public void onDestroy() {
        on = false;
        // keep an error message on screen; only a normal end shows "kapalı"
        if ("dinliyor".equals(status) || "konuşuyor".equals(status) || "bitti".equals(status) || "bağlanıyor…".equals(status)) status = "kapalı";
        try { if (ws != null) ws.close(1000, "bitti"); } catch (Exception ignored) { }
        ws = null;
        if (micThread != null) micThread.interrupt();
        if (ctxThread != null) ctxThread.interrupt();
        try { if (rec != null) { rec.stop(); rec.release(); } } catch (Exception ignored) { }
        try { if (track != null) { track.stop(); track.release(); } } catch (Exception ignored) { }
        rec = null; track = null;
        final String id = convId; final Context app = getApplicationContext();
        if (id != null) new Thread(new Runnable() { public void run() { learn(app, id); } }).start();
        self = null;
        super.onDestroy();
    }

    // ---- connection ----

    private void connect() {
        try {
            SharedPreferences p = prefs(this);
            String agent = p.getString("agent", ""), key = p.getString("key", "");
            JSONObject su = new JSONObject(get("https://api.elevenlabs.io/v1/convai/conversation/get-signed-url?agent_id="
                    + URLEncoder.encode(agent, "UTF-8"), key));
            String url = su.getString("signed_url");
            http = new OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(20, TimeUnit.SECONDS).build();
            ws = http.newWebSocket(new Request.Builder().url(url).build(), new WebSocketListener() {
                @Override public void onOpen(WebSocket w, Response r) { opened(w); }
                @Override public void onMessage(WebSocket w, String text) { message(w, text); }
                @Override public void onClosed(WebSocket w, int code, String reason) { closed(code == 1000 ? "bitti" : "kapandı: " + code + " " + reason); }
                @Override public void onClosing(WebSocket w, int code, String reason) { w.close(code, reason); }
                @Override public void onFailure(WebSocket w, Throwable t, Response r) { closed("bağlantı koptu: " + t + (r != null ? " (HTTP " + r.code() + ")" : "")); }
            });
        } catch (Exception e) {
            status = "bağlanamadı: " + e;
            stopSelf();
        }
    }

    private void closed(String why) {
        status = why;
        if (on) stopSelf();
    }

    private void opened(WebSocket w) {
        try {
            JSONObject init = new JSONObject().put("type", "conversation_initiation_client_data");
            String mem = memory(this).trim();
            init.put("dynamic_variables", new JSONObject().put("hafiza", mem.isEmpty() ? "(henüz not yok, yeni tanışıyoruz)" : tail(mem, 6000)));
            w.send(init.toString());
        } catch (Exception ignored) { }
        status = "dinliyor";
        try { startAudio(w); } catch (Throwable t) { status = "mikrofon açılamadı: " + t; stopSelf(); return; }
        ctxThread = new Thread(new Runnable() { public void run() {
            String prev = "";
            while (on && !Thread.currentThread().isInterrupted()) {
                String c = carContext();
                if (!c.isEmpty() && !c.equals(prev)) {
                    try { w.send(new JSONObject().put("type", "contextual_update").put("text", c).toString()); prev = c; } catch (Exception ignored) { }
                }
                try { Thread.sleep(30000); } catch (InterruptedException e) { return; }
            }
        } });
        ctxThread.start();
    }

    private boolean gate;

    public static float speed(Context c) { return prefs(c).getFloat("speed", 0.93f); }
    public static void setSpeed(Context c, float v) { prefs(c).edit().putFloat("speed", Math.max(0.7f, Math.min(1.2f, v))).apply(); }

    public static boolean echoGate(Context c) { return prefs(c).getBoolean("echoGate2", true); }
    public static void setEchoGate(Context c, boolean on) { prefs(c).edit().putBoolean("echoGate2", on).apply(); }

    private void startAudio(final WebSocket w) {
        gate = echoGate(this);
        int min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        // MIC, not VOICE_COMMUNICATION: with the car's Bluetooth / Android Auto connected, the "call" source
        // can be routed to a headset mic that is not open, and the 18.12 test heard mostly silence.
        rec = new AudioRecord(MediaRecorder.AudioSource.MIC, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, SR));
        int tmin = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        track = new AudioTrack(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                new AudioFormat.Builder().setSampleRate(SR).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
                Math.max(tmin, SR), AudioTrack.MODE_STREAM, android.media.AudioManager.AUDIO_SESSION_ID_GENERATE);
        // a touch slower than the voice's natural pace (owner's wish, 18.12): time-stretched, the pitch stays
        try { track.setPlaybackParams(new android.media.PlaybackParams().setSpeed(speed(this)).setPitch(1f)); } catch (Throwable ignored) { }
        track.play();
        rec.startRecording();
        try { if (android.media.audiofx.AutomaticGainControl.isAvailable()) { android.media.audiofx.AutomaticGainControl g = android.media.audiofx.AutomaticGainControl.create(rec.getAudioSessionId()); if (g != null) g.setEnabled(true); } } catch (Throwable ignored) { }
        try { if (android.media.audiofx.NoiseSuppressor.isAvailable()) { android.media.audiofx.NoiseSuppressor ns = android.media.audiofx.NoiseSuppressor.create(rec.getAudioSessionId()); if (ns != null) ns.setEnabled(true); } } catch (Throwable ignored) { }
        micThread = new Thread(new Runnable() { public void run() {
            byte[] buf = new byte[SR / 10 * 2];   // 100 ms
            byte[] quiet = new byte[buf.length];
            while (on && !Thread.currentThread().isInterrupted()) {
                int n = rec.read(buf, 0, buf.length);
                if (n <= 0) continue;
                // Normally the phone's echo canceller lets the owner talk over Moruk (barge-in). If the car
                // speakers are so loud that Moruk keeps hearing itself, "Yankı koruması" sends silence while it talks.
                long sum = 0; for (int k = 0; k + 1 < n; k += 2) { int v = (short) ((buf[k] & 0xff) | (buf[k + 1] << 8)); sum += Math.abs(v); }
                level = (int) Math.min(100, sum / Math.max(1, n / 2) / 40);
                // Moruk is "talking" while the track still has unplayed audio (by its play head, not by arrival
                // time) and for 1.2 s after: Bluetooth / Android Auto add up to a second before the car speakers
                // actually sound, and that late echo was heard as the owner speaking.
                long now = System.currentTimeMillis();
                AudioTrack t = track;
                long head = t == null ? 0 : (t.getPlaybackHeadPosition() & 0xffffffffL);
                if (written > head + SR / 100) lastPlaying = now;
                boolean talking = now - lastPlaying < 1200 || now < speakingUntil;
                if (!talking && "konuşuyor".equals(status)) status = "dinliyor";
                byte[] out = gate && talking ? quiet : buf;
                try { w.send(new JSONObject().put("user_audio_chunk", Base64.encodeToString(out, 0, n, Base64.NO_WRAP)).toString()); } catch (Exception ignored) { }
            }
        } });
        micThread.start();
    }

    private void message(WebSocket w, String text) {
        try {
            JSONObject o = new JSONObject(text);
            switch (o.optString("type")) {
                case "conversation_initiation_metadata":
                    convId = o.optJSONObject("conversation_initiation_metadata_event").optString("conversation_id", null);
                    break;
                case "ping": {
                    JSONObject pe = o.optJSONObject("ping_event");
                    w.send(new JSONObject().put("type", "pong").put("event_id", pe != null ? pe.optLong("event_id") : 0).toString());
                    break;
                }
                case "audio": {
                    JSONObject a = o.optJSONObject("audio_event");
                    if (a == null || track == null) break;
                    byte[] pcm = Base64.decode(a.optString("audio_base_64"), Base64.DEFAULT);
                    long ms = (long) (pcm.length * 1000L / (SR * 2) / speed(this));
                    long now = System.currentTimeMillis();
                    // the audio of one answer arrives in many pieces: add each piece's length once (no per-piece pad)
                    speakingUntil = now + 300;
                    status = "konuşuyor";
                    lastPlaying = System.currentTimeMillis();
                    track.write(pcm, 0, pcm.length);
                    written += pcm.length / 2;
                    break;
                }
                case "interruption":
                    if (track != null) { track.pause(); track.flush(); track.play(); }
                    speakingUntil = 0;
                    if (track != null) written = track.getPlaybackHeadPosition() & 0xffffffffL;
                    break;
                case "user_transcript": {
                    JSONObject u = o.optJSONObject("user_transcription_event");
                    if (u != null) lastHeard = u.optString("user_transcript");
                    status = "dinliyor";
                    break;
                }
                case "agent_response": {
                    JSONObject r = o.optJSONObject("agent_response_event");
                    if (r != null) lastSaid = r.optString("agent_response");
                    break;
                }
                default: break;
            }
        } catch (Exception ignored) { }
    }

    // ---- what MyDS knows about the car, in a sentence or two ----

    static String carContext() {
        JSONObject s = LinkService.last;
        if (s == null || s.length() == 0 || !LinkService.up) return "";
        StringBuilder b = new StringBuilder("Arabadan canlı bilgi (MyDS): ");
        if (s.has("speed")) b.append("hız ").append(s.optInt("speed")).append(" km/s, ");
        if (s.has("rpm")) b.append("devir ").append(s.optInt("rpm")).append(", ");
        if (s.has("coolant")) b.append("motor suyu ").append(Math.round(s.optDouble("coolant"))).append(" °C, ");
        if (s.has("batt")) b.append("akü ").append(s.optDouble("batt")).append(" V, ");
        if (s.has("range")) b.append("menzil ").append(s.optInt("range")).append(" km, ");
        if (s.has("outdoor")) b.append("dışarısı ").append(Math.round(s.optDouble("outdoor"))).append(" °C, ");
        if (s.optBoolean("cruiseOn")) b.append("hız sabitleyici devrede ").append(s.optInt("cruiseSet")).append(" km/s, ");
        JSONObject d = s.optJSONObject("dpf");
        if (d != null) {
            b.append("DPF is ").append(d.optDouble("soot")).append(" g/l");
            if (d.has("sinceKm")) b.append(", son temizlikten beri ").append(d.optInt("sinceKm")).append(" km");
            if (d.has("avgKm")) b.append(" (ortalama ").append(d.optInt("avgKm")).append(")");
            if (d.has("leftKm")) b.append(", DPF değişimine ").append(d.optInt("leftKm")).append(" km");
            b.append(", ");
        }
        if (s.optBoolean("navActive")) {
            b.append("navigasyon: ").append(s.optString("navDest", "?"));
            if (s.has("navKm")) b.append(", kalan ").append(s.optInt("navKm")).append(" km");
            if (s.has("navMin")) b.append(", ").append(s.optInt("navMin")).append(" dk");
            b.append(", ");
        }
        JSONArray al = s.optJSONArray("alerts");
        if (al != null && al.length() > 0) b.append("uyarılar: ").append(al.toString()).append(", ");
        String r = b.toString();
        return r.endsWith(", ") ? r.substring(0, r.length() - 2) + "." : r;
    }

    // ---- memory: what this talk taught Moruk, appended for the next one ----

    private static void learn(Context c, String id) {
        String key = prefs(c).getString("key", "");
        for (int i = 0; i < 12; i++) {
            try {
                Thread.sleep(i == 0 ? 15000 : 20000);
                JSONObject cv = new JSONObject(get("https://api.elevenlabs.io/v1/convai/conversations/" + URLEncoder.encode(id, "UTF-8"), key));
                String st = cv.optString("status");
                if ("processing".equals(st) || "in-progress".equals(st) || "initiated".equals(st)) continue;
                JSONObject an = cv.optJSONObject("analysis");
                JSONObject dc = an == null ? null : an.optJSONObject("data_collection_results");
                JSONObject f = dc == null ? null : dc.optJSONObject("moruk_ogrendikleri");
                String v = f == null ? "" : f.optString("value", "");
                if (v == null || v.trim().isEmpty() || "null".equals(v.trim())) return;
                String day = new java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.US).format(new java.util.Date());
                String all = memory(c) + "\n[" + day + "]\n" + v.trim() + "\n";
                java.nio.file.Files.write(memFile(c).toPath(), tail(all, 12000).getBytes(StandardCharsets.UTF_8));
                return;
            } catch (Exception ignored) { }
        }
    }

    static String tail(String s, int max) {
        if (s.length() <= max) return s;
        String t = s.substring(s.length() - max);
        int nl = t.indexOf('\n');
        return nl >= 0 ? t.substring(nl + 1) : t;
    }

    private static String get(String url, String key) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(10000); h.setReadTimeout(15000);
        h.setRequestProperty("xi-api-key", key);
        int code = h.getResponseCode();
        InputStream in = code < 400 ? h.getInputStream() : h.getErrorStream();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[8192]; int r;
        if (in != null) while ((r = in.read(b)) > 0) bo.write(b, 0, r);
        String body = new String(bo.toByteArray(), StandardCharsets.UTF_8);
        if (code >= 400) throw new Exception("HTTP " + code + (code == 401 ? " (API anahtarı geçersiz ya da Agents izni yok)" : code == 403 ? " (anahtarda ElevenLabs Agents izni yok)" : code == 404 ? " (ajan bulunamadı)" : "") + " " + body.substring(0, Math.min(160, body.length())));
        return body;
    }
}
