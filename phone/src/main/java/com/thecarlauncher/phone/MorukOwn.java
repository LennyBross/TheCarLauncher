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

    private Handler main;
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

    @Override public void onCreate() {
        super.onCreate();
        main = new Handler(Looper.getMainLooper());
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
                    @Override public void onStart(String id) { Moruk.status = "konuşuyor"; }
                    @Override public void onDone(String id) { main.postDelayed(new Runnable() { public void run() { listen(); } }, 250); }
                    @Override public void onError(String id) { main.post(new Runnable() { public void run() { listen(); } }); }
                });
                mouthReady = true;
                say(firstMessage());
            }
        });
    }

    @Override public int onStartCommand(Intent i, int f, int id) { return START_NOT_STICKY; }

    @Override public void onDestroy() {
        Moruk.on = false;
        if (!Moruk.status.startsWith("bağlan") && !Moruk.status.contains("yok") && !Moruk.status.contains("anahtar")) Moruk.status = "kapalı";
        try { if (ear != null) { ear.cancel(); ear.destroy(); } } catch (Throwable ignored) { }
        try { if (mouth != null) { mouth.stop(); mouth.shutdown(); } } catch (Throwable ignored) { }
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
        if (!mouthReady) return;
        Bundle p = new Bundle();
        mouth.speak(clean, TextToSpeech.QUEUE_FLUSH, p, "m" + System.currentTimeMillis());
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
        try { ear.startListening(i); } catch (Throwable t) { Moruk.status = "dinleme açılamadı: " + t; }
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override public void onReadyForSpeech(Bundle b) { Moruk.status = "dinliyor"; }
        @Override public void onBeginningOfSpeech() { Moruk.status = "duyuyor…"; }
        @Override public void onRmsChanged(float db) { Moruk.level = (int) Math.max(0, Math.min(100, (db + 2) * 8)); }
        @Override public void onBufferReceived(byte[] b) { }
        @Override public void onEndOfSpeech() { Moruk.status = "düşünüyor…"; }
        @Override public void onPartialResults(Bundle b) {
            ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (r != null && !r.isEmpty()) Moruk.lastHeard = r.get(0);
        }
        @Override public void onEvent(int t, Bundle b) { }
        @Override public void onError(int err) {
            if (!Moruk.on) return;
            // silence or nothing understood: just listen again, no nagging
            if (err == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) { Moruk.status = "mikrofon izni yok"; stopSelf(); return; }
            if (err == SpeechRecognizer.ERROR_NETWORK || err == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) Moruk.status = "konuşma tanıma interneti yok, tekrar dinliyor";
            main.postDelayed(new Runnable() { public void run() { listen(); } }, err == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ? 600 : 150);
        }
        @Override public void onResults(Bundle b) {
            ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            final String heard = r == null || r.isEmpty() ? "" : r.get(0).trim();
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
