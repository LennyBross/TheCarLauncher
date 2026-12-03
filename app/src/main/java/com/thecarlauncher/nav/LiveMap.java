package com.thecarlauncher.nav;

import android.content.Context;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

import com.google.android.gms.maps.CameraUpdateFactory;
import com.google.android.gms.maps.GoogleMap;
import com.google.android.gms.maps.MapView;
import com.google.android.gms.maps.MapsInitializer;
import com.google.android.gms.maps.model.CameraPosition;
import com.google.android.gms.maps.model.LatLng;
import com.google.android.gms.maps.model.MapStyleOptions;
import com.thecarlauncher.util.DayNight;

/**
 * A live Google map (traffic always on) that follows the car: heading up, tilted, zoom by speed,
 * dark style at night. Used under the Modern theme's page. The owner forwards show / hide / destroy.
 */
public final class LiveMap implements LocationTracker.Listener {
    private final Context c;
    private MapView mv;
    private GoogleMap map;
    private boolean follow = true, resumed;
    private Boolean nightNow;
    /** Room the page's bars take (px): the car is kept in the free middle of the map. */
    private int padTop, padBottom;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        public void run() { applyNight(false); h.postDelayed(this, 5000); }
    };

    public LiveMap(Context c) {
        this.c = c;
        try {
            // the legacy renderer is far lighter on this unit's GPU than the "latest" one
            MapsInitializer.initialize(c.getApplicationContext(), MapsInitializer.Renderer.LEGACY, null);
            mv = new MapView(c);
            mv.onCreate(null);
            mv.getMapAsync(new com.google.android.gms.maps.OnMapReadyCallback() {
                public void onMapReady(GoogleMap g) { setup(g); }
            });
        } catch (Throwable t) {
            mv = null;
        }
    }

    public View view() { return mv; }

    private void setup(GoogleMap g) {
        map = g;
        g.setTrafficEnabled(true);
        g.setBuildingsEnabled(false);   // 3D buildings cost the slow GPU most
        g.setIndoorEnabled(false);
        g.getUiSettings().setMyLocationButtonEnabled(false);
        g.getUiSettings().setCompassEnabled(false);
        g.getUiSettings().setMapToolbarEnabled(false);
        g.getUiSettings().setZoomControlsEnabled(false);
        try { g.setMyLocationEnabled(true); } catch (SecurityException ignored) { }
        g.setPadding(0, padTop, 0, padBottom);
        g.setOnCameraMoveStartedListener(new GoogleMap.OnCameraMoveStartedListener() {
            public void onCameraMoveStarted(int reason) { if (reason == REASON_GESTURE) follow = false; }
        });
        applyNight(true);
        toCar(false);
    }

    /** Keep the car between the page's top and bottom bars. */
    public void setPadding(int top, int bottom) {
        padTop = top; padBottom = bottom;
        if (map != null) map.setPadding(0, top, 0, bottom);
    }

    public boolean following() { return follow; }

    public void recenter() { follow = true; toCar(true); }

    private void applyNight(boolean force) {
        if (map == null) return;
        boolean n = DayNight.isNight(c);
        if (!force && nightNow != null && nightNow == n) return;
        nightNow = n;
        try { map.setMapStyle(n ? new MapStyleOptions(NIGHT) : null); } catch (Throwable ignored) { }
    }

    private void toCar(boolean animate) {
        if (map == null) return;
        LocationTracker t = LocationTracker.get(c);
        Location l = t.location();
        if (l == null) return;
        float kmh = t.speedMps() * 3.6f;
        float zoom = kmh < 30 ? 17.2f : kmh < 70 ? 16.4f : kmh < 100 ? 15.6f : 15f;
        CameraPosition cp = new CameraPosition.Builder().target(new LatLng(l.getLatitude(), l.getLongitude()))
                .zoom(zoom).tilt(30f).bearing(kmh > 5 ? t.bearing() : map.getCameraPosition().bearing).build();
        // one jump per update instead of an animation: the map draws a single frame, not 40
        map.moveCamera(CameraUpdateFactory.newCameraPosition(cp));
    }

    private long camAt;
    private double camLat, camLon;
    private float camBear;

    /** Follow the car, but only move the camera when it changed enough (keeps the slow GPU free). */
    @Override
    public void onLocationUpdate(LocationTracker t) {
        if (!follow || map == null) return;
        Location l = t.location();
        if (l == null) return;
        long now = System.currentTimeMillis();
        float[] d = new float[1];
        Location.distanceBetween(camLat, camLon, l.getLatitude(), l.getLongitude(), d);
        float db = Math.abs(((t.bearing() - camBear) + 540) % 360 - 180);
        if (now - camAt < 1000 || (d[0] < 4 && db < 6)) return;
        camAt = now; camLat = l.getLatitude(); camLon = l.getLongitude(); camBear = t.bearing();
        toCar(true);
    }

    public void onShow() {
        if (mv != null && !resumed) { try { mv.onStart(); mv.onResume(); resumed = true; } catch (Throwable ignored) { } }
        LocationTracker t = LocationTracker.get(c);
        t.addListener(this);
        t.start();
        h.removeCallbacks(tick);
        h.post(tick);
        if (follow) toCar(false);
    }

    public void onHide() {
        LocationTracker.get(c).removeListener(this);
        h.removeCallbacks(tick);
        if (mv != null && resumed) { try { mv.onPause(); mv.onStop(); } catch (Throwable ignored) { } resumed = false; }
    }

    public void onDestroy() {
        onHide();
        if (mv != null) try { mv.onDestroy(); } catch (Throwable ignored) { }
    }

    /** Our own dark style: graphite land, muted labels; the traffic colours stay bright on top. */
    static final String NIGHT = "["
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
