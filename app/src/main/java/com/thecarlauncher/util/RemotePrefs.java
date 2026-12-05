package com.thecarlauncher.util;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The settings MYDS Telefon may change: a fixed list (key, kind, default, label, group). The phone
 * shows them as its Ayarlar page from this list; it sends "pref:key=value"; only listed keys are
 * written. Nothing here reaches the car — these are the launcher's own settings.
 */
public final class RemotePrefs {
    private RemotePrefs() {}

    // {key, kind (b = on/off, i = number, s = choice), default, label, group, extra (min,max or a|A;b|B)}
    static final String[][] ITEMS = {
        {NightDim.P_ON, "b", "false", "Gece karartma", "Ekran", ""},
        {NightDim.P_LEVEL, "i", "40", "Karartma oranı (%)", "Ekran", "10,80"},
        {Prefs.IMMERSIVE, "b", "false", "Tam ekran (Android çubuklarını gizle)", "Ekran", "restart"},
        {EdgePanel.P_ON, "b", "true", "Kenar paneli", "Ekran", ""},
        {Prefs.UNITS, "s", "kmh", "Hız birimi", "Sürüş", "kmh|km/s;mph|mph"},
        {"cruise_guess", "b", "true", "Hız sabitlemeyi hızdan tahmin et", "Sürüş", ""},
        {AutoReturn.P_ON, "b", "true", "Android Auto kapanınca ana ekrana dön", "Bağlantı", ""},
        {StartupConnect.P_BT_ON, "b", "false", "Açılışta Bluetooth'u aç", "Bağlantı", ""},
        {StartupConnect.P_BT_CONNECT, "b", "false", "Açılışta telefona bağlan", "Bağlantı", ""},
        {StartupConnect.P_WIFI_ON, "b", "false", "Açılışta Wi-Fi'yi aç", "Bağlantı", ""},
        {StartupConnect.P_PROJECTION, "b", "false", "Açılışta Android Auto uygulamasını başlat", "Bağlantı", ""},
        {Prefs.RESUME_MEDIA, "b", "false", "Açılışta müziğe devam et", "Medya", ""},
        {com.thecarlauncher.LauncherActivity.P_SONG_POP, "b", "true", "Yeni şarkıyı üst çubukta göster", "Medya", ""},
        {Prefs.ONLINE_COVER, "b", "true", "Kapak resmini internetten al", "Medya", ""},
        {com.thecarlauncher.media.MusicLibrary.P_VIDEOS, "b", "true", "Klipler (MP4 vb.)", "Medya", ""},
        {Prefs.BT_OPEN_APP, "b", "true", "BT müzik uygulamasını kısa süre aç", "Medya", ""},
        {Prefs.RADIO_INTERNAL, "b", "true", "MyDS'in kendi radyosu", "Radyo", ""},
        {Prefs.RADIO_LOC, "b", "false", "Sadece güçlü istasyonlar (LOC)", "Radyo", ""},
        {Prefs.RADIO_RDS, "b", "true", "RDS", "Radyo", ""},
        {com.thecarlauncher.radio.RadioLogos.P_ON, "b", "true", "İstasyon logoları", "Radyo", ""},
        {Prefs.NAV_HEADING_UP, "b", "false", "Harita gidiş yönüne dönsün", "Navigasyon", ""},
        {com.thecarlauncher.nav.Guidance.P_VOICE, "b", "true", "Sesli yol tarifi", "Navigasyon", ""},
        {com.thecarlauncher.nav.OfflineMaps.P_ON, "b", "true", "Çevrimdışı harita", "Navigasyon", ""},
    };

    /** The list with current values, for the phone. */
    public static JSONArray json(Context c) {
        JSONArray a = new JSONArray();
        for (String[] it : ITEMS) {
            try {
                JSONObject o = new JSONObject().put("k", it[0]).put("t", it[1]).put("l", it[3]).put("g", it[4]).put("x", it[5]);
                if ("b".equals(it[1])) o.put("v", Prefs.bool(c, it[0], Boolean.parseBoolean(it[2])));
                else if ("i".equals(it[1])) o.put("v", Prefs.integer(c, it[0], Integer.parseInt(it[2])));
                else o.put("v", Prefs.str(c, it[0], it[2]));
                a.put(o);
            } catch (Exception ignored) { }
        }
        return a;
    }

    /** "key=value" from the phone; true when the UI should restart for it. */
    public static boolean set(Context c, String kv) {
        int eq = kv.indexOf('=');
        if (eq < 1) return false;
        String k = kv.substring(0, eq), v = kv.substring(eq + 1);
        for (String[] it : ITEMS) {
            if (!it[0].equals(k)) continue;
            if ("b".equals(it[1])) Prefs.put(c, k, "1".equals(v) || "true".equals(v));
            else if ("i".equals(it[1])) {
                String[] mm = it[5].split(",");
                int n = Integer.parseInt(v.trim());
                if (mm.length == 2) n = Math.max(Integer.parseInt(mm[0]), Math.min(Integer.parseInt(mm[1]), n));
                Prefs.put(c, k, n);
            } else {
                boolean ok = false;
                for (String o : it[5].split(";")) if (o.split("\\|")[0].equals(v)) ok = true;
                if (ok) Prefs.put(c, k, v);
            }
            if (NightDim.P_ON.equals(k) || NightDim.P_LEVEL.equals(k)) try { NightDim.apply(c); } catch (Throwable ignored) { }
            return "restart".equals(it[5]);
        }
        return false;
    }
}
