package com.thecarlauncher.phone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;

/**
 * Moruk on our own engine: the phone's speech recognizer is the ear, a language model (Gemini, the
 * owner's own key) is the brain, the phone's text-to-speech is the mouth. It talks and listens in
 * turns, so it can never hear itself. The character text, the memory and the car context are ours;
 * only the brain is rented, and it can be swapped.
 */
public class MorukOwn extends Service {

    private static MorukOwn self;
    private Handler main;
    private volatile long heardAt, speechAt;
    private volatile boolean speaking;
    private SpeechRecognizer ear;
    private TextToSpeech mouth;
    private volatile boolean mouthReady;
    private final ArrayList<JSONObject> history = new ArrayList<>();
    private final StringBuilder transcript = new StringBuilder();
    private String system;

    static boolean configured(Context c) { return !Moruk.prefs(c).getString("gemini", "").isEmpty(); }

    static String model(Context c) { return Moruk.prefs(c).getString("model", "gemini-flash-latest"); }

    public static void start(Context c) {
        if (Moruk.on) return;
        if (!configured(c)) { Moruk.status = "önce Ayarlar › Moruk'a Gemini anahtarını gir"; return; }
        Moruk.status = "başlatılıyor…";
        try {
            Intent i = new Intent(c, MorukOwn.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Throwable t) { Moruk.status = "başlatılamadı: " + t; }
    }

    public static void stop(Context c) { Moruk.status = "kapalı"; c.stopService(new Intent(c, MorukOwn.class)); }

    @Override public IBinder onBind(Intent i) { return null; }

    /** A tap on the wave: cut Moruk short and listen, or (while listening) say "I'm done". */
    public static void tap() {
        final MorukOwn m = self;
        if (m == null) return;
        m.main.post(new Runnable() { public void run() {
            if (m.speaking) {
                m.speaking = false;
                try { if (m.mouth != null) m.mouth.stop(); } catch (Throwable ignored) { }
                try { android.media.AudioTrack t = m.playing; if (t != null) t.pause(); } catch (Throwable ignored) { }
                m.listen();
            } else if (m.ear != null && m.speechAt > 0) {
                try { m.ear.stopListening(); } catch (Throwable ignored) { }
            }
        } });
    }

    @Override public void onCreate() {
        super.onCreate();
        main = new Handler(Looper.getMainLooper());
        self = this;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new NotificationChannel("moruk", "Moruk", NotificationManager.IMPORTANCE_LOW));
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, "moruk") : new Notification.Builder(this);
        Notification n = b.setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("Moruk dinliyor").setOngoing(true).build();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            else startForeground(7, n);
        } catch (Throwable t) { Moruk.status = "başlatılamadı: " + t; stopSelf(); return; }
        Moruk.on = true;
        Moruk.lastHeard = ""; Moruk.lastSaid = "";
        system = buildSystem();
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { Moruk.status = "telefonda konuşma tanıma yok (Google uygulaması gerekli)"; stopSelf(); return; }
        ear = SpeechRecognizer.createSpeechRecognizer(this);
        ear.setRecognitionListener(listener);
        mouth = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
            @Override public void onInit(int st) {
                if (st != TextToSpeech.SUCCESS) { Moruk.status = "konuşma motoru açılamadı"; stopSelf(); return; }
                int r = mouth.setLanguage(new Locale("tr", "TR"));
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) Moruk.status = "Türkçe ses yok: Ayarlar › Metin okuma'dan Türkçe sesi indir";
                mouth.setSpeechRate(Moruk.speed(MorukOwn.this));
                mouth.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) { Moruk.status = "konuşuyor"; speaking = true; }
                    @Override public void onDone(String id) { speaking = false; main.postDelayed(new Runnable() { public void run() { listen(); } }, 250); }
                    @Override public void onError(String id) { main.post(new Runnable() { public void run() { listen(); } }); }
                });
                mouthReady = true;
                say(firstMessage());
            }
        });
    }

    @Override public int onStartCommand(Intent i, int f, int id) { return START_NOT_STICKY; }

    @Override public void onDestroy() {
        self = null;
        Moruk.on = false;
        if (!Moruk.status.startsWith("bağlan") && !Moruk.status.contains("yok") && !Moruk.status.contains("anahtar")) Moruk.status = "kapalı";
        try { if (ear != null) { ear.cancel(); ear.destroy(); } } catch (Throwable ignored) { }
        try { if (mouth != null) { mouth.stop(); mouth.shutdown(); } } catch (Throwable ignored) { }
        try { android.media.AudioTrack t = playing; if (t != null) t.stop(); } catch (Throwable ignored) { }
        final String t = transcript.toString();
        final Context app = getApplicationContext();
        if (t.length() > 40) new Thread(new Runnable() { public void run() { learn(app, t); } }).start();
        super.onDestroy();
    }

    // ---- the character ----

    private String buildSystem() {
        String k;
        try (InputStream in = getAssets().open("moruk/karakter.txt")) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192]; int r;
            while ((r = in.read(b)) > 0) bo.write(b, 0, r);
            k = new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) { k = "Sen Moruk'sun, samimi ve kısa konuşan bir yol arkadaşı."; }
        String name = Moruk.prefs(this).getString("name", "").trim();
        if (name.isEmpty()) name = "sürücü";
        String mem = Moruk.memory(this).trim();
        return k.replace("{{ad}}", name).replace("{{hafiza}}", mem.isEmpty() ? "(henüz not yok, yeni tanışıyoruz)" : Moruk.tail(mem, 6000));
    }

    private String firstMessage() {
        String[] a = {"Moruk! Hoş geldin, nabıyosun? Nereye gidiyoruz?", "He moruk, buradayım. Söyle bakalım.", "Moruk! Hayırdır, nereye böyle?"};
        return a[(int) (Math.random() * a.length)];
    }

    // ---- mouth ----

    private void say(String text) {
        String clean = text == null ? "" : text.replaceAll("\\[[^\\]]*\\]", "").replaceAll("[*_#`]", "").replaceAll("\\s+", " ").trim();
        if (clean.isEmpty() || clean.matches("[.…\\s]*")) { listen(); return; }
        Moruk.lastSaid = clean;
        try { history.add(new JSONObject().put("role", "model").put("parts", new JSONArray().put(new JSONObject().put("text", clean)))); } catch (Exception ignored) { }
        transcript.append("Moruk: ").append(clean).append('\n');
        if ("gemini".equals(voiceEngine(this))) {
            final String txt = clean;
            Moruk.status = "konuşuyor";
            speaking = true;
            new Thread(new Runnable() { public void run() {
                try { speakGemini(txt); boolean was = speaking; speaking = false; if (was) main.postDelayed(new Runnable() { public void run() { listen(); } }, 250); return; }
                catch (Throwable e) { Moruk.status = "Gemini sesi alınamadı (" + e.getMessage() + "), telefon sesi"; }
                main.post(new Runnable() { public void run() { phoneSay(txt); } });
            } }).start();
            return;
        }
        phoneSay(clean);
    }

    private void phoneSay(String clean) {
        if (!mouthReady) { listen(); return; }
        Bundle p = new Bundle();
        mouth.speak(clean, TextToSpeech.QUEUE_FLUSH, p, "m" + System.currentTimeMillis());
    }

    // ---- Gemini's own voice: natural, styled; the phone voice is the fallback ----

    static String voiceEngine(Context c) { return Moruk.prefs(c).getString("voiceEngine", "gemini"); }
    static String voiceName(Context c) { return Moruk.prefs(c).getString("voiceName", "Zubenelgenubi"); }
    static String ttsModel(Context c) { return Moruk.prefs(c).getString("ttsModel", "gemini-3.8-flash-tts"); }

    private volatile android.media.AudioTrack playing;

    private void speakGemini(String text) throws Exception {
        String style = Moruk.prefs(this).getString("voiceStyle", "İstanbul ağzıyla, samimi, rahat, gülümseyerek konuşan bir kanka; doğal duraksamalar, sunucu gibi değil");
        JSONObject part = new JSONObject().put("text", text).put("speech_metadata", new JSONObject().put("style", style));
        JSONObject body = new JSONObject()
                .put("contents", new JSONArray().put(new JSONObject().put("role", "user").put("parts", new JSONArray().put(part))))
                .put("generationConfig", new JSONObject()
                        .put("responseModalities", new JSONArray().put("AUDIO"))
                        .put("speechConfig", new JSONObject().put("voiceConfig", new JSONObject()
                                .put("prebuiltVoiceConfig", new JSONObject().put("voiceName", voiceName(this))))));
        JSONObject j;
        try { j = post(this, ttsModel(this), body); }
        catch (Exception e) {
            // some model versions take the voice as {voice: name}
            body.getJSONObject("generationConfig").getJSONObject("speechConfig").put("voiceConfig", new JSONObject().put("voice", voiceName(this)));
            j = post(this, ttsModel(this), body);
        }
        JSONObject inl = j.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData");
        byte[] a = android.util.Base64.decode(inl.getString("data"), android.util.Base64.DEFAULT);
        int rate = 24000, off = 0;
        String mime = inl.optString("mimeType", "");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("rate=(\\d+)").matcher(mime);
        if (m.find()) rate = Integer.parseInt(m.group(1));
        if (a.length > 44 && a[0] == 'R' && a[1] == 'I' && a[2] == 'F' && a[3] == 'F') {
            rate = (a[24] & 0xff) | (a[25] & 0xff) << 8 | (a[26] & 0xff) << 16 | (a[27] & 0xff) << 24;
            for (int i = 12; i + 8 < a.length; ) {   // find the "data" chunk
                int len = (a[i + 4] & 0xff) | (a[i + 5] & 0xff) << 8 | (a[i + 6] & 0xff) << 16 | (a[i + 7] & 0xff) << 24;
                if (a[i] == 'd' && a[i + 1] == 'a' && a[i + 2] == 't' && a[i + 3] == 'a') { off = i + 8; break; }
                i += 8 + len;
            }
        }
        int n = (a.length - off) & ~1;
        android.media.AudioTrack t = new android.media.AudioTrack(
                new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                new android.media.AudioFormat.Builder().setSampleRate(rate).setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO).setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).build(),
                n, android.media.AudioTrack.MODE_STATIC, android.media.AudioManager.AUDIO_SESSION_ID_GENERATE);
        t.write(a, off, n);
        try { t.setPlaybackParams(new android.media.PlaybackParams().setSpeed(Moruk.speed(this)).setPitch(1f)); } catch (Throwable ignored) { }
        playing = t;
        t.play();
        int frames = n / 2;
        long until = System.currentTimeMillis() + (long) (frames * 1000L / rate / Moruk.speed(this)) + 3000;
        while (Moruk.on && speaking && System.currentTimeMillis() < until && t.getPlaybackHeadPosition() < frames - 10) Thread.sleep(40);
        Thread.sleep(300);   // let Bluetooth / Android Auto finish before the ear opens
        try { t.stop(); } catch (Throwable ignored) { }
        t.release();
        playing = null;
    }

    private static JSONObject post(Context c, String model, JSONObject body) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL("https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent").openConnection();
        h.setConnectTimeout(10000); h.setReadTimeout(30000);
        h.setRequestMethod("POST"); h.setDoOutput(true);
        h.setRequestProperty("Content-Type", "application/json");
        h.setRequestProperty("x-goog-api-key", Moruk.prefs(c).getString("gemini", ""));
        try (OutputStream o = h.getOutputStream()) { o.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
        int code = h.getResponseCode();
        InputStream in = code < 400 ? h.getInputStream() : h.getErrorStream();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[16384]; int r;
        if (in != null) while ((r = in.read(b)) > 0) bo.write(b, 0, r);
        String s = new String(bo.toByteArray(), StandardCharsets.UTF_8);
        if (code >= 400) throw new Exception("HTTP " + code + " " + s.substring(0, Math.min(120, s.length())));
        return new JSONObject(s);
    }

    // ---- ear ----

    private void listen() {
        if (!Moruk.on || ear == null) return;
        Moruk.status = "dinliyor";
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "tr-TR");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        speechAt = 0; heardAt = 0; Moruk.lastHeard = "";
        try { ear.startListening(i); } catch (Throwable t) { Moruk.status = "dinleme açılamadı: " + t; }
        main.removeCallbacks(watch);
        main.postDelayed(watch, 400);
    }

    /** Road noise can keep the recognizer from ever hearing "silence": close the turn ourselves when
     *  the words have not changed for 1.3 s, or after 12 s of talking. */
    private final Runnable watch = new Runnable() { public void run() {
        if (!Moruk.on || speaking || ear == null) return;
        long now = System.currentTimeMillis();
        if (speechAt > 0 && ((heardAt > 0 && now - heardAt > 1300) || now - speechAt > 12000)) {
            try { ear.stopListening(); } catch (Throwable ignored) { }
            return;
        }
        main.postDelayed(this, 300);
    } };

    private final RecognitionListener listener = new RecognitionListener() {
        @Override public void onReadyForSpeech(Bundle b) { Moruk.status = "dinliyor"; }
        @Override public void onBeginningOfSpeech() { Moruk.status = "duyuyor…"; speechAt = System.currentTimeMillis(); }
        @Override public void onRmsChanged(float db) { Moruk.level = (int) Math.max(0, Math.min(100, (db + 2) * 8)); }
        @Override public void onBufferReceived(byte[] b) { }
        @Override public void onEndOfSpeech() { Moruk.status = "düşünüyor…"; }
        @Override public void onPartialResults(Bundle b) {
            ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (r != null && !r.isEmpty() && !r.get(0).equals(Moruk.lastHeard)) { Moruk.lastHeard = r.get(0); heardAt = System.currentTimeMillis(); if (speechAt == 0) speechAt = heardAt; }
        }
        @Override public void onEvent(int t, Bundle b) { }
        @Override public void onError(int err) {
            if (!Moruk.on) return;
            // the turn was closed by us but the recognizer had no final text: use what it heard so far
            if (err == SpeechRecognizer.ERROR_NO_MATCH && Moruk.lastHeard != null && Moruk.lastHeard.trim().length() > 1) {
                final String h = Moruk.lastHeard.trim();
                Moruk.status = "düşünüyor…"; transcript.append("Sürücü: ").append(h).append('\n');
                new Thread(new Runnable() { public void run() { think(h); } }).start();
                return;
            }
            // silence or nothing understood: just listen again, no nagging
            if (err == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) { Moruk.status = "mikrofon izni yok"; stopSelf(); return; }
            if (err == SpeechRecognizer.ERROR_NETWORK || err == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) Moruk.status = "konuşma tanıma interneti yok, tekrar dinliyor";
            main.postDelayed(new Runnable() { public void run() { listen(); } }, err == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ? 600 : 150);
        }
        @Override public void onResults(Bundle b) {
            ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            String h0 = r == null || r.isEmpty() ? "" : r.get(0).trim();
            if (h0.isEmpty() && Moruk.lastHeard != null) h0 = Moruk.lastHeard.trim();
            final String heard = h0;
            if (heard.isEmpty()) { listen(); return; }
            Moruk.lastHeard = heard;
            Moruk.status = "düşünüyor…";
            transcript.append("Sürücü: ").append(heard).append('\n');
            new Thread(new Runnable() { public void run() { think(heard); } }).start();
        }
    };

    // ---- brain ----

    private void think(String heard) {
        String reply;
        try {
            String car = Moruk.carContext();
            JSONObject u = new JSONObject().put("role", "user").put("parts", new JSONArray().put(new JSONObject().put("text", (car.isEmpty() ? "" : "[" + car + "]\n") + heard)));
            history.add(u);
            while (history.size() > 30) history.remove(0);
            if (!history.isEmpty() && "model".equals(history.get(0).optString("role"))) {
                // a conversation must start with the user's turn
                history.add(0, new JSONObject().put("role", "user").put("parts", new JSONArray().put(new JSONObject().put("text", "(araca bindi)"))));
            }
            reply = ask(getApplicationContext(), system, new JSONArray(history), 300);
        } catch (Exception e) {
            reply = "";
            Moruk.status = "beyin cevap vermedi: " + e.getMessage();
            final String err = e.getMessage() == null ? "" : e.getMessage();
            if (err.contains("429")) { main.post(new Runnable() { public void run() { say("Moruk, bugünlük çok konuştuk, beynim nefes alsın. Bir dakika sonra tekrar dene."); } }); return; }
        }
        final String out = reply;
        main.post(new Runnable() { public void run() { say(out); } });
    }

    /** One call to Gemini; returns the text of the answer. */
    static String ask(Context c, String system, JSONArray contents, int maxTokens) throws Exception {
        String key = Moruk.prefs(c).getString("gemini", "");
        JSONObject body = new JSONObject();
        body.put("system_instruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", system))));
        body.put("contents", contents);
        body.put("generationConfig", new JSONObject().put("temperature", 0.9).put("maxOutputTokens", maxTokens));
        JSONArray safety = new JSONArray();
        for (String cat : new String[]{"HARM_CATEGORY_HARASSMENT", "HARM_CATEGORY_HATE_SPEECH", "HARM_CATEGORY_SEXUALLY_EXPLICIT", "HARM_CATEGORY_DANGEROUS_CONTENT"})
            safety.put(new JSONObject().put("category", cat).put("threshold", "BLOCK_ONLY_HIGH"));
        body.put("safetySettings", safety);
        HttpURLConnection h = (HttpURLConnection) new URL("https://generativelanguage.googleapis.com/v1beta/models/" + model(c) + ":generateContent").openConnection();
        h.setConnectTimeout(10000); h.setReadTimeout(30000);
        h.setRequestMethod("POST");
        h.setDoOutput(true);
        h.setRequestProperty("Content-Type", "application/json");
        h.setRequestProperty("x-goog-api-key", key);
        try (OutputStream o = h.getOutputStream()) { o.write(body.toString().getBytes(StandardCharsets.UTF_8)); }
        int code = h.getResponseCode();
        InputStream in = code < 400 ? h.getInputStream() : h.getErrorStream();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[8192]; int r;
        if (in != null) while ((r = in.read(b)) > 0) bo.write(b, 0, r);
        String s = new String(bo.toByteArray(), StandardCharsets.UTF_8);
        if (code >= 400) throw new Exception("HTTP " + code + (code == 400 || code == 403 ? " (anahtar ya da model adı hatalı)" : code == 429 ? " (ücretsiz sınır doldu)" : "") + " " + s.substring(0, Math.min(140, s.length())));
        JSONObject j = new JSONObject(s);
        JSONArray cand = j.optJSONArray("candidates");
        if (cand == null || cand.length() == 0) return "";
        JSONArray parts = cand.getJSONObject(0).optJSONObject("content") == null ? null : cand.getJSONObject(0).getJSONObject("content").optJSONArray("parts");
        StringBuilder t = new StringBuilder();
        if (parts != null) for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.getJSONObject(i);
            if (!p.optBoolean("thought")) t.append(p.optString("text"));
        }
        return t.toString().trim();
    }

    // ---- memory ----

    private static void learn(Context c, String transcript) {
        try {
            String sys = "Bir sesli asistanın (Moruk) konuşma dökümünü okuyup yeni öğrenilenleri not çıkaran yardımcısın. Her not tek satır ve şu başlıklardan biriyle başlar: 'Kişi:', 'Beğenilen:', 'Sevmediği:', 'Tercih:', 'Anı:', 'Kural:'. "
                    + "Sağlık, para, hesap, şifre, kimlik, adres ve aile sırlarını ancak sürücü açıkça 'bunu hatırla' dediyse yaz. Çocuklarla ilgili sadece ad, yaş ve sevdiği oyunlar. Yeni bir şey yoksa sadece YOK yaz. Uydurma.";
            JSONArray contents = new JSONArray().put(new JSONObject().put("role", "user").put("parts", new JSONArray().put(new JSONObject().put("text",
                    "Şimdiye kadarki notlar:\n" + Moruk.tail(Moruk.memory(c), 3000) + "\n\nBu konuşma:\n" + Moruk.tail(transcript, 8000)))));
            String v = ask(c, sys, contents, 400);
            if (v.isEmpty() || v.trim().equalsIgnoreCase("YOK")) return;
            String day = new java.text.SimpleDateFormat("dd.MM.yyyy", Locale.US).format(new java.util.Date());
            String all = Moruk.memory(c) + "\n[" + day + "]\n" + v.trim() + "\n";
            java.nio.file.Files.write(Moruk.memFile(c).toPath(), Moruk.tail(all, 12000).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
    }
}
