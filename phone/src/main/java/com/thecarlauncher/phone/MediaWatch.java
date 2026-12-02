package com.thecarlauncher.phone;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * What the phone plays, from Android's media sessions (any player: Spotify, YouTube Music, …).
 * Needs "notification access", which is how Android lets an app see the sessions.
 */
public class MediaWatch extends NotificationListenerService {
    private static volatile Context app;
    private static volatile int artSent;
    private static volatile boolean artForce;

    @Override
    public void onListenerConnected() {
        app = getApplicationContext();
    }

    public static boolean allowed(Context c) {
        String s = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
        return s != null && s.contains(c.getPackageName());
    }

    private static MediaController active() {
        Context c = app;
        if (c == null) return null;
        try {
            MediaSessionManager m = (MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE);
            List<MediaController> l = m.getActiveSessions(new ComponentName(c, MediaWatch.class));
            MediaController best = null;
            for (MediaController mc : l) {
                PlaybackState ps = mc.getPlaybackState();
                if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING) return mc;
                if (best == null) best = mc;
            }
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    /** {"t":"media",...} for MYDS, or null when nothing plays here. */
    public static JSONObject mediaJson() {
        MediaController mc = active();
        if (mc == null) return null;
        try {
            MediaMetadata md = mc.getMetadata();
            PlaybackState ps = mc.getPlaybackState();
            String title = md == null ? "" : String.valueOf(md.getString(MediaMetadata.METADATA_KEY_TITLE));
            if (title == null || title.equals("null")) title = "";
            String artist = md == null ? "" : md.getString(MediaMetadata.METADATA_KEY_ARTIST);
            String appName = mc.getPackageName();
            try { appName = String.valueOf(app.getPackageManager().getApplicationLabel(app.getPackageManager().getApplicationInfo(mc.getPackageName(), 0))); } catch (Exception ignored) { }
            long pos = ps == null ? 0 : ps.getPosition();
            if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING) pos += (long) ((android.os.SystemClock.elapsedRealtime() - ps.getLastPositionUpdateTime()) * ps.getPlaybackSpeed());
            return new JSONObject().put("t", "media").put("title", title).put("artist", artist == null ? "" : artist)
                    .put("app", appName).put("pkg", mc.getPackageName())
                    .put("playing", ps != null && ps.getState() == PlaybackState.STATE_PLAYING)
                    .put("pos", Math.max(0, pos)).put("dur", md == null ? 0 : md.getLong(MediaMetadata.METADATA_KEY_DURATION));
        } catch (Exception e) {
            return null;
        }
    }

    static void forceArt() { artForce = true; }

    /** The cover as a small JPEG, only when it changed (or after a new link). */
    public static JSONObject artJsonIfNew() {
        MediaController mc = active();
        if (mc == null || mc.getMetadata() == null) return null;
        Bitmap b = mc.getMetadata().getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (b == null) b = mc.getMetadata().getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (b == null) return null;
        int id = b.hashCode() ^ String.valueOf(mc.getMetadata().getString(MediaMetadata.METADATA_KEY_TITLE)).hashCode();
        if (id == artSent && !artForce) return null;
        artSent = id;
        artForce = false;
        try {
            Bitmap s = Bitmap.createScaledBitmap(b, 320, 320 * b.getHeight() / Math.max(1, b.getWidth()), true);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            s.compress(Bitmap.CompressFormat.JPEG, 80, bo);
            return new JSONObject().put("t", "art").put("jpg", Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP));
        } catch (Exception e) {
            return null;
        }
    }

    /** Media keys from the car: play / pause / toggle / next / prev. */
    public static void control(String a) {
        MediaController mc = active();
        if (mc == null || a == null) return;
        MediaController.TransportControls t = mc.getTransportControls();
        PlaybackState ps = mc.getPlaybackState();
        boolean playing = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
        switch (a) {
            // MYDS's play key is a toggle
            case "play": case "toggle": case "playpause": if (playing) t.pause(); else t.play(); break;
            case "pause": t.pause(); break;
            case "next": t.skipToNext(); break;
            case "prev": case "previous": t.skipToPrevious(); break;
        }
    }
}
