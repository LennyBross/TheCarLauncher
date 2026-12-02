package com.thecarlauncher.media;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.MediaDescription;
import android.media.browse.MediaBrowser;
import android.media.session.MediaController;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Browses any music app that offers a media library (the same door Android Auto uses), for
 * example Metrolist or SimpMusic (YouTube Music), VLC, Poweramp. Apps that only let Google's
 * own clients in (Spotify, YouTube Music) answer with a refusal, and the page says so.
 * Read: list the root and folders; play: hand the item id back to the app.
 */
public final class MediaLibrary {
    public interface Result { void done(JSONObject o); }

    private static MediaLibrary I;
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, MediaBrowser> browsers = new HashMap<>();

    public static synchronized MediaLibrary get(Context c) {
        if (I == null) I = new MediaLibrary(c.getApplicationContext());
        return I;
    }

    private MediaLibrary(Context c) { app = c; }

    /** Installed apps with a media library: [{pkg, name}], ours left out. */
    public JSONArray apps() {
        JSONArray a = new JSONArray();
        try {
            PackageManager pm = app.getPackageManager();
            List<ResolveInfo> l = pm.queryIntentServices(new Intent("android.media.browse.MediaBrowserService"), 0);
            java.util.Set<String> seen = new java.util.HashSet<>();
            if (l != null) for (ResolveInfo r : l) {
                String p = r.serviceInfo.packageName;
                if (p.equals(app.getPackageName()) || p.startsWith("com.android.") || !seen.add(p)) continue;
                String n = String.valueOf(r.serviceInfo.applicationInfo.loadLabel(pm));
                a.put(new JSONObject().put("pkg", p).put("name", n));
            }
        } catch (Exception ignored) { }
        return a;
    }

    /** Lists one folder ("" = the app's root). Calls back on the main thread with {ok, items:[{id, t, s, play, browse}]}. */
    public void list(final String pkg, final String parent, final Result r) {
        withBrowser(pkg, new Result() {
            public void done(JSONObject st) {
                final MediaBrowser b = browsers.get(pkg);
                if (b == null || !st.optBoolean("ok")) { r.done(st); return; }
                final String id = parent == null || parent.isEmpty() ? b.getRoot() : parent;
                try {
                    b.subscribe(id, new MediaBrowser.SubscriptionCallback() {
                        @Override
                        public void onChildrenLoaded(String pid, List<MediaBrowser.MediaItem> kids) {
                            try { b.unsubscribe(pid); } catch (Exception ignored) { }
                            JSONObject o = new JSONObject();
                            try {
                                JSONArray a = new JSONArray();
                                for (MediaBrowser.MediaItem it : kids) {
                                    MediaDescription d = it.getDescription();
                                    a.put(new JSONObject().put("id", it.getMediaId())
                                            .put("t", d.getTitle() == null ? "" : d.getTitle().toString())
                                            .put("s", d.getSubtitle() == null ? "" : d.getSubtitle().toString())
                                            .put("play", it.isPlayable()).put("browse", it.isBrowsable()));
                                }
                                o.put("ok", true).put("items", a);
                            } catch (Exception ignored) { }
                            r.done(o);
                        }

                        @Override
                        public void onError(String pid) {
                            try { r.done(new JSONObject().put("ok", false).put("why", "Bu klasör açılamadı")); } catch (Exception ignored) { }
                        }
                    });
                } catch (Exception e) {
                    try { r.done(new JSONObject().put("ok", false).put("why", "Bu klasör açılamadı")); } catch (Exception ignored) { }
                }
            }
        });
    }

    /** Asks the app to play an item from its library. */
    public void play(final String pkg, final String id) {
        withBrowser(pkg, new Result() {
            public void done(JSONObject st) {
                MediaBrowser b = browsers.get(pkg);
                if (b == null || !st.optBoolean("ok")) return;
                try { new MediaController(app, b.getSessionToken()).getTransportControls().playFromMediaId(id, null); } catch (Exception ignored) { }
            }
        });
    }

    private void withBrowser(final String pkg, final Result r) {
        main.post(new Runnable() {
            public void run() {
                MediaBrowser b = browsers.get(pkg);
                if (b != null && b.isConnected()) { ok(r); return; }
                List<ResolveInfo> l = app.getPackageManager().queryIntentServices(new Intent("android.media.browse.MediaBrowserService").setPackage(pkg), 0);
                if (l == null || l.isEmpty()) { fail(r, "Bu uygulamanın kitaplığı yok"); return; }
                final MediaBrowser[] h = new MediaBrowser[1];
                h[0] = new MediaBrowser(app, new ComponentName(pkg, l.get(0).serviceInfo.name), new MediaBrowser.ConnectionCallback() {
                    @Override public void onConnected() { browsers.put(pkg, h[0]); ok(r); }
                    @Override public void onConnectionFailed() { browsers.remove(pkg); fail(r, "Uygulama kitaplığını açmadı (sadece Google'ın kendi araçlarına izin veriyor olabilir)"); }
                    @Override public void onConnectionSuspended() { browsers.remove(pkg); }
                }, null);
                try { h[0].connect(); } catch (Exception e) { fail(r, "Bağlanılamadı"); }
            }
        });
    }

    private static void ok(Result r) { try { r.done(new JSONObject().put("ok", true)); } catch (Exception ignored) { } }
    private static void fail(Result r, String why) { try { r.done(new JSONObject().put("ok", false).put("why", why)); } catch (Exception ignored) { } }
}
