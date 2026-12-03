package com.thecarlauncher.screens;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.maps.CameraUpdateFactory;
import com.google.android.gms.maps.GoogleMap;
import com.google.android.gms.maps.MapView;
import com.google.android.gms.maps.MapsInitializer;
import com.google.android.gms.maps.model.CameraPosition;
import com.google.android.gms.maps.model.LatLng;
import com.google.android.gms.maps.model.MapStyleOptions;
import com.thecarlauncher.LauncherActivity;
import com.thecarlauncher.R;
import com.thecarlauncher.mib.Mib;
import com.thecarlauncher.nav.LocationTracker;
import com.thecarlauncher.util.DayNight;

/**
 * Live Google map with the traffic layer, following the car (heading up, tilted, zoom by speed).
 * Dark style at night. The next turn from Google Maps (on the unit or on the phone) floats on top.
 * The key comes from the build (CI secret MAPS_API_KEY); without a key or Google Play services
 * the screen is not offered and the offline map is used instead.
 */
public class LiveMapScreen extends Screen implements LocationTracker.Listener {
    private MapView mapView;
    private GoogleMap map;
    private boolean follow = true, traffic = true, created, resumed;
    private Boolean nightNow;
    private TextView followBtn, trafficBtn, turnDist, turnText, speedText;
    private View turnBox;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        public void run() {
            updateTurn();
            applyNight(false);
            h.postDelayed(this, 1000);
        }
    };

    public LiveMapScreen(LauncherActivity act) { super(act); }

    /** A key in the build and Google Play services on the unit. */
    public static boolean available(Context c) {
        try {
            ApplicationInfo ai = c.getPackageManager().getApplicationInfo(c.getPackageName(), PackageManager.GET_META_DATA);
            String k = ai.metaData == null ? null : ai.metaData.getString("com.google.android.geo.API_KEY");
            if (k == null || k.trim().length() < 20) return false;
            return GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(c) == ConnectionResult.SUCCESS;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override public String title() { return "Canlı harita"; }
    @Override public boolean hasOwnBack() { return true; }

    @Override
    protected View create(ViewGroup parent) {
        FrameLayout root = new FrameLayout(act);
        root.setBackgroundColor(0xFF1B1D21);
        try {
            MapsInitializer.initialize(act.getApplicationContext(), MapsInitializer.Renderer.LEGACY, null);
            mapView = new MapView(act);
            mapView.onCreate(null);
            created = true;
            root.addView(mapView, new FrameLayout.LayoutParams(-1, -1));
            mapView.getMapAsync(new com.google.android.gms.maps.OnMapReadyCallback() {
                public void onMapReady(GoogleMap g) { setup(g); }
            });
        } catch (Throwable t) {
            TextView e = Mib.text(act, "Harita açılamadı: " + t.getClass().getSimpleName(), 20, Mib.regular(act), Mib.WHITE);
            root.addView(e, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        }

        // ---- left column: back, follow, traffic, zoom
        LinearLayout side = new LinearLayout(act);
        side.setOrientation(LinearLayout.VERTICAL);
        int b = Mib.px(act, 64), m = Mib.px(act, 14);
        side.addView(iconKey(R.drawable.ui_ic_back, new View.OnClickListener() {
            public void onClick(View v) { act.show(LauncherActivity.MENU, true); }
        }), lp(b));
        followBtn = textKey("◎", new View.OnClickListener() {
            public void onClick(View v) { follow = !follow; paintKeys(); if (follow) moveToCar(true); }
        });
        side.addView(followBtn, lp(b));
        trafficBtn = textKey("TRF", new View.OnClickListener() {
            public void onClick(View v) { traffic = !traffic; if (map != null) map.setTrafficEnabled(traffic); paintKeys(); }
        });
        side.addView(trafficBtn, lp(b));
        side.addView(iconKey(R.drawable.ui_map_zoom_in, new View.OnClickListener() {
            public void onClick(View v) { if (map != null) map.animateCamera(CameraUpdateFactory.zoomIn()); }
        }), lp(b));
        side.addView(iconKey(R.drawable.ui_map_zoom_out, new View.OnClickListener() {
            public void onClick(View v) { if (map != null) map.animateCamera(CameraUpdateFactory.zoomOut()); }
        }), lp(b));
        side.addView(textKey("G", new View.OnClickListener() {
            public void onClick(View v) { openGoogleMaps(); }
        }), lp(b));
        FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.TOP);
        sl.setMargins(m, m, m, m);
        root.addView(side, sl);

        // ---- next turn (Google Maps on the unit or on the phone)
        LinearLayout tb = new LinearLayout(act);
        tb.setOrientation(LinearLayout.VERTICAL);
        tb.setPadding(Mib.px(act, 22), Mib.px(act, 14), Mib.px(act, 22), Mib.px(act, 14));
        tb.setBackground(round(0xE6121418, 18));
        turnDist = Mib.text(act, "", 34, Mib.bold(act), Mib.WHITE);
        turnText = Mib.text(act, "", 18, Mib.regular(act), Mib.GREY);
        tb.addView(turnDist);
        tb.addView(turnText);
        turnBox = tb;
        turnBox.setVisibility(View.GONE);
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(Mib.px(act, 420), -2, Gravity.END | Gravity.TOP);
        tl.setMargins(m, m, m, m);
        root.addView(turnBox, tl);

        // ---- speed
        speedText = Mib.text(act, "", 30, Mib.bold(act), Mib.WHITE);
        speedText.setGravity(Gravity.CENTER);
        speedText.setBackground(round(0xE6121418, 40));
        FrameLayout.LayoutParams spl = new FrameLayout.LayoutParams(Mib.px(act, 110), Mib.px(act, 80), Gravity.END | Gravity.BOTTOM);
        spl.setMargins(m, m, m, m);
        root.addView(speedText, spl);

        paintKeys();
        return root;
    }

    private void setup(GoogleMap g) {
        map = g;
        g.setTrafficEnabled(traffic);
        g.setBuildingsEnabled(true);
        g.getUiSettings().setMyLocationButtonEnabled(false);
        g.getUiSettings().setCompassEnabled(true);
        g.getUiSettings().setMapToolbarEnabled(false);
        g.getUiSettings().setZoomControlsEnabled(false);
        g.getUiSettings().setTiltGesturesEnabled(true);
        try { g.setMyLocationEnabled(true); } catch (SecurityException ignored) { }
        g.setOnCameraMoveStartedListener(new GoogleMap.OnCameraMoveStartedListener() {
            public void onCameraMoveStarted(int reason) {
                if (reason == REASON_GESTURE && follow) { follow = false; paintKeys(); }
            }
        });
        applyNight(true);
        moveToCar(false);
    }

    private void applyNight(boolean force) {
        if (map == null) return;
        boolean n = DayNight.isNight(act);
        if (!force && nightNow != null && nightNow == n) return;
        nightNow = n;
        try { map.setMapStyle(n ? new MapStyleOptions(NIGHT) : null); } catch (Throwable ignored) { }
    }

    private void moveToCar(boolean animate) {
        if (map == null) return;
        LocationTracker t = LocationTracker.get(act);
        Location l = t.location();
        if (l == null) return;
        float kmh = t.speedMps() * 3.6f;
        float zoom = kmh < 30 ? 17.2f : kmh < 70 ? 16.4f : kmh < 100 ? 15.6f : 15f;
        CameraPosition cp = new CameraPosition.Builder().target(new LatLng(l.getLatitude(), l.getLongitude()))
                .zoom(zoom).tilt(45f).bearing(kmh > 5 ? t.bearing() : map.getCameraPosition().bearing).build();
        if (animate) map.animateCamera(CameraUpdateFactory.newCameraPosition(cp), 900, null);
        else map.moveCamera(CameraUpdateFactory.newCameraPosition(cp));
    }

    @Override
    public void onLocationUpdate(LocationTracker t) {
        if (follow) moveToCar(true);
        speedText.setText(String.valueOf(Math.round(t.speed(act))));
    }

    private void updateTurn() {
        String d = "", x = "";
        if (com.thecarlauncher.util.PhoneLink.navActive()) {
            d = com.thecarlauncher.util.PhoneLink.navDist; x = com.thecarlauncher.util.PhoneLink.navText;
        } else if (System.currentTimeMillis() - com.thecarlauncher.media.MediaListenerService.navAt < 30000) {
            d = com.thecarlauncher.media.MediaListenerService.navDist; x = com.thecarlauncher.media.MediaListenerService.navText;
        }
        boolean on = d != null && !d.isEmpty();
        turnBox.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on) { turnDist.setText(d); turnText.setText(x); }
    }

    private void openGoogleMaps() {
        Intent i = act.getPackageManager().getLaunchIntentForPackage("com.google.android.apps.maps");
        if (i == null) return;
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { com.thecarlauncher.util.AutoReturn.markOwn(); } catch (Throwable ignored) { }
        try { act.startActivity(i); } catch (Throwable ignored) { }
    }

    // ---- lifecycle: the MapView must hear about it
    @Override
    public void onShow() {
        if (mapView != null && created) {
            try { mapView.onStart(); mapView.onResume(); resumed = true; } catch (Throwable ignored) { }
        }
        LocationTracker t = LocationTracker.get(act);
        t.addListener(this);
        t.start();
        h.removeCallbacks(tick);
        h.post(tick);
        if (follow) moveToCar(false);
    }

    @Override
    public void onHide() {
        LocationTracker.get(act).removeListener(this);
        h.removeCallbacks(tick);
        if (mapView != null && resumed) {
            try { mapView.onPause(); mapView.onStop(); } catch (Throwable ignored) { }
            resumed = false;
        }
    }

    @Override
    public void onDestroy() {
        onHide();
        if (mapView != null) try { mapView.onDestroy(); } catch (Throwable ignored) { }
    }

    @Override
    public boolean onBack() { act.show(LauncherActivity.MENU, true); return true; }

    // ---- small keys
    private void paintKeys() {
        followBtn.setTextColor(follow ? Mib.BLUE : Mib.GREY);
        trafficBtn.setTextColor(traffic ? Mib.BLUE : Mib.GREY);
    }

    private LinearLayout.LayoutParams lp(int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(b, b);
        p.bottomMargin = Mib.px(act, 10);
        return p;
    }

    private View iconKey(int res, View.OnClickListener l) {
        FrameLayout f = new FrameLayout(act);
        f.setBackground(round(0xE6121418, 16));
        int p = Mib.px(act, 16);
        f.addView(Mib.icon(act, res, Mib.WHITE), new FrameLayout.LayoutParams(-1, -1));
        f.setPadding(p, p, p, p);
        f.setOnClickListener(l);
        return f;
    }

    private TextView textKey(String s, View.OnClickListener l) {
        TextView t = Mib.text(act, s, 17, Mib.bold(act), Mib.WHITE);
        t.setGravity(Gravity.CENTER);
        t.setBackground(round(0xE6121418, 16));
        t.setOnClickListener(l);
        return t;
    }

    private GradientDrawable round(int color, float r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(Mib.px(act, r));
        return g;
    }

    /** Our own dark style: graphite land, muted labels; the traffic colours stay bright on top. */
    private static final String NIGHT = "["
            + "{\"elementType\":\"geometry\",\"stylers\":[{\"color\":\"#1d1f23\"}]},"
            + "{\"elementType\":\"labels.text.fill\",\"stylers\":[{\"color\":\"#8a8f98\"}]},"
            + "{\"elementType\":\"labels.text.stroke\",\"stylers\":[{\"color\":\"#1d1f23\"}]},"
            + "{\"featureType\":\"poi\",\"elementType\":\"geometry\",\"stylers\":[{\"color\":\"#23262b\"}]},"
            + "{\"featureType\":\"poi.park\",\"elementType\":\"geometry\",\"stylers\":[{\"color\":\"#1c2620\"}]},"
            + "{\"featureType\":\"road\",\"elementType\":\"geometry\",\"stylers\":[{\"color\":\"#2e3137\"}]},"
            + "{\"featureType\":\"road\",\"elementType\":\"geometry.stroke\",\"stylers\":[{\"color\":\"#17191c\"}]},"
            + "{\"featureType\":\"road.highway\",\"elementType\":\"geometry\",\"stylers\":[{\"color\":\"#3d4048\"}]},"
            + "{\"featureType\":\"road\",\"elementType\":\"labels.text.fill\",\"stylers\":[{\"color\":\"#a3a8b0\"}]},"
            + "{\"featureType\":\"transit\",\"elementType\":\"geometry\",\"stylers\":[{\"color\":\"#25282d\"}]},"
            + "{\"featureType\":\"water\",\"elementType\":\"geometry\",\"stylers\":[{\"color\":\"#0e1626\"}]},"
            + "{\"featureType\":\"water\",\"elementType\":\"labels.text.fill\",\"stylers\":[{\"color\":\"#4d5a70\"}]}"
            + "]";
}
