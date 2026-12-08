package com.metranos.trainradar;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Point;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.FrameLayout;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.maps.CameraUpdateFactory;
import com.google.android.gms.maps.GoogleMap;
import com.google.android.gms.maps.GoogleMapOptions;
import com.google.android.gms.maps.MapView;
import com.google.android.gms.maps.MapsInitializer;
import com.google.android.gms.maps.model.CameraPosition;
import com.google.android.gms.maps.model.LatLng;
import com.google.android.gms.maps.model.MapStyleOptions;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Google's map under the page (trial, docs/plan-google-map.md step 1).
 *
 * A MapView sits behind the WebView, whose background is transparent where
 * the page leaves its map area clear (web/js/nativemap.js). Each touch
 * gesture is held until the page says whether it began on the map (the
 * element under the finger) or on the page's own controls, then goes whole
 * to one or the other. The camera is shared both ways: gestures move
 * Google's map and the page hears where it stopped; the page's own camera
 * moves (fly to a bus, my location) are animated here.
 *
 * Drawn here: the page's layers (Scene, SceneOverlay, SceneTiles), sent by
 * web/js/nativemap.js. The user's position comes from the page (the
 * WebView's own fix) and is only drawn: nothing about it leaves the phone.
 * Nothing from Google is used but the map's display.
 *
 * Without a Maps key in the build or without Google Play services,
 * available() says no and the page keeps its own map.
 */
@CapacitorPlugin(name = "NativeMap")
public class NativeMapPlugin extends Plugin {
    private static final String TAG = "TrainRadarMap";
    private static final String KEY_META = "com.google.android.geo.API_KEY";
    /** How long a gesture waits for the page's answer before the page gets it. */
    private static final long HIT_TIMEOUT_MS = 600;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout holder;
    private MapView mapView;
    private GoogleMap map;
    private SceneOverlay overlay;
    private SceneTiles tiles;
    private final SceneImages images = new SceneImages();
    private float density = 1;
    private boolean started = false;
    private boolean trackMoves = false;
    private boolean resumed = false;

    // Touch routing: one owner per gesture.
    private enum Owner { NONE, PENDING, MAP, PAGE }
    private Owner owner = Owner.NONE;
    private int hitSeq = 0;
    private final List<MotionEvent> held = new ArrayList<>();
    private long downAt = 0;
    private boolean replaying = false;
    private int hitWaits = 0;
    private long hitWaitTotal = 0;
    private long hitWaitMax = 0;
    private int hitTimeouts = 0;

    // Camera frames while moving (logcat).
    private long moveFrom = 0;
    private int moveFrames = 0;

    // ---- From the page -------------------------------------------------

    /** Whether Google's map can be shown: a key in the build and Play services. */
    @PluginMethod
    public void available(PluginCall call) {
        JSObject r = new JSObject();
        String why = "";
        if (!hasKey()) why = "no-key";
        else if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(getContext()) != ConnectionResult.SUCCESS) why = "no-play-services";
        r.put("available", why.isEmpty());
        r.put("reason", why);
        call.resolve(r);
    }

    private boolean hasKey() {
        try {
            ApplicationInfo ai = getContext().getPackageManager()
                    .getApplicationInfo(getContext().getPackageName(), PackageManager.GET_META_DATA);
            String key = ai.metaData == null ? null : ai.metaData.getString(KEY_META);
            return key != null && !key.trim().isEmpty();
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Put Google's map under the page, at the page's camera. */
    @PluginMethod
    public void show(PluginCall call) {
        JSObject cam = call.getData();
        ui.post(() -> {
            if (mapView == null) create(cam, call);
            else {
                applyCamera(cam, false);
                call.resolve();
            }
        });
    }

    /** The page moved its camera (duration in ms; 0 jumps). */
    @PluginMethod
    public void camera(PluginCall call) {
        JSObject cam = call.getData();
        ui.post(() -> {
            applyCamera(cam, true);
            call.resolve();
        });
    }

    /** "normal" or "satellite" (Google's, with labels). */
    @PluginMethod
    public void mapType(PluginCall call) {
        String type = call.getString("type", "normal");
        ui.post(() -> {
            if (map != null) map.setMapType("satellite".equals(type) ? GoogleMap.MAP_TYPE_HYBRID : GoogleMap.MAP_TYPE_NORMAL);
            call.resolve();
        });
    }

    /** While the page has popups open: the camera on every frame ("move"), so they follow. */
    @PluginMethod
    public void trackMoves(PluginCall call) {
        boolean on = Boolean.TRUE.equals(call.getBoolean("on", false));
        ui.post(() -> {
            trackMoves = on;
            call.resolve();
        });
    }

    /** The page's answer to a "hit" event: did the gesture start on the map? */
    @PluginMethod
    public void hitResult(PluginCall call) {
        int seq = call.getInt("seq", -1);
        boolean onMap = Boolean.TRUE.equals(call.getBoolean("map", false));
        ui.post(() -> decide(seq, onMap, false));
        call.resolve();
    }

    /** A layer of the page's (web/js/nativemap.js): drawn on the canvas or in tiles. */
    @PluginMethod
    public void layer(PluginCall call) {
        Scene.Layer l;
        try {
            l = Scene.parse(call.getData());
        } catch (RuntimeException e) {
            call.reject("bad layer");
            return;
        }
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "layer " + l.id + " " + l.kind + "/" + l.mode + " n=" + l.n + " z=" + l.z + " zoom " + l.minzoom + "-" + l.maxzoom + " styles=" + l.styles.length);
        ui.post(() -> {
            if (overlay != null) {
                if (l.mode.equals("tile") && tiles != null) {
                    overlay.put(l); // for taps; drawn by the tiles
                    tiles.put(l);
                } else {
                    if (tiles != null) tiles.remove(l.id);
                    overlay.put(l);
                }
            }
            call.resolve();
        });
    }

    /** A layer hidden or gone. */
    @PluginMethod
    public void removeLayer(PluginCall call) {
        String id = call.getString("id", "");
        ui.post(() -> {
            if (overlay != null) overlay.remove(id);
            if (tiles != null) tiles.remove(id);
            call.resolve();
        });
    }

    /** An icon of the page's (MapLibre's addImage), as PNG. */
    @PluginMethod
    public void image(PluginCall call) {
        String name = call.getString("name", "");
        String png = call.getString("png", "");
        boolean sdf = Boolean.TRUE.equals(call.getBoolean("sdf", false));
        double ratio = call.getDouble("ratio", 1.0);
        try {
            images.put(name, java.util.Base64.getDecoder().decode(png), sdf, (float) ratio);
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "image " + name + (sdf ? " sdf" : "") + " ratio " + ratio);
        } catch (IllegalArgumentException e) {
            call.reject("bad image");
            return;
        }
        ui.post(() -> {
            if (overlay != null) overlay.invalidate();
            call.resolve();
        });
    }

    // ---- The map -------------------------------------------------------

    private void create(JSObject cam, PluginCall call) {
        if (!hasKey()) {
            call.reject("no-key");
            return;
        }
        WebView web = bridge.getWebView();
        ViewGroup parent = (ViewGroup) web.getParent();
        density = getContext().getResources().getDisplayMetrics().density;
        MapsInitializer.initialize(getContext().getApplicationContext(), MapsInitializer.Renderer.LATEST, r -> Log.i(TAG, "renderer " + r));
        GoogleMapOptions opts = new GoogleMapOptions()
                .camera(cameraOf(cam, null))
                // As the present map: no rotation, so no compass to collide
                // with the search bar; tilt stays (two fingers up, down).
                .compassEnabled(false)
                .mapToolbarEnabled(false)
                .zoomControlsEnabled(false)
                .tiltGesturesEnabled(true)
                .rotateGesturesEnabled(false)
                .minZoomPreference((float) (cam.optDouble("minZoom", 4) + 1))
                .maxZoomPreference(21f);
        holder = new FrameLayout(getContext());
        // Google's labels are in the phone's language: the Maps SDK has no
        // per-map language (tried: a context and a default locale of the
        // app's own, docs/plan-google-map.md).
        mapView = new MapView(getContext(), opts);
        mapView.onCreate(null);
        overlay = new SceneOverlay(getContext(), images);
        holder.addView(mapView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        holder.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // Under the WebView, in its place.
        ViewGroup.LayoutParams lp = web.getLayoutParams();
        parent.addView(holder, 0, lp instanceof ViewGroup.MarginLayoutParams
                ? new ViewGroup.MarginLayoutParams((ViewGroup.MarginLayoutParams) lp)
                : new ViewGroup.LayoutParams(lp));
        web.setBackgroundColor(Color.TRANSPARENT);
        web.setOnTouchListener(this::onWebTouch);
        mapView.onStart();
        started = true;
        if (resumed || getActivity().hasWindowFocus()) {
            mapView.onResume();
            resumed = true;
        }
        mapView.getMapAsync(m -> {
            map = m;
            // Styled from JSON (res/raw/google_map_style.json), not a cloud
            // Map ID: dynamic map loads of the Maps SDK for Android stay free.
            // Google's business pins and bus-stop icons are left out: the
            // buses and their stops are ours.
            try {
                if (!m.setMapStyle(MapStyleOptions.loadRawResourceStyle(getContext(), R.raw.google_map_style))) Log.w(TAG, "map style not applied");
            } catch (android.content.res.Resources.NotFoundException e) {
                Log.w(TAG, "map style missing", e);
            }
            m.setBuildingsEnabled(true);
            m.setIndoorEnabled(false);
            m.getUiSettings().setMyLocationButtonEnabled(false);
            m.getUiSettings().setIndoorLevelPickerEnabled(false);
            applyPadding(cam);
            overlay.setMap(m);
            tiles = new SceneTiles(m);
            m.setOnCameraMoveStartedListener(reason -> {
                moveFrom = SystemClock.uptimeMillis();
                moveFrames = 0;
                JSObject e = new JSObject();
                e.put("gesture", reason == GoogleMap.OnCameraMoveStartedListener.REASON_GESTURE);
                notifyListeners("moveStart", e);
            });
            m.setOnCameraMoveListener(() -> {
                moveFrames++;
                overlay.invalidate();
                if (trackMoves) notifyListeners("move", cameraEvent());
            });
            m.setOnCameraIdleListener(this::cameraIdle);
            m.setOnMapClickListener(this::tapped);
            Log.i(TAG, "map ready");
            call.resolve();
        });
    }

    private void cameraIdle() {
        if (map == null) return;
        long ms = SystemClock.uptimeMillis() - moveFrom;
        if (moveFrom > 0 && ms > 300) {
            Log.i(TAG, String.format(java.util.Locale.ROOT, "camera moved %d ms, %.1f frames/s", ms, moveFrames * 1000.0 / ms));
        }
        moveFrom = 0;
        overlay.cameraIdle();
        if (tiles != null) tiles.zoomed(map.getCameraPosition().zoom);
        overlay.invalidate();
        notifyListeners("camera", cameraEvent());
    }

    /** The camera as the page's MapLibre map has it. */
    private JSObject cameraEvent() {
        CameraPosition c = map.getCameraPosition();
        LatLng centre = pageCentre();
        JSObject e = new JSObject();
        e.put("lng", centre.longitude);
        e.put("lat", centre.latitude);
        e.put("zoom", c.zoom - 1); // MapLibre's zoom
        e.put("bearing", c.bearing);
        e.put("pitch", c.tilt);
        return e;
    }

    private void tapped(LatLng at) {
        Point p = map.getProjection().toScreenLocation(at);
        JSObject e = new JSObject();
        e.put("lng", at.longitude);
        e.put("lat", at.latitude);
        // Where the page has it (CSS px), and what is drawn there.
        WebView web = bridge.getWebView();
        e.put("x", (p.x + holder.getX() - web.getX()) / density);
        e.put("y", (p.y + holder.getY() - web.getY()) / density);
        JSArray hits = new JSArray();
        for (SceneOverlay.Hit h : overlay.hits(p.x, p.y, 12 * density)) {
            JSObject o = new JSObject();
            o.put("l", h.layer);
            o.put("i", h.index);
            hits.put(o);
        }
        e.put("hits", hits);
        notifyListeners("tap", e);
    }

    private CameraPosition cameraOf(JSObject cam, CameraPosition now) {
        double lng = cam.optDouble("lng", now == null ? -3.7 : now.target.longitude);
        double lat = cam.optDouble("lat", now == null ? 40.4 : now.target.latitude);
        double zoom = cam.has("zoom") ? cam.optDouble("zoom") + 1 : (now == null ? 6 : now.zoom);
        double bearing = cam.optDouble("bearing", now == null ? 0 : now.bearing);
        double tilt = cam.optDouble("pitch", now == null ? 0 : now.tilt);
        return new CameraPosition(targetFor(new LatLng(lat, lng), zoom, bearing), (float) zoom, (float) Math.min(Math.max(tilt, 0), 67.5), (float) bearing);
    }

    private void applyCamera(JSObject cam, boolean animate) {
        if (map == null) return;
        applyPadding(cam);
        CameraPosition to = cameraOf(cam, map.getCameraPosition());
        int ms = cam.optInt("duration", 0);
        if (animate && ms > 0) map.animateCamera(CameraUpdateFactory.newCameraPosition(to), Math.min(ms, 2500), null);
        else map.moveCamera(CameraUpdateFactory.newCameraPosition(to));
    }

    /** The page's padding (its own, and where its map area starts), px. */
    private final int[] pagePad = new int[4];
    /** Room kept for the page's controls (Google's logo above them), px. */
    private final int[] uiPad = new int[4];

    private void applyPadding(JSObject cam) {
        JSONObject p = cam.optJSONObject("padding");
        if (p == null || map == null) return;
        pagePad[0] = px(p, "left");
        pagePad[1] = px(p, "top");
        pagePad[2] = px(p, "right");
        pagePad[3] = px(p, "bottom");
        map.setPadding(pagePad[0] + uiPad[0], pagePad[1] + uiPad[1], pagePad[2] + uiPad[2], pagePad[3] + uiPad[3]);
    }

    private int px(JSONObject p, String side) {
        return (int) Math.round(p.optDouble(side, 0) * density);
    }

    /**
     * Google's camera target for a centre the page wants: Google centres
     * its target in the padded area, which the room kept for the page's
     * controls moves away from the page's centre.
     */
    private LatLng targetFor(LatLng centre, double zoom, double bearing) {
        double dx = (uiPad[0] - uiPad[2]) / 2.0, dy = (uiPad[1] - uiPad[3]) / 2.0;
        if (dx == 0 && dy == 0) return centre;
        double world = 256 * density * Math.pow(2, zoom);
        double b = Math.toRadians(bearing);
        double mx = MapMath.mercX(centre.longitude) + (dx * Math.cos(b) - dy * Math.sin(b)) / world;
        double my = MapMath.mercY(centre.latitude) + (dx * Math.sin(b) + dy * Math.cos(b)) / world;
        return new LatLng(Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * my)))), mx * 360 - 180);
    }

    /** The centre of the page's map area, as Google's map shows it now. */
    private LatLng pageCentre() {
        if (uiPad[0] == 0 && uiPad[1] == 0 && uiPad[2] == 0 && uiPad[3] == 0) return map.getCameraPosition().target;
        int w = mapView.getWidth(), h = mapView.getHeight();
        Point c = new Point(pagePad[0] + (w - pagePad[0] - pagePad[2]) / 2, pagePad[1] + (h - pagePad[1] - pagePad[3]) / 2);
        LatLng at = map.getProjection().fromScreenLocation(c);
        return at == null ? map.getCameraPosition().target : at;
    }

    /** Room for the page's controls ({left, top, right, bottom}, CSS px):
     * Google's logo goes above the credits strip, and right of the map's
     * buttons in left-handed mode. The view stays where it is. */
    @PluginMethod
    public void ui(PluginCall call) {
        JSObject o = call.getData();
        ui.post(() -> {
            if (map != null) {
                LatLng keep = pageCentre();
                uiPad[0] = px(o, "left");
                uiPad[1] = px(o, "top");
                uiPad[2] = px(o, "right");
                uiPad[3] = px(o, "bottom");
                map.setPadding(pagePad[0] + uiPad[0], pagePad[1] + uiPad[1], pagePad[2] + uiPad[2], pagePad[3] + uiPad[3]);
                CameraPosition c = map.getCameraPosition();
                map.moveCamera(CameraUpdateFactory.newCameraPosition(new CameraPosition(targetFor(keep, c.zoom, c.bearing), c.zoom, c.tilt, c.bearing)));
            }
            call.resolve();
        });
    }

    // ---- Touches -------------------------------------------------------

    /**
     * Every touch on the WebView passes here first. A new gesture is held
     * and the page asked what is under the finger; then the whole gesture
     * goes to the map or to the page.
     */
    private boolean onWebTouch(View v, MotionEvent ev) {
        if (replaying || mapView == null) return false;
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            clearHeld();
            owner = Owner.PENDING;
            held.add(MotionEvent.obtain(ev));
            downAt = SystemClock.uptimeMillis();
            int seq = ++hitSeq;
            JSObject e = new JSObject();
            e.put("seq", seq);
            e.put("x", ev.getX() / density);
            e.put("y", ev.getY() / density);
            notifyListeners("hit", e);
            ui.postDelayed(() -> decide(seq, false, true), HIT_TIMEOUT_MS);
            return true;
        }
        switch (owner) {
            case PENDING:
                held.add(MotionEvent.obtain(ev));
                return true;
            case MAP:
                toMap(ev);
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) owner = Owner.NONE;
                return true;
            case PAGE:
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) owner = Owner.NONE;
                return false;
            default:
                return false;
        }
    }

    private void decide(int seq, boolean onMap, boolean timedOut) {
        if (seq != hitSeq || owner != Owner.PENDING) return;
        long waited = SystemClock.uptimeMillis() - downAt;
        if (timedOut) hitTimeouts++;
        hitWaits++;
        hitWaitTotal += waited;
        hitWaitMax = Math.max(hitWaitMax, waited);
        if (hitWaits % 20 == 0 || timedOut) {
            Log.i(TAG, String.format(java.util.Locale.ROOT, "gesture decided after avg %.0f ms, max %d ms, %d timeouts in %d gestures",
                    hitWaitTotal / (double) hitWaits, hitWaitMax, hitTimeouts, hitWaits));
        }
        owner = onMap ? Owner.MAP : Owner.PAGE;
        WebView web = bridge.getWebView();
        boolean ended = false;
        for (MotionEvent e : held) {
            int a = e.getActionMasked();
            if (onMap) toMap(e);
            else {
                replaying = true;
                try {
                    web.dispatchTouchEvent(e);
                } finally {
                    replaying = false;
                }
            }
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) ended = true;
        }
        clearHeld();
        if (ended) owner = Owner.NONE;
    }

    private void toMap(MotionEvent ev) {
        WebView web = bridge.getWebView();
        MotionEvent e = MotionEvent.obtain(ev);
        e.offsetLocation(web.getX() - holder.getX(), web.getY() - holder.getY());
        mapView.dispatchTouchEvent(e);
        e.recycle();
    }

    private void clearHeld() {
        for (MotionEvent e : held) e.recycle();
        held.clear();
    }

    // ---- Lifecycle -----------------------------------------------------

    @Override
    protected void handleOnStart() {
        if (mapView != null && !started) {
            mapView.onStart();
            started = true;
        }
    }

    @Override
    protected void handleOnResume() {
        resumed = true;
        if (mapView != null) mapView.onResume();
    }

    @Override
    protected void handleOnPause() {
        resumed = false;
        if (mapView != null) mapView.onPause();
    }

    @Override
    protected void handleOnStop() {
        if (mapView != null && started) {
            mapView.onStop();
            started = false;
        }
    }

    @Override
    protected void handleOnDestroy() {
        if (mapView != null) mapView.onDestroy();
        clearHeld();
    }


}
