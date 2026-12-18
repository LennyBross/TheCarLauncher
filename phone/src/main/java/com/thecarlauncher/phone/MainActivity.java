package com.thecarlauncher.phone;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

/**
 * Two pages in one WebView:
 *  - "Kontrol" (assets/phone/index.html): car data, music, theme, brightness, shortcuts, sized for the phone;
 *  - "Ekran": the unit's own theme page (same files as on the car), landscape, fed with the unit's live
 *    state; its keys drive the car screen.
 * Both get {@code car.update(state)} like on the unit and call {@code Car.*}.
 */
public class MainActivity extends Activity implements LinkService.Listener {
    private WebView web;
    private boolean ready, mirror;

    static String page(int theme) {
        switch (theme) {
            case 6: return "drive.html";
            case 7: return "ds4plus.html";
            case 9: return "live.html";
            case 10: return "denon.html";
            case 11: return "literatur.html";
            case 12: return "pano.html";
            case 13: return "sade.html";
            case 8: return "stock.html";
            default: return "panel.html";
        }
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.setBackgroundColor(0xFF000000);
        web.addJavascriptInterface(new Bridge(), "Car");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView v, String url) {
                ready = true;
                if (mirror && LinkService.last.optInt("theme", -1) == 8)
                    v.evaluateJavascript("(function(){document.documentElement.classList.add('stock');var l=document.createElement('link');l.rel='stylesheet';l.href='stock.css';document.head.appendChild(l);})()", null);
                push(LinkService.last);
                status();
                updateBanner();
            }
        });
        LinkService.start(this);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        showControl();
        // a newer MYDS Telefon on GitHub? (checked at every start, quietly)
        new Thread(new Runnable() {
            public void run() {
                if (Updater.check(MainActivity.this)) runOnUiThread(new Runnable() { public void run() { updateBanner(); } });
            }
        }, "update-check").start();
    }

    private void updateBanner() {
        if (!ready || Updater.newCode < 0 || mirror) return;
        web.evaluateJavascript("window.updateAvail&&updateAvail('" + Updater.newName.replace("'", "") + "')", null);
    }

    private void showControl() {
        mirror = false;
        ready = false;
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        getWindow().getDecorView().setSystemUiVisibility(0);
        web.loadUrl("file:///android_asset/phone/index.html");
    }

    private void showMirror() {
        mirror = true;
        ready = false;
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        web.loadUrl("file:///android_asset/themes/" + page(LinkService.last.optInt("theme", 13)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        LinkService.listener = this;
        if (ready) { push(LinkService.last); status(); }
    }

    @Override
    protected void onPause() {
        if (LinkService.listener == this) LinkService.listener = null;
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (mirror) showControl(); else super.onBackPressed();
    }

    private int shownTheme = -1;

    @Override
    public void onState(JSONObject st) {
        // the theme was changed (here or on the car): the mirror follows
        int t = st.optInt("theme", -1);
        if (mirror && t >= 0 && shownTheme >= 0 && t != shownTheme) { shownTheme = t; showMirror(); return; }
        shownTheme = t;
        push(st);
    }

    @Override
    public void onStatus(String s, boolean up) { status(); }

    private void push(JSONObject st) {
        if (!ready || st == null) return;
        web.evaluateJavascript("window.car&&car.update(" + st.toString() + ")", null);
    }

    private void status() {
        if (!ready) return;
        try {
            JSONObject o = new JSONObject().put("text", LinkService.status).put("up", LinkService.up)
                    .put("media", MediaWatch.allowed(this));
            web.evaluateJavascript("window.linkStatus&&linkStatus(" + o + ")", null);
        } catch (Exception ignored) { }
    }

    private void ui(Runnable r) { runOnUiThread(r); }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == 72 && res == RESULT_OK && data != null) {
            java.util.List<android.net.Uri> us = new java.util.ArrayList<>();
            if (data.getClipData() != null) for (int k = 0; k < data.getClipData().getItemCount(); k++) us.add(data.getClipData().getItemAt(k).getUri());
            else if (data.getData() != null) us.add(data.getData());
            if (!us.isEmpty()) FileSend.send(this, us, pendingUse);
        }
        if (req == 71 && res == RESULT_OK && data != null && data.getData() != null) {
            final android.net.Uri u = data.getData();
            new Thread(new Runnable() { public void run() { CarPhoto.fromPick(MainActivity.this, u); } }).start();
        }
    }

    private String pendingUse = "save";

    /** What the pages call. Commands go to the unit; a few things are local to the phone. */
    public class Bridge {
        @JavascriptInterface public int theme() { return LinkService.last.optInt("theme", 13); }
        @JavascriptInterface public String uiFont() { return ""; }
        @JavascriptInterface public int dayMode() { return LinkService.last.optInt("dayMode", 2); }
        @JavascriptInterface public boolean phone() { return true; }

        @JavascriptInterface public void open(final String what) {
            if ("mirror".equals(what)) { ui(new Runnable() { public void run() { showMirror(); } }); return; }
            if ("control".equals(what)) { ui(new Runnable() { public void run() { showControl(); } }); return; }
            LinkService.open(what);
        }
        /** An installed app's own icon as a PNG data URL ("" when the app is not on the phone). */
        @JavascriptInterface public String appIcon(String pkg) {
            try {
                android.graphics.drawable.Drawable d = getPackageManager().getApplicationIcon(pkg);
                android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(144, 144, android.graphics.Bitmap.Config.ARGB_8888);
                android.graphics.Canvas c = new android.graphics.Canvas(b);
                d.setBounds(0, 0, 144, 144);
                d.draw(c);
                java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
                b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o);
                return "data:image/png;base64," + android.util.Base64.encodeToString(o.toByteArray(), android.util.Base64.NO_WRAP);
            } catch (Throwable e) {
                return "";
            }
        }
        @JavascriptInterface public void media(String what) { LinkService.open("media:" + what); }
        @JavascriptInterface public void setNight(boolean n) { LinkService.open("night:" + (n ? "1" : "0")); }
        @JavascriptInterface public void setAutoNight() { LinkService.open("night:auto"); }
        @JavascriptInterface public void setBrightness(int pct) { LinkService.open("bright:" + pct); }
        @JavascriptInterface public void setTheme(int t) { LinkService.open("theme:" + t); }
        @JavascriptInterface public void send(String what) { LinkService.open(what); }
        @JavascriptInterface public void phoneMedia(String a) { MediaWatch.control(a); }
        @JavascriptInterface public String phoneNow() { JSONObject m = MediaWatch.mediaJson(); return m == null ? "{}" : m.toString(); }
        @JavascriptInterface public String mediaArt() { return ""; }
        @JavascriptInterface public String phoneArt() { return MediaWatch.coverNow(); }
        @JavascriptInterface public String mediaArtistPic() { return ""; }

        @JavascriptInterface public void doUpdate() {
            ui(new Runnable() {
                public void run() {
                    // Android 8+: the user allows this app to install updates once
                    if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
                        startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:" + getPackageName())));
                        return;
                    }
                    Updater.install(MainActivity.this);
                }
            });
        }
        @JavascriptInterface public String updateState() { return Updater.state; }

        /** The last freeze report from MyDS ("" when none). */
        @JavascriptInterface public String carPhoto() { return CarPhoto.data(MainActivity.this); }
        @JavascriptInterface public void pickCar() {
            ui(new Runnable() { public void run() {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
                try { startActivityForResult(Intent.createChooser(i, "Araç fotoğrafı"), 71); } catch (Exception ignored) { }
            } });
        }
        /** Pick pictures, songs or any files to send to the unit; use = "save" or "car". */
        @JavascriptInterface public void pickFiles(final String use, final String type) {
            pendingUse = "car".equals(use) ? "car" : "save";
            ui(new Runnable() { public void run() {
                Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType(type == null || type.isEmpty() ? "*/*" : type)
                        .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, !"car".equals(use));
                try { startActivityForResult(Intent.createChooser(i, "Teybe gönder"), 72); } catch (Exception ignored) { }
            } });
        }
        @JavascriptInterface public String fileStatus() {
            android.content.SharedPreferences p = LinkService.prefs(MainActivity.this);
            return System.currentTimeMillis() - p.getLong("fileAt", 0) < 10 * 60000 ? p.getString("fileSt", "") : "";
        }
        @JavascriptInterface public String diag() { return LinkService.prefs(MainActivity.this).getString("diag", ""); }

        @JavascriptInterface public String trip() {
            android.content.SharedPreferences p = LinkService.prefs(MainActivity.this);
            String n = p.getString("trip", "");
            return n.isEmpty() ? "" : n + "|" + p.getLong("tripAt", 0);
        }
        @JavascriptInterface public void tripShare() {
            String u = LinkService.prefs(MainActivity.this).getString("tripUri", "");
            if (u.isEmpty()) return;
            final android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(android.content.Intent.EXTRA_STREAM, android.net.Uri.parse(u)).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            runOnUiThread(new Runnable() { public void run() { try { startActivity(android.content.Intent.createChooser(i, "Sürüş kaydını gönder")); } catch (Exception ignored) { } } });
        }
        /** The one-button package: name|time, and sharing it. */
        @JavascriptInterface public String paket() {
            android.content.SharedPreferences p = LinkService.prefs(MainActivity.this);
            String n = p.getString("paket", "");
            return n.isEmpty() ? "" : n + "|" + p.getLong("paketAt", 0);
        }
        @JavascriptInterface public void paketShare() {
            String u = LinkService.prefs(MainActivity.this).getString("paketUri", "");
            if (u.isEmpty()) return;
            final android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(android.content.Intent.EXTRA_STREAM, android.net.Uri.parse(u)).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            runOnUiThread(new Runnable() { public void run() { try { startActivity(android.content.Intent.createChooser(i, "MyDS paketini gönder")); } catch (Exception ignored) { } } });
        }
        // ---- Moruk, the voice assistant ----
        @JavascriptInterface public String moruk() {
            try {
                return new org.json.JSONObject().put("on", Moruk.on).put("status", Moruk.status).put("heard", Moruk.lastHeard)
                        .put("said", Moruk.lastSaid).put("level", Moruk.level).put("ready", Moruk.ready(MainActivity.this)).put("engine", Moruk.engine(MainActivity.this))
                        .put("mem", Moruk.memory(MainActivity.this).length()).toString();
            } catch (Exception e) { return "{}"; }
        }
        @JavascriptInterface public void morukToggle() {
            if (!Moruk.on && Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                runOnUiThread(new Runnable() { public void run() { requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 9); } });
                Moruk.status = "mikrofon izni ver, sonra tekrar bas";
                return;
            }
            Moruk.toggle(MainActivity.this);
        }
        @JavascriptInterface public void morukSave(String agent, String key) { Moruk.save(MainActivity.this, agent, key); }
        @JavascriptInterface public void morukOwnSave(String gemini, String name, String model) {
            android.content.SharedPreferences.Editor e = Moruk.prefs(MainActivity.this).edit();
            if (gemini != null && !gemini.trim().isEmpty()) e.putString("gemini", gemini.trim());
            if (name != null && !name.trim().isEmpty()) e.putString("name", name.trim());
            if (model != null && !model.trim().isEmpty()) e.putString("model", model.trim());
            e.apply();
        }
        @JavascriptInterface public String morukOwnInfo() {
            android.content.SharedPreferences p = Moruk.prefs(MainActivity.this);
            try { return new org.json.JSONObject().put("gemini", !p.getString("gemini", "").isEmpty()).put("name", p.getString("name", "")).put("model", MorukOwn.model(MainActivity.this)).toString(); } catch (Exception x) { return "{}"; }
        }
        @JavascriptInterface public void morukEngine(String e) { Moruk.prefs(MainActivity.this).edit().putString("engine", "eleven".equals(e) ? "eleven" : "own").apply(); }
        @JavascriptInterface public String morukMemory() { return Moruk.memory(MainActivity.this); }
        @JavascriptInterface public float morukSpeed() { return Moruk.speed(MainActivity.this); }
        @JavascriptInterface public void morukSetSpeed(float v) { Moruk.setSpeed(MainActivity.this, v); }
        @JavascriptInterface public boolean morukEcho() { return Moruk.echoGate(MainActivity.this); }
        @JavascriptInterface public void morukSetEcho(boolean on) { Moruk.setEchoGate(MainActivity.this, on); }
        @JavascriptInterface public void morukTap() { MorukOwn.tap(); }
        @JavascriptInterface public String morukVoice() {
            android.content.SharedPreferences p = Moruk.prefs(MainActivity.this);
            try { return new org.json.JSONObject().put("engine", MorukOwn.voiceEngine(MainActivity.this)).put("name", MorukOwn.voiceName(MainActivity.this)).toString(); } catch (Exception x) { return "{}"; }
        }
        @JavascriptInterface public void morukSetVoice(String engine, String name) {
            android.content.SharedPreferences.Editor e = Moruk.prefs(MainActivity.this).edit();
            if (engine != null) e.putString("voiceEngine", "phone".equals(engine) ? "phone" : "gemini");
            if (name != null && !name.isEmpty()) e.putString("voiceName", name);
            e.apply();
        }
        @JavascriptInterface public void morukForget() { Moruk.forget(MainActivity.this); }

        @JavascriptInterface public void diagClear() { LinkService.prefs(MainActivity.this).edit().remove("diag").apply(); }

        /** Share the freeze report (WhatsApp, mail, Claude…). */
        @JavascriptInterface public void diagShare() {
            final String t = diag();
            ui(new Runnable() { public void run() {
                Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "MyDS donma raporu").putExtra(Intent.EXTRA_TEXT, t);
                startActivity(Intent.createChooser(i, "Hata raporunu gönder"));
            } });
        }

        @JavascriptInterface public void allowMedia() {
            ui(new Runnable() { public void run() { startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); } });
        }
        @JavascriptInterface public String linkPrefs() {
            try { return new JSONObject().put("ip", LinkService.prefs(MainActivity.this).getString("ip", "")).put("code", LinkService.prefs(MainActivity.this).getString("code", "")).toString(); } catch (Exception e) { return "{}"; }
        }
        @JavascriptInterface public void saveLink(String ip, String code) {
            LinkService.prefs(MainActivity.this).edit().putString("ip", ip == null ? "" : ip.trim()).putString("code", code == null ? "" : code.trim()).apply();
        }
    }
}
