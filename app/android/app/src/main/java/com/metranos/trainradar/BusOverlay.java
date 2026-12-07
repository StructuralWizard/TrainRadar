package com.metranos.trainradar;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Point;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import com.google.android.gms.maps.GoogleMap;
import com.google.android.gms.maps.Projection;
import com.google.android.gms.maps.model.CameraPosition;
import com.google.android.gms.maps.model.LatLng;
import java.util.HashMap;
import java.util.Map;

/**
 * The buses over Google's map (trial, docs/plan-google-map.md step 1): one
 * canvas for all of them instead of a marker each, so thousands move
 * without stalling the map. Positions come from MapMath's homography,
 * refreshed on every camera frame; a bus glides from its last position to
 * its new one when a fresh tile arrives.
 */
@SuppressLint("ViewConstructor")
final class BusOverlay extends View {
    private static final String TAG = "TrainRadarMap";
    private static final long GLIDE_MS = 1500;

    private final float density;
    private GoogleMap map;
    private MapMath.Buses buses = new MapMath.Buses(0);
    /** Where each bus starts its glide from (Web Mercator x, y). */
    private double[] fromX = new double[0];
    private double[] fromY = new double[0];
    private long glideStart = 0;
    private int[] palette = {0xffdc2626};
    /** Buses show from this MapLibre zoom unless their route is chosen. */
    private double busZoom = 12;
    private double labelZoom = 15;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path arrow = new Path();
    private final float[] pt = new float[2];
    /** Screen positions drawn last (for taps), NaN when off screen. */
    private float[] sx = new float[0];
    private float[] sy = new float[0];

    // Frame statistics while the camera moves (logcat, tag TrainRadarMap).
    private long statsFrom = 0;
    private int frames = 0;
    private long drawNanos = 0;
    private long drawMax = 0;
    private int drawn = 0;

    BusOverlay(Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setColor(Color.WHITE);
        stroke.setStrokeWidth(1.4f * density);
        text.setTextSize(11 * density);
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
        halo.set(text);
        halo.setStyle(Paint.Style.STROKE);
        halo.setStrokeWidth(3.2f * density);
        halo.setColor(Color.WHITE);
        setWillNotDraw(false);
        setClickable(false);
        setFocusable(false);
    }

    void setMap(GoogleMap map) {
        this.map = map;
        invalidate();
    }

    void setPalette(int[] palette) {
        this.palette = palette.length > 0 ? palette : this.palette;
    }

    void setZooms(double busZoom, double labelZoom) {
        this.busZoom = busZoom;
        this.labelZoom = labelZoom;
    }

    /** New positions: each bus seen before glides from where it is drawn now. */
    void setBuses(MapMath.Buses next) {
        long now = SystemClock.uptimeMillis();
        Map<String, Integer> was = new HashMap<>(buses.n * 2);
        for (int i = 0; i < buses.n; i++) was.put(buses.ids[i], i);
        double[] fx = new double[next.n];
        double[] fy = new double[next.n];
        double t = glideT(now);
        for (int i = 0; i < next.n; i++) {
            Integer j = was.get(next.ids[i]);
            if (j == null) {
                fx[i] = next.x[i];
                fy[i] = next.y[i];
            } else {
                fx[i] = fromX[j] + (buses.x[j] - fromX[j]) * t;
                fy[i] = fromY[j] + (buses.y[j] - fromY[j]) * t;
            }
        }
        buses = next;
        fromX = fx;
        fromY = fy;
        sx = new float[next.n];
        sy = new float[next.n];
        glideStart = now;
        postInvalidateOnAnimation();
    }

    private double glideT(long now) {
        if (glideStart == 0) return 1;
        double t = (now - glideStart) / (double) GLIDE_MS;
        if (t >= 1) return 1;
        return 1 - (1 - t) * (1 - t); // ease out
    }

    /** The bus nearest a screen point within `slop` px, or -1; a faint bus
     * (another route's while routes are chosen) only when no other is near. */
    int busAt(float x, float y, float slop) {
        int best = busAt(x, y, slop, false);
        return best >= 0 ? best : busAt(x, y, slop, true);
    }

    private int busAt(float x, float y, float slop, boolean faint) {
        int best = -1;
        float bestD = slop * slop;
        for (int i = 0; i < Math.min(buses.n, sx.length); i++) {
            if (Float.isNaN(sx[i]) || (buses.style[i] >= 100) != faint) continue;
            float dx = sx[i] - x, dy = sy[i] - y;
            float d = dx * dx + dy * dy;
            if (d <= bestD) {
                bestD = d;
                best = i;
            }
        }
        return best;
    }

    String busId(int i) {
        return buses.ids[i];
    }

    float busLon(int i) {
        return buses.lon[i];
    }

    float busLat(int i) {
        return buses.lat[i];
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (map == null || buses.n == 0) return;
        long t0 = System.nanoTime();
        CameraPosition cam = map.getCameraPosition();
        double zoom = cam.zoom - 1; // MapLibre's zoom (512 px tiles)
        double[] h = screenHomography(map.getProjection());
        if (h == null) return;
        long now = SystemClock.uptimeMillis();
        double g = glideT(now);
        float r = MapMath.busRadius(zoom) * density;
        boolean labels = zoom >= labelZoom;
        int w = getWidth(), ht = getHeight();
        float pad = 40 * density;
        int count = 0;
        // Faint buses first, so the chosen routes' sit on top.
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < buses.n; i++) {
                int style = buses.style[i];
                boolean dim = style >= 100;
                if (dim != (pass == 0)) continue;
                int colour = palette[Math.min(palette.length - 1, Math.max(0, style % 100))];
                boolean chosen = !dim && style % 100 > 0;
                sx[i] = Float.NaN;
                if (!chosen && zoom < busZoom) continue;
                double x = fromX[i] + (buses.x[i] - fromX[i]) * g;
                double y = fromY[i] + (buses.y[i] - fromY[i]) * g;
                if (!MapMath.apply(h, x, y, pt)) continue;
                if (pt[0] < -pad || pt[1] < -pad || pt[0] > w + pad || pt[1] > ht + pad) continue;
                sx[i] = pt[0];
                sy[i] = pt[1];
                int alpha = dim ? 77 : 255;
                fill.setColor(colour);
                fill.setAlpha(alpha);
                stroke.setAlpha(alpha);
                float b = buses.bearing[i];
                if (!dim && !Float.isNaN(b) && zoom >= busZoom) {
                    drawArrow(canvas, pt[0], pt[1], r, b - cam.bearing);
                }
                canvas.drawCircle(pt[0], pt[1], r, fill);
                canvas.drawCircle(pt[0], pt[1], r, stroke);
                if (labels && !dim && !buses.routes[i].isEmpty()) {
                    float ty = pt[1] - r - 4 * density;
                    canvas.drawText(buses.routes[i], pt[0], ty, halo);
                    text.setColor(colour);
                    canvas.drawText(buses.routes[i], pt[0], ty, text);
                }
                count++;
            }
        }
        drawn = count;
        if (g < 1) postInvalidateOnAnimation();
        stats(System.nanoTime() - t0);
    }

    private void drawArrow(Canvas canvas, float x, float y, float r, float deg) {
        canvas.save();
        canvas.rotate(deg, x, y);
        arrow.reset();
        float tip = r + 5 * density;
        float half = Math.max(2.5f * density, r * 0.6f);
        arrow.moveTo(x, y - tip);
        arrow.lineTo(x - half, y - r + density);
        arrow.lineTo(x + half, y - r + density);
        arrow.close();
        canvas.drawPath(arrow, fill);
        canvas.restore();
    }

    /**
     * Mercator → screen for the current camera, from four screen points
     * inside the view (away from the top edge, where a tilted map is
     * farthest) and where the map's projection says they are.
     */
    private double[] screenHomography(Projection p) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return null;
        int[][] s = {{w / 5, h / 3}, {w * 4 / 5, h / 3}, {w * 4 / 5, h * 5 / 6}, {w / 5, h * 5 / 6}};
        double[] x = new double[4], y = new double[4], u = new double[4], v = new double[4];
        for (int i = 0; i < 4; i++) {
            LatLng ll = p.fromScreenLocation(new Point(s[i][0], s[i][1]));
            if (ll == null) return null;
            x[i] = MapMath.mercX(ll.longitude);
            y[i] = MapMath.mercY(ll.latitude);
            u[i] = s[i][0];
            v[i] = s[i][1];
        }
        // Centred and scaled, so the system is well conditioned at street zoom.
        double cx = (x[0] + x[2]) / 2, cy = (y[0] + y[2]) / 2;
        double k = Math.max(Math.abs(x[1] - x[0]), Math.abs(y[2] - y[0]));
        if (k == 0) return null;
        double[] xs = new double[4], ys = new double[4];
        for (int i = 0; i < 4; i++) {
            xs[i] = (x[i] - cx) / k;
            ys[i] = (y[i] - cy) / k;
        }
        double[] hm = MapMath.homography(xs, ys, u, v);
        if (hm == null) return null;
        // Fold the centring into the matrix: H · T, T = [[1/k,0,-cx/k],[0,1/k,-cy/k],[0,0,1]].
        return new double[] {
            hm[0] / k, hm[1] / k, hm[2] - (hm[0] * cx + hm[1] * cy) / k,
            hm[3] / k, hm[4] / k, hm[5] - (hm[3] * cx + hm[4] * cy) / k,
            hm[6] / k, hm[7] / k, hm[8] - (hm[6] * cx + hm[7] * cy) / k,
        };
    }

    private void stats(long nanos) {
        long now = SystemClock.uptimeMillis();
        if (statsFrom == 0) statsFrom = now;
        frames++;
        drawNanos += nanos;
        drawMax = Math.max(drawMax, nanos);
        if (now - statsFrom >= 2000) {
            Log.i(TAG, String.format(java.util.Locale.ROOT,
                    "overlay %.1f fps, draw avg %.2f ms max %.2f ms, %d of %d buses drawn",
                    frames * 1000.0 / (now - statsFrom), drawNanos / 1e6 / frames, drawMax / 1e6, drawn, buses.n));
            statsFrom = now;
            frames = 0;
            drawNanos = 0;
            drawMax = 0;
        }
    }

    /** Called when the camera has stopped: the next frame starts a new count. */
    void cameraIdle() {
        statsFrom = 0;
        frames = 0;
        drawNanos = 0;
        drawMax = 0;
    }
}
