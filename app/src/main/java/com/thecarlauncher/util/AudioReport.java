package com.thecarlauncher.util;

import android.bluetooth.BluetoothAdapter;
import android.content.ComponentName;
import android.content.Context;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * "Music plays but there is no sound": everything that decides where sound goes, in one text —
 * volumes and mute, who plays (media sessions and audio players), who holds audio focus, the
 * Bluetooth state and the head unit's own audio-source properties. Read-only.
 */
public final class AudioReport {
    public static String build(Context c) {
        StringBuilder b = new StringBuilder();
        b.append("== SES RAPORU ").append(new SimpleDateFormat("dd.MM HH:mm:ss", Locale.US).format(new Date()));
        try { b.append("  MyDS ").append(c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName); } catch (Exception ignored) { }
        b.append('\n');
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        try {
            b.append("mod=").append(am.getMode()).append(" müzikÇalıyor=").append(am.isMusicActive())
                    .append(" a2dp=").append(am.isBluetoothA2dpOn())
                    .append(" müzikSes=").append(am.getStreamVolume(AudioManager.STREAM_MUSIC)).append('/').append(am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            if (Build.VERSION.SDK_INT >= 23) b.append(" sessiz=").append(am.isStreamMute(AudioManager.STREAM_MUSIC));
            b.append('\n');
        } catch (Throwable t) { b.append("ses: ").append(t).append('\n'); }
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                List<AudioPlaybackConfiguration> l = am.getActivePlaybackConfigurations();
                b.append("aktif oynatıcılar: ").append(l.size()).append('\n');
                for (AudioPlaybackConfiguration p : l) b.append("  ").append(p.getAudioAttributes()).append('\n');
            } catch (Throwable t) { b.append("oynatıcılar: ").append(t).append('\n'); }
        }
        try {
            MediaSessionManager m = (MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE);
            List<MediaController> l = m.getActiveSessions(new ComponentName(c, com.thecarlauncher.media.MediaListenerService.class));
            b.append("medya oturumları: ").append(l.size()).append('\n');
            for (MediaController mc : l) {
                PlaybackState ps = mc.getPlaybackState();
                MediaController.PlaybackInfo pi = mc.getPlaybackInfo();
                b.append("  ").append(mc.getPackageName()).append(" durum=").append(ps == null ? "-" : ps.getState())
                        .append(" tür=").append(pi == null ? "-" : pi.getPlaybackType() == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE ? "uzak" : "yerel")
                        .append(" ses=").append(pi == null ? "-" : pi.getCurrentVolume() + "/" + pi.getMaxVolume())
                        .append(" başlık=").append(mc.getMetadata() == null ? "-" : mc.getMetadata().getString(android.media.MediaMetadata.METADATA_KEY_TITLE)).append('\n');
            }
        } catch (Throwable t) { b.append("oturumlar: ").append(t).append('\n'); }
        try {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            b.append("bluetooth açık=").append(ba != null && ba.isEnabled());
            if (ba != null) b.append(" a2dpKaynak=").append(ba.getProfileConnectionState(2)).append(" a2dpAlıcı=").append(ba.getProfileConnectionState(11))
                    .append(" avrcp=").append(ba.getProfileConnectionState(12));
            b.append('\n');
        } catch (Throwable t) { b.append("bluetooth: ").append(t).append('\n'); }
        b.append("projeksiyon bağlı=").append(ZLinkWatch.connected()).append('\n');
        b.append("-- teyp ses özellikleri\n").append(sh("getprop | grep -i -E 'audio|tw\\.|source|channel|mute|bt|a2dp|media' | head -60"));
        b.append("-- ses odağı\n").append(sh("dumpsys audio 2>&1 | grep -A 14 -i 'focus stack' | head -30"));
        b.append("-- medya oturumu servisi\n").append(sh("dumpsys media_session 2>&1 | grep -i -E 'package=|state=|active=|Media button session' | head -30"));
        b.append("-- ön plandaki uygulama\n").append(sh("dumpsys activity activities 2>&1 | grep -i -E 'mResumedActivity|topResumedActivity' | head -3"));
        return b.toString();
    }

    private static String sh(String cmd) {
        StringBuilder o = new StringBuilder();
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            long until = System.currentTimeMillis() + 4000;
            while ((line = r.readLine()) != null && System.currentTimeMillis() < until) o.append("  ").append(line).append('\n');
            p.destroy();
        } catch (Throwable t) { o.append("  (").append(t.getMessage()).append(")\n"); }
        if (o.length() == 0) o.append("  (boş / izin yok)\n");
        return o.toString();
    }

    private AudioReport() { }
}
