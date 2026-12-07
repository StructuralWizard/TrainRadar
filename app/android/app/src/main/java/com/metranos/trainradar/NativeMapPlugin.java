package com.metranos.trainradar;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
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
import com.google.android.gms.maps.model.BitmapDescriptorFactory;
import com.google.android.gms.maps.model.CameraPosition;
import com.google.android.gms.maps.model.Circle;
import com.google.android.gms.maps.model.CircleOptions;
import com.google.android.gms.maps.model.JointType;
import com.google.android.gms.maps.model.LatLng;
import com.google.android.gms.maps.model.MapStyleOptions;
import com.google.android.gms.maps.model.Marker;
import com.google.android.gms.maps.model.MarkerOptions;
import com.google.android.gms.maps.model.Polyline;
import com.google.android.gms.maps.model.PolylineOptions;
import com.google.android.gms.maps.model.RoundCap;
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
 * Drawn here: the buses (BusOverlay), chosen routes' lines and the user's
 * position, which comes from the page (the WebView's own fix) and is only
 * drawn: nothing about it leaves the phone. Nothing from Google is used but
 * the map's display.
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
    private BusOverlay overlay;
    private float density = 1;
    private boolean started = false;
    private boolean resumed = false;

    private final List<Polyline> lines = new ArrayList<>();
    private Circle accuracy;
    private Marker dot;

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

    /** The page's answer to a "hit" event: did the gesture start on the map? */
    @PluginMethod
    public void hitResult(PluginCall call) {
        int seq = call.getInt("seq", -1);
        boolean onMap = Boolean.TRUE.equals(call.getBoolean("map", false));
        ui.post(() -> decide(seq, onMap, false));
        call.resolve();
    }

    /** The buses (web/js/nativemap.js busesPayload). */
    @PluginMethod
    public void buses(PluginCall call) {
        String ids = call.getString("ids", "");
        String routes = call.getString("routes", "");
        String data = call.getString("data", "");
        JSArray pal = call.getArray("palette", new JSArray());
        double busZoom = call.getDouble("busZoom", 12.0);
        double labelZoom = call.getDouble("labelZoom", 15.0);
        // Decoded off the UI thread: thousands of buses.
        MapMath.Buses b;
        try {
            b = MapMath.Buses.parse(ids, routes, data);
        } catch (IllegalArgumentException e) {
            call.reject("bad buses");
            return;
        }
        int[] palette = colours(pal);
        MapMath.Buses parsed = b;
        ui.post(() -> {
            if (overlay != null) {
                overlay.setPalette(palette);
                overlay.setZooms(busZoom, labelZoom);
                overlay.setBuses(parsed);
            }
            call.resolve();
        });
    }

    /** Chosen routes' lines: [{color, data}] with data as in MapMath.points. */
    @PluginMethod
    public void lines(PluginCall call) {
        JSArray list = call.getArray("lines", new JSArray());
        List<float[]> pts = new ArrayList<>();
        List<Integer> cols = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o == null) continue;
            pts.add(MapMath.points(o.optString("data", "")));
            cols.add(colour(o.optString("color", "#1d4ed8")));
        }
        ui.post(() -> {
            for (Polyline p : lines) p.remove();
            lines.clear();
            if (map != null) {
                for (int i = 0; i < pts.size(); i++) {
                    float[] f = pts.get(i);
                    List<LatLng> ll = new ArrayList<>(f.length / 2);
                    for (int k = 0; k + 1 < f.length; k += 2) ll.add(new LatLng(f[k + 1], f[k]));
                    if (ll.size() < 2) continue;
                    int c = cols.get(i);
                    lines.add(map.addPolyline(new PolylineOptions().addAll(ll)
                            .color(Color.argb(217, Color.red(c), Color.green(c), Color.blue(c)))
                            .width(4.5f * density).jointType(JointType.ROUND)
                            .startCap(new RoundCap()).endCap(new RoundCap()).zIndex(1)));
                }
            }
            call.resolve();
        });
    }

    /** The user's position as the page has it ({} clears). Drawn only. */
    @PluginMethod
    public void position(PluginCall call) {
        Double lng = call.getDouble("lng");
        Double lat = call.getDouble("lat");
        double acc = call.getDouble("accuracy", 0.0);
        ui.post(() -> {
            if (map == null) {
                call.resolve();
                return;
            }
            if (lng == null || lat == null) {
                if (accuracy != null) accuracy.remove();
                if (dot != null) dot.remove();
                accuracy = null;
                dot = null;
            } else {
                LatLng at = new LatLng(lat, lng);
                double radius = Math.min(Math.max(acc, 0), 5000);
                if (accuracy == null) {
                    accuracy = map.addCircle(new CircleOptions().center(at).radius(radius)
                            .fillColor(0x1f2563eb).strokeColor(0xff2563eb).strokeWidth(density).zIndex(2));
                    dot = map.addMarker(new MarkerOptions().position(at).anchor(0.5f, 0.5f).flat(false)
                            .icon(BitmapDescriptorFactory.fromBitmap(dotBitmap())).zIndex(3));
                } else {
                    accuracy.setCenter(at);
                    accuracy.setRadius(radius);
                    dot.setPosition(at);
                }
            }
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
                .compassEnabled(true)
                .mapToolbarEnabled(false)
                .zoomControlsEnabled(false)
                .tiltGesturesEnabled(true)
                .rotateGesturesEnabled(true)
                .minZoomPreference((float) (cam.optDouble("minZoom", 4) + 1))
                .maxZoomPreference(21f);
        holder = new FrameLayout(getContext());
        mapView = new MapView(getContext(), opts);
        overlay = new BusOverlay(getContext());
        holder.addView(mapView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        holder.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // Under the WebView, in its place.
        ViewGroup.LayoutParams lp = web.getLayoutParams();
        parent.addView(holder, 0, lp instanceof ViewGroup.MarginLayoutParams
                ? new ViewGroup.MarginLayoutParams((ViewGroup.MarginLayoutParams) lp)
                : new ViewGroup.LayoutParams(lp));
        web.setBackgroundColor(Color.TRANSPARENT);
        web.setOnTouchListener(this::onWebTouch);
        mapView.onCreate(null);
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
            m.setOnCameraMoveStartedListener(reason -> {
                moveFrom = SystemClock.uptimeMillis();
                moveFrames = 0;
                if (reason == GoogleMap.OnCameraMoveStartedListener.REASON_GESTURE) {
                    JSObject e = new JSObject();
                    e.put("gesture", true);
                    notifyListeners("moveStart", e);
                }
            });
            m.setOnCameraMoveListener(() -> {
                moveFrames++;
                overlay.invalidate();
            });
            m.setOnCameraIdleListener(this::cameraIdle);
            m.setOnMapClickListener(this::tapped);
            m.setOnMarkerClickListener(mk -> true); // the position dot: nothing to open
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
        overlay.invalidate();
        CameraPosition c = map.getCameraPosition();
        JSObject e = new JSObject();
        e.put("lng", c.target.longitude);
        e.put("lat", c.target.latitude);
        e.put("zoom", c.zoom - 1); // MapLibre's zoom
        e.put("bearing", c.bearing);
        e.put("pitch", c.tilt);
        notifyListeners("camera", e);
    }

    private void tapped(LatLng at) {
        Point p = map.getProjection().toScreenLocation(at);
        JSObject e = new JSObject();
        e.put("lng", at.longitude);
        e.put("lat", at.latitude);
        int i = overlay.busAt(p.x, p.y, 22 * density);
        if (i >= 0) {
            e.put("bus", overlay.busId(i));
            e.put("busLng", overlay.busLon(i));
            e.put("busLat", overlay.busLat(i));
        }
        notifyListeners("tap", e);
    }

    private CameraPosition cameraOf(JSObject cam, CameraPosition now) {
        double lng = cam.optDouble("lng", now == null ? -3.7 : now.target.longitude);
        double lat = cam.optDouble("lat", now == null ? 40.4 : now.target.latitude);
        double zoom = cam.has("zoom") ? cam.optDouble("zoom") + 1 : (now == null ? 6 : now.zoom);
        double bearing = cam.optDouble("bearing", now == null ? 0 : now.bearing);
        double tilt = cam.optDouble("pitch", now == null ? 0 : now.tilt);
        return new CameraPosition(new LatLng(lat, lng), (float) zoom, (float) Math.min(Math.max(tilt, 0), 67.5), (float) bearing);
    }

    private void applyCamera(JSObject cam, boolean animate) {
        if (map == null) return;
        applyPadding(cam);
        CameraPosition to = cameraOf(cam, map.getCameraPosition());
        int ms = cam.optInt("duration", 0);
        if (animate && ms > 0) map.animateCamera(CameraUpdateFactory.newCameraPosition(to), Math.min(ms, 2500), null);
        else map.moveCamera(CameraUpdateFactory.newCameraPosition(to));
    }

    private void applyPadding(JSObject cam) {
        JSONObject p = cam.optJSONObject("padding");
        if (p == null || map == null) return;
        map.setPadding(px(p, "left"), px(p, "top"), px(p, "right"), px(p, "bottom"));
    }

    private int px(JSONObject p, String side) {
        return (int) Math.round(p.optDouble(side, 0) * density);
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

    // ---- Small helpers -------------------------------------------------

    private static int[] colours(JSArray list) {
        int[] out = new int[list.length()];
        for (int i = 0; i < out.length; i++) {
            try {
                out[i] = colour(list.getString(i));
            } catch (JSONException e) {
                out[i] = 0xffdc2626;
            }
        }
        return out;
    }

    private static int colour(String css) {
        try {
            return Color.parseColor(css);
        } catch (IllegalArgumentException e) {
            return 0xff1d4ed8;
        }
    }

    /** The position dot as the page draws it: blue, white ring. */
    private Bitmap dotBitmap() {
        int r = Math.round(7 * density), ring = Math.round(2.5f * density);
        int size = 2 * (r + ring) + 2;
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        c.drawCircle(size / 2f, size / 2f, r + ring, p);
        p.setColor(0xff2563eb);
        c.drawCircle(size / 2f, size / 2f, r, p);
        return b;
    }
}
