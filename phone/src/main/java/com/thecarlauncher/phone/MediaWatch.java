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

    // ---- navigation: Google Maps / Waze keep an ongoing card while guiding (title = distance,
    // text = road, sub text = arrival). The card goes to MYDS's turn panel on the car screen.
    private static volatile JSONObject nav;
    private static volatile long navSent;
    private static volatile String navArrow;

    @Override
    public void onNotificationPosted(android.service.notification.StatusBarNotification sbn) {
        try { navCard(sbn, false); } catch (Throwable ignored) { }
    }

    @Override
    public void onNotificationRemoved(android.service.notification.StatusBarNotification sbn) {
        try { navCard(sbn, true); } catch (Throwable ignored) { }
    }

    private void navCard(android.service.notification.StatusBarNotification sbn, boolean removed) throws Exception {
        String pk = sbn.getPackageName();
        if (!"com.google.android.apps.maps".equals(pk) && !"com.waze".equals(pk)) return;
        android.app.Notification n = sbn.getNotification();
        if ((n.flags & android.app.Notification.FLAG_ONGOING_EVENT) == 0) return;
        if (removed) {
            nav = null;
            LinkService.send(new JSONObject().put("t", "nav").put("end", true));
            return;
        }
        android.os.Bundle x = n.extras;
        CharSequence d = x.getCharSequence(android.app.Notification.EXTRA_TITLE), t = x.getCharSequence(android.app.Notification.EXTRA_TEXT),
                e = x.getCharSequence(android.app.Notification.EXTRA_SUB_TEXT);
        if (d == null && t == null) return;
        JSONObject o = new JSONObject().put("t", "nav").put("dist", d == null ? "" : d.toString())
                .put("text", t == null ? "" : t.toString()).put("eta", e == null ? "" : e.toString());
        String arrow = null;
        if (n.getLargeIcon() != null) {
            android.graphics.drawable.Drawable dr = n.getLargeIcon().loadDrawable(this);
            Bitmap b = Bitmap.createBitmap(Math.max(1, dr.getIntrinsicWidth()), Math.max(1, dr.getIntrinsicHeight()), Bitmap.Config.ARGB_8888);
            dr.setBounds(0, 0, b.getWidth(), b.getHeight());
            dr.draw(new android.graphics.Canvas(b));
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.PNG, 100, bo);
            arrow = Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
        }
        boolean newArrow = arrow != null && !arrow.equals(navArrow);
        if (newArrow) { navArrow = arrow; o.put("arrow", arrow); }
        nav = o;
        navSent = System.currentTimeMillis();
        LinkService.send(o);
    }

    /** The turn card again every few seconds (MYDS forgets it after 20 s of silence), arrow only when new. */
    static JSONObject navIfDue() {
        JSONObject o = nav;
        if (o == null || System.currentTimeMillis() - navSent < 5000) return null;
        navSent = System.currentTimeMillis();
        try {
            JSONObject c = new JSONObject(o.toString());
            c.remove("arrow");
            if (navArrowAgain && navArrow != null) c.put("arrow", navArrow);   // a new link: the car has no arrow yet
            navArrowAgain = false;
            return c;
        } catch (Exception e) { return null; }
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

    static void forceArt() { artForce = true; navSent = 0; navArrowAgain = true; }
    private static volatile boolean navArrowAgain;

    private static int coverId; private static String coverB64 = "";
    /** The phone's own cover for the phone page (cached, base64 JPEG, "" if none). */
    public static String coverNow() {
        try {
            MediaController mc = active();
            if (mc == null || mc.getMetadata() == null) return "";
            Bitmap b = mc.getMetadata().getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (b == null) b = mc.getMetadata().getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (b == null) return "";
            int id = b.hashCode();
            if (id != coverId) {
                Bitmap s = Bitmap.createScaledBitmap(b, 480, 480 * b.getHeight() / Math.max(1, b.getWidth()), true);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                s.compress(Bitmap.CompressFormat.JPEG, 85, bo);
                coverB64 = Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
                coverId = id;
            }
            return coverB64;
        } catch (Throwable e) {
            return "";
        }
    }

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
