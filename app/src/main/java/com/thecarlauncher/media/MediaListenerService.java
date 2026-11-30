package com.thecarlauncher.media;

import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * Notification access: lets us see other apps' media sessions (Spotify, YouTube Music,
 * Bluetooth audio, ...) and keeps the status-bar envelope in step with waiting notifications.
 */
public class MediaListenerService extends NotificationListenerService {
    private static MediaListenerService sInstance;
    private final Handler main = new Handler(Looper.getMainLooper());

    /** The connected listener, or null; used to dismiss a notification after opening it. */
    public static MediaListenerService get() { return sInstance; }

    @Override
    public void onListenerConnected() {
        sInstance = this;
        MediaHub.get(this).connectExternal();
        try {
            for (StatusBarNotification n : getActiveNotifications()) media(n);
        } catch (Exception ignored) {
        }
        publish();
    }

    @Override
    public void onListenerDisconnected() {
        sInstance = null;
    }

    /** Google Maps' turn card while it navigates on the unit (shown in our panel beside the map). */
    public static volatile String navDist = "", navText = "", navEta = "";
    public static volatile android.graphics.Bitmap navArrow;
    public static volatile int navId;
    public static volatile long navAt;

    private void maps(StatusBarNotification sbn, boolean removed) {
        String pk = sbn.getPackageName();
        // Google Maps and Waze both keep an ongoing card while guiding: title = distance / maneuver, text = road
        if (!"com.google.android.apps.maps".equals(pk) && !"com.waze".equals(pk)) return;
        android.app.Notification n = sbn.getNotification();
        if ((n.flags & android.app.Notification.FLAG_ONGOING_EVENT) == 0) return;
        if (removed) { navAt = 0; return; }
        android.os.Bundle x = n.extras;
        CharSequence d = x.getCharSequence(android.app.Notification.EXTRA_TITLE), t = x.getCharSequence(android.app.Notification.EXTRA_TEXT),
                e = x.getCharSequence(android.app.Notification.EXTRA_SUB_TEXT);
        if (d == null && t == null) return;
        navDist = d == null ? "" : d.toString();
        navText = t == null ? "" : t.toString();
        navEta = e == null ? "" : e.toString();
        try {
            if (android.os.Build.VERSION.SDK_INT >= 23 && n.getLargeIcon() != null) {
                android.graphics.drawable.Drawable dr = n.getLargeIcon().loadDrawable(this);
                android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(Math.max(1, dr.getIntrinsicWidth()), Math.max(1, dr.getIntrinsicHeight()), android.graphics.Bitmap.Config.ARGB_8888);
                dr.setBounds(0, 0, b.getWidth(), b.getHeight());
                dr.draw(new android.graphics.Canvas(b));
                navArrow = b;
                navId++;
            }
        } catch (Throwable ignored) {
        }
        navAt = System.currentTimeMillis();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try { maps(sbn, false); } catch (Throwable ignored) { }
        media(sbn);
        publish();
    }

    /** "Now playing" notifications: take their session token, or their text and picture. */
    private void media(StatusBarNotification sbn) {
        try {
            final String pkg = sbn.getPackageName();
            android.app.Notification n = sbn.getNotification();
            android.os.Bundle x = n.extras;
            final android.media.session.MediaSession.Token token =
                    x.getParcelable(android.app.Notification.EXTRA_MEDIA_SESSION);
            boolean transport = android.app.Notification.CATEGORY_TRANSPORT.equals(n.category) || token != null;
            CharSequence t = x.getCharSequence(android.app.Notification.EXTRA_TITLE);
            CharSequence s = x.getCharSequence(android.app.Notification.EXTRA_TEXT);
            if (s == null) s = x.getCharSequence(android.app.Notification.EXTRA_SUB_TEXT);
            android.graphics.Bitmap art = null;
            Object li = x.get(android.app.Notification.EXTRA_LARGE_ICON);
            if (li instanceof android.graphics.Bitmap) art = (android.graphics.Bitmap) li;
            else if (android.os.Build.VERSION.SDK_INT >= 23 && n.getLargeIcon() != null) {
                android.graphics.drawable.Drawable d = n.getLargeIcon().loadDrawable(this);
                if (d instanceof android.graphics.drawable.BitmapDrawable) art = ((android.graphics.drawable.BitmapDrawable) d).getBitmap();
            }
            final String title = t == null ? null : t.toString(), text = s == null ? null : s.toString();
            final android.graphics.Bitmap picture = art;
            final boolean isMedia = transport || String.valueOf(x.getString(android.app.Notification.EXTRA_TEMPLATE)).contains("MediaStyle");
            main.post(new Runnable() {
                @Override
                public void run() {
                    MediaHub hub = MediaHub.get(MediaListenerService.this);
                    if (token != null) hub.onMediaNotification(pkg, token);
                    if (isMedia || hub.bluetooth().looksLikeBluetooth(pkg)) hub.onPlayingNotification(pkg, title, text, picture);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        try { maps(sbn, true); } catch (Throwable ignored) { }
        publish();
    }

    private void publish() {
        StatusBarNotification[] all;
        try {
            all = getActiveNotifications();
        } catch (Exception e) {
            all = null;
        }
        final StatusBarNotification[] snapshot = all;
        main.post(new Runnable() {
            @Override
            public void run() {
                PhoneStatus.get(MediaListenerService.this).setNotifications(snapshot);
            }
        });
    }
}
