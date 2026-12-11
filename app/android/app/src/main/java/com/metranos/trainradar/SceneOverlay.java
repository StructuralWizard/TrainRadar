package com.metranos.trainradar;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Point;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.Log;
import android.util.LruCache;
import android.view.View;
import com.google.android.gms.maps.GoogleMap;
import com.google.android.gms.maps.model.LatLng;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The page's layers drawn over Google's map (docs/plan-google-map.md, step
 * 2): points, icons and labels (trains, buses, stations, the selection),
 * and lines and polygons small enough to draw every frame. Big line layers
 * go to tile overlays instead (SceneTiles); this view still answers taps
 * on them.
 *
 * Positions come from a homography of the map's projection (MapMath),
 * refreshed every camera frame; points glide from where they were drawn
 * to their new place when a layer is sent again (trains 4 times a second,
 * buses every 15 s).
 */
@SuppressLint("ViewConstructor")
public final class SceneOverlay extends View {
    private static final String TAG = "TrainRadarMap";

    private final float density;
    private final SceneImages images;
    /** The map under this canvas: Google's, or the app's own (OsmMapView). */
    private SceneCamera map;
    /** Every layer by id; the canvas-mode ones in z order. */
    private final Map<String, Scene.Layer> all = new HashMap<>();
    private List<Scene.Layer> canvasLayers = new ArrayList<>();
    /** Screen positions drawn last per points layer: x, y, hit radius. */
    private final Map<String, float[]> screen = new HashMap<>();
    /** Drawing order of each points layer (by sort key). */
    private final Map<String, int[]> orderOf = new HashMap<>();
    /** What of each symbol shows this frame. */
    private final Map<String, byte[]> shows = new HashMap<>();

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path path = new Path();
    private final float[] pt = new float[2];
    private final RectF rect = new RectF();
    private final RectF rect2 = new RectF();
    private final Collisions placed = new Collisions();
    private final LruCache<String, TextBox> boxes = new LruCache<>(2000);
    private double[] h; // Mercator → screen, this frame

    // Frame statistics while the camera moves (logcat).
    private long statsFrom = 0;
    private int frames = 0;
    private long drawNanos = 0, drawMax = 0;
    private int drawn = 0;

    SceneOverlay(Context context, SceneImages images) {
        super(context);
        this.images = images;
        density = context.getResources().getDisplayMetrics().density;
        stroke.setStyle(Paint.Style.STROKE);
        text.setTextAlign(Paint.Align.LEFT);
        halo.setStyle(Paint.Style.STROKE);
        halo.setStrokeJoin(Paint.Join.ROUND);
        setWillNotDraw(false);
        setClickable(false);
        setFocusable(false);
    }

    void setMap(GoogleMap map) {
        setCamera(new SceneCamera() {
            @Override
            public double googleZoom() {
                return map.getCameraPosition().zoom;
            }

            @Override
            public float bearing() {
                return map.getCameraPosition().bearing;
            }

            @Override
            public double[] at(int x, int y) {
                LatLng ll = map.getProjection().fromScreenLocation(new Point(x, y));
                return ll == null ? null : new double[] {ll.latitude, ll.longitude};
            }
        });
    }

    /** Any map that says its zoom and where a screen point is. */
    void setCamera(SceneCamera camera) {
        this.map = camera;
        invalidate();
    }

    /** A layer, new or sent again (UI thread). */
    void put(Scene.Layer l) {
        long now = SystemClock.uptimeMillis();
        Scene.Layer prev = all.get(l.id);
        if (l.kind.equals("points")) {
            double t = prev == null ? 1 : glideT(prev, now);
            l.gx = new double[l.n];
            l.gy = new double[l.n];
            Scene.glideFrom(l, prev, t, l.gx, l.gy);
            l.glideMs = prev == null ? 0 : Math.min(1500, Math.max(0, now - prev.at));
            Integer[] idx = new Integer[l.n];
            for (int i = 0; i < l.n; i++) idx[i] = i;
            final float[] sort = l.sort;
            Arrays.sort(idx, Comparator.comparingDouble(i -> sort[i]));
            int[] order = new int[l.n];
            for (int i = 0; i < l.n; i++) order[i] = idx[i];
            orderOf.put(l.id, order);
        }
        l.at = now;
        all.put(l.id, l);
        rebuild();
    }

    void remove(String id) {
        all.remove(id);
        screen.remove(id);
        shows.remove(id);
        orderOf.remove(id);
        rebuild();
    }

    Scene.Layer get(String id) {
        return all.get(id);
    }

    private void rebuild() {
        List<Scene.Layer> c = new ArrayList<>();
        for (Scene.Layer l : all.values()) if (l.mode.equals("canvas")) c.add(l);
        c.sort(Comparator.comparingInt(l -> l.z));
        canvasLayers = c;
        postInvalidateOnAnimation();
    }

    private static double glideT(Scene.Layer l, long now) {
        if (l.glideMs <= 0) return 1;
        double t = (now - l.at) / (double) l.glideMs;
        return t >= 1 ? 1 : t;
    }

    // ---- Drawing -------------------------------------------------------

    @Override
    protected void onDraw(Canvas canvas) {
        if (map == null || canvasLayers.isEmpty()) return;
        long t0 = System.nanoTime();
        double zoom = map.googleZoom() - 1; // MapLibre's zoom
        h = screenHomography(map);
        if (h == null) return;
        long now = SystemClock.uptimeMillis();
        boolean animating = false;
        placed.clear(getWidth(), getHeight());
        drawn = 0;
        // Placing: the top layer first, as MapLibre does (labels over trains
        // keep their room); drawing: bottom first.
        List<Scene.Layer> ls = canvasLayers;
        for (int k = ls.size() - 1; k >= 0; k--) {
            Scene.Layer l = ls.get(k);
            if (!l.kind.equals("points")) continue;
            if (!l.visibleAt(zoom)) {
                screen.remove(l.id);
                continue;
            }
            animating |= placePoints(l, zoom, map.bearing(), now, true);
        }
        for (Scene.Layer l : ls) {
            if (!l.visibleAt(zoom)) continue;
            switch (l.kind) {
                case "points":
                    drawPoints(canvas, l, zoom, map.bearing());
                    break;
                case "lines":
                    drawLines(canvas, l, zoom);
                    break;
                case "fills":
                    drawFills(canvas, l, zoom);
                    break;
                default:
                    break;
            }
        }
        if (animating) postInvalidateOnAnimation();
        stats(System.nanoTime() - t0);
    }

    /** Where each point of a layer is this frame (x, y, hit radius; NaN off
     * screen), and what of each symbol shows (bit 1 icon, bit 2 text). */
    private boolean placePoints(Scene.Layer l, double zoom, float bearing, long now, boolean symbols) {
        double g = glideT(l, now);
        float[] sc = screen.get(l.id);
        if (sc == null || sc.length != l.n * 3) {
            sc = new float[l.n * 3];
            screen.put(l.id, sc);
        }
        byte[] show = shows.get(l.id);
        if (show == null || show.length != l.n) {
            show = new byte[l.n];
            shows.put(l.id, show);
        }
        Arrays.fill(sc, Float.NaN);
        Arrays.fill(show, (byte) 0);
        int[] order = orderOf.get(l.id);
        int w = getWidth(), ht = getHeight();
        float pad = 64 * density;
        for (int k = 0; k < l.n; k++) {
            int i = order == null ? k : order[k];
            double x = l.gx[i] + (l.x[i] - l.gx[i]) * g;
            double y = l.gy[i] + (l.y[i] - l.gy[i]) * g;
            if (!MapMath.apply(h, x, y, pt)) continue;
            float px = pt[0], py = pt[1];
            if (px < -pad || py < -pad || px > w + pad || py > ht + pad) continue;
            Scene.Style s = l.styles[l.style[i]];
            float hit;
            if (s.t.equals("c")) {
                hit = s.r.at(zoom) * density + s.sw.at(zoom) * density;
                show[i] = 1;
            } else {
                if (!symbols) continue;
                symbol(l, i, s, zoom, bearing, px, py, l.rot[i], l.texts.length > i ? l.texts[i] : "");
                // As MapLibre places symbols: a part that collides hides the
                // whole symbol unless that part is optional, which then hides alone.
                boolean iconOk = sym.bm == null || s.iallow || !placed.hits(sym.iconRect);
                boolean textOk = sym.box == null || s.tallow || !placed.hits(sym.textRect);
                if (sym.bm != null && !iconOk && !s.iopt) continue;
                if (sym.box != null && !textOk && !s.topt) continue;
                boolean showIcon = sym.bm != null && iconOk;
                boolean showText = sym.box != null && textOk;
                if (!showIcon && !showText) continue;
                if (showIcon && !s.iignore) placed.add(sym.iconRect);
                if (showText && !s.tignore) placed.add(sym.textRect);
                show[i] = (byte) ((showIcon ? 1 : 0) | (showText ? 2 : 0));
                hit = Math.max(Math.max(sym.iw, sym.ih) / 2, showText ? Math.min(sym.box.w, sym.box.h) / 2 : 0);
                hit = Math.max(hit, 8 * density);
            }
            sc[3 * i] = px;
            sc[3 * i + 1] = py;
            sc[3 * i + 2] = hit;
        }
        return g < 1;
    }

    private void drawPoints(Canvas canvas, Scene.Layer l, double zoom, float bearing) {
        float[] sc = screen.get(l.id);
        byte[] show = shows.get(l.id);
        if (sc == null || show == null) return;
        int[] order = orderOf.get(l.id);
        for (int k = 0; k < l.n; k++) {
            int i = order == null ? k : order[k];
            if (show[i] == 0 || Float.isNaN(sc[3 * i])) continue;
            Scene.Style s = l.styles[l.style[i]];
            float px = sc[3 * i], py = sc[3 * i + 1];
            if (s.t.equals("c")) drawCircle(canvas, s, zoom, px, py);
            else drawSymbol(canvas, l, i, s, zoom, bearing, px, py, l.rot[i], l.texts.length > i ? l.texts[i] : "", show[i]);
            drawn++;
        }
    }

    private void drawCircle(Canvas canvas, Scene.Style s, double zoom, float px, float py) {
        float r = s.r.at(zoom) * density;
        float sw = s.sw.at(zoom) * density;
        int fc = s.fill.at(zoom);
        int scol = s.stroke.at(zoom);
        if ((fc >>> 24) != 0) {
            fill.setColor(fc);
            canvas.drawCircle(px, py, r, fill);
        }
        if (sw > 0 && (scol >>> 24) != 0) {
            stroke.setColor(scol);
            stroke.setStrokeWidth(sw);
            stroke.setPathEffect(null);
            canvas.drawCircle(px, py, r + sw / 2, stroke);
        }
    }

    /** A symbol's parts, worked out once per frame for placing and drawing. */
    private static final class Sym {
        Bitmap bm;
        TextBox box;
        float iw, ih, ix, iy, angle, tx, ty, size;
        final RectF iconRect = new RectF(), textRect = new RectF();
    }

    private final Sym sym = new Sym();

    /** Work out a symbol's icon and text boxes into this.sym. */
    private void symbol(Scene.Layer l, int i, Scene.Style s, double zoom, float bearing, float px, float py, float rot, String label) {
        SceneImages.Img img = images.get(s.icon);
        float isz = s.isz.at(zoom);
        float size = s.tsz.at(zoom) * density;
        sym.size = size;
        TextBox tb = null;
        if (label != null && !label.isEmpty()) {
            if (l.boxes == null || l.boxes.length != l.n) l.boxes = new Object[l.n];
            tb = (TextBox) l.boxes[i];
            if (tb == null || tb.size != size) {
                tb = box(label, size, s.tmaxw * size);
                l.boxes[i] = tb;
            }
        }
        sym.box = tb;
        if (sym.box != null) {
            float ox = px + s.tox * size, oy = py + s.toy * size;
            String a = s.anchor;
            sym.tx = a.contains("left") ? ox : a.contains("right") ? ox - sym.box.w : ox - sym.box.w / 2;
            sym.ty = a.startsWith("top") ? oy : a.startsWith("bottom") ? oy - sym.box.h : oy - sym.box.h / 2;
            sym.textRect.set(sym.tx, sym.ty, sym.tx + sym.box.w, sym.ty + sym.box.h);
        }
        sym.bm = null;
        sym.iw = sym.ih = 0;
        sym.angle = rot + ("map".equals(s.ialign) ? -bearing : 0);
        sym.ix = px;
        sym.iy = py;
        if (img == null) return;
        float scale = isz * density / img.ratio; // screen px per image px
        sym.iw = img.w * scale;
        sym.ih = img.h * scale;
        // MapLibre's shader keeps a halo within 6 px of the SDF's range; wider
        // (a small icon's halo, in its own pixels) would fill the whole image.
        float haloPx = Math.min(6f, s.ihw.at(zoom) * img.ratio / Math.max(0.01f, isz));
        int icol = s.icol.at(zoom), ihalo = s.ihalo.at(zoom);
        float sc = Math.round(scale * 4) / 4f, hb = Math.round(haloPx * 4) / 4f;
        if (s.bm != null && s.bmScale == sc && s.bmHalo == hb && s.bmIcol == icol && s.bmIhalo == ihalo) {
            sym.bm = (Bitmap) s.bm;
        } else {
            sym.bm = images.bitmap(img, s.icon, icol, ihalo, haloPx, scale);
            s.bm = sym.bm;
            s.bmScale = sc;
            s.bmHalo = hb;
            s.bmIcol = icol;
            s.bmIhalo = ihalo;
        }
        float ox = s.iox * isz * density, oy = s.ioy * isz * density;
        if (ox != 0 || oy != 0) {
            double rad = Math.toRadians(sym.angle);
            float c = (float) Math.cos(rad), sn = (float) Math.sin(rad);
            sym.ix = px + ox * c - oy * sn;
            sym.iy = py + ox * sn + oy * c;
        }
        if (!"none".equals(s.fit) && sym.box != null) {
            float[] fp = s.fitpad; // top, right, bottom, left (px)
            sym.iconRect.set(sym.textRect.left - fp[3] * density, sym.textRect.top - fp[0] * density, sym.textRect.right + fp[1] * density, sym.textRect.bottom + fp[2] * density);
        } else {
            sym.iconRect.set(sym.ix - sym.iw / 2, sym.iy - sym.ih / 2, sym.ix + sym.iw / 2, sym.iy + sym.ih / 2);
        }
    }

    private void drawSymbol(Canvas canvas, Scene.Layer l, int i, Scene.Style s, double zoom, float bearing, float px, float py, float rot, String label, byte show) {
        symbol(l, i, s, zoom, bearing, px, py, rot, label);
        if ((show & 1) != 0 && sym.bm != null) {
            bitmapPaint.setAlpha(Math.round(255 * Math.max(0, Math.min(1, s.iop.at(zoom)))));
            if (!"none".equals(s.fit) && sym.box != null) {
                stretch(canvas, sym.bm, sym.iconRect);
            } else {
                canvas.save();
                if (sym.angle != 0) canvas.rotate(sym.angle, sym.ix, sym.iy);
                rect.set(sym.ix - sym.iw / 2, sym.iy - sym.ih / 2, sym.ix + sym.iw / 2, sym.iy + sym.ih / 2);
                canvas.drawBitmap(sym.bm, null, rect, bitmapPaint);
                canvas.restore();
            }
        }
        if ((show & 2) != 0 && sym.box != null) drawText(canvas, sym.box, sym.tx, sym.ty, sym.size, s.tcol.at(zoom), s.thalo.at(zoom), s.thw.at(zoom) * density);
    }

    private final android.graphics.Rect src = new android.graphics.Rect();
    private final RectF dst = new RectF();

    /** An icon stretched to a label (icon-text-fit): its ends kept round,
     * only its middle stretched. */
    private void stretch(Canvas canvas, Bitmap bm, RectF to) {
        int bw = bm.getWidth(), bh = bm.getHeight();
        // Ends of half the height, leaving at least a column to stretch.
        int cap = Math.max(1, Math.min(bh / 2, (bw - 2) / 2));
        float scale = to.height() / bh;
        float capW = Math.min(cap * scale, to.width() / 2);
        src.set(0, 0, cap, bh);
        dst.set(to.left, to.top, to.left + capW, to.bottom);
        canvas.drawBitmap(bm, src, dst, bitmapPaint);
        src.set(cap, 0, bw - cap, bh);
        dst.set(to.left + capW, to.top, to.right - capW, to.bottom);
        if (dst.width() > 0) canvas.drawBitmap(bm, src, dst, bitmapPaint);
        src.set(bw - cap, 0, bw, bh);
        dst.set(to.right - capW, to.top, to.right, to.bottom);
        canvas.drawBitmap(bm, src, dst, bitmapPaint);
    }

    /** Labels drawn once into bitmaps (text and halo), up to 16 MB: a
     * frame then copies bitmaps instead of laying out text twice. */
    private final LruCache<String, Bitmap> labelBitmaps = new LruCache<String, Bitmap>(16 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap b) {
            return b.getByteCount();
        }
    };

    private void drawText(Canvas canvas, TextBox box, float x, float y, float size, int colour, int haloColour, float haloW) {
        boolean halo2 = haloW > 0 && (haloColour >>> 24) != 0;
        float m = halo2 ? haloW + 1 : 1;
        String key = box.key + '|' + colour + '|' + (halo2 ? haloColour + "|" + Math.round(haloW * 4) : "");
        Bitmap b = labelBitmaps.get(key);
        if (b == null) {
            int w = Math.max(1, (int) Math.ceil(box.w + 2 * m)), h = Math.max(1, (int) Math.ceil(box.h + 2 * m));
            b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            text.setTextSize(size);
            float lh = size * 1.2f;
            for (int k = 0; k < box.lines.length; k++) {
                float lx = m + (box.w - box.widths[k]) / 2;
                float ly = m + lh * k + size * 0.95f;
                if (halo2) {
                    halo.setTextSize(size);
                    halo.setStrokeWidth(haloW * 2);
                    halo.setColor(haloColour);
                    c.drawText(box.lines[k], lx, ly, halo);
                }
                text.setColor(colour);
                c.drawText(box.lines[k], lx, ly, text);
            }
            labelBitmaps.put(key, b);
        }
        canvas.drawBitmap(b, x - m, y - m, null);
    }

    /** A label's lines (wrapped at `maxW` px) and size. */
    private TextBox box(String label, float size, float maxW) {
        String key = label + '|' + Math.round(size * 4);
        TextBox b = boxes.get(key);
        if (b != null) return b;
        text.setTextSize(size);
        List<String> lines = new ArrayList<>();
        // The label's own line breaks (U+2029), then wrapping at maxW.
        for (String para : label.split(" ")) {
            StringBuilder cur = new StringBuilder();
            for (String w : para.split(" ")) {
                String next = cur.length() == 0 ? w : cur + " " + w;
                if (cur.length() > 0 && text.measureText(next) > maxW) {
                    lines.add(cur.toString());
                    cur = new StringBuilder(w);
                } else {
                    cur = new StringBuilder(next);
                }
            }
            if (cur.length() > 0) lines.add(cur.toString());
        }
        b = new TextBox();
        b.key = key;
        b.size = size;
        b.lines = lines.toArray(new String[0]);
        b.widths = new float[b.lines.length];
        for (int k = 0; k < b.lines.length; k++) {
            b.widths[k] = text.measureText(b.lines[k]);
            b.w = Math.max(b.w, b.widths[k]);
        }
        b.h = size * 1.2f * b.lines.length;
        boxes.put(key, b);
        return b;
    }

    private static final class TextBox {
        String key;
        float size;
        String[] lines;
        float[] widths;
        float w, h;
    }

    private void drawLines(Canvas canvas, Scene.Layer l, double zoom) {
        stroke.setStrokeJoin(Paint.Join.ROUND);
        for (int i = 0; i < l.parts.length; i++) {
            Scene.Style s = l.styles[l.style[i]];
            float w = s.w.at(zoom) * density;
            int col = s.col.at(zoom);
            if (w <= 0 || (col >>> 24) == 0) continue;
            if (!toPath(l.parts[i], false)) continue;
            stroke.setColor(col);
            stroke.setStrokeWidth(w);
            stroke.setStrokeCap("round".equals(s.cap) ? Paint.Cap.ROUND : "square".equals(s.cap) ? Paint.Cap.SQUARE : Paint.Cap.BUTT);
            stroke.setPathEffect(dash(s.dash, w));
            canvas.drawPath(path, stroke);
        }
        stroke.setPathEffect(null);
    }

    private void drawFills(Canvas canvas, Scene.Layer l, double zoom) {
        for (int i = 0; i < l.parts.length; i++) {
            Scene.Style s = l.styles[l.style[i]];
            int col = s.col.at(zoom);
            int out = s.out.at(zoom);
            if ((col >>> 24) == 0 && (out >>> 24) == 0) continue;
            if (!toPath(l.parts[i], true)) continue;
            if ((col >>> 24) != 0) {
                fill.setColor(col);
                canvas.drawPath(path, fill);
            }
            if ((out >>> 24) != 0) {
                stroke.setColor(out);
                stroke.setStrokeWidth(density);
                stroke.setPathEffect(null);
                canvas.drawPath(path, stroke);
            }
        }
    }

    static DashPathEffect dash(float[] dash, float w) {
        if (dash == null) return null;
        float[] d = new float[dash.length];
        for (int k = 0; k < d.length; k++) d[k] = Math.max(0.5f, dash[k] * w);
        return new DashPathEffect(d, 0);
    }

    /** The parts of an item as this.path, on screen. */
    private boolean toPath(double[][] parts, boolean close) {
        path.reset();
        path.setFillType(Path.FillType.EVEN_ODD);
        boolean any = false;
        for (double[] xy : parts) {
            boolean started = false;
            for (int k = 0; k + 1 < xy.length; k += 2) {
                if (!MapMath.apply(h, xy[k], xy[k + 1], pt)) {
                    started = false;
                    continue;
                }
                if (!started) path.moveTo(pt[0], pt[1]);
                else path.lineTo(pt[0], pt[1]);
                started = true;
                any = true;
            }
            if (close && started) path.close();
        }
        return any;
    }

    // ---- Taps ----------------------------------------------------------

    /** A drawn feature under a tap: its layer and its index in that layer. */
    static final class Hit {
        final String layer;
        final int index;

        Hit(String layer, int index) {
            this.layer = layer;
            this.index = index;
        }
    }

    /** The features under a screen point, topmost first. */
    List<Hit> hits(float x, float y, float slop) {
        List<Hit> out = new ArrayList<>();
        if (map == null) return out;
        double zoom = map.googleZoom() - 1;
        double[] hm = screenHomography(map);
        double[] at = map.at(Math.round(x), Math.round(y));
        if (at == null) return out;
        double mx = MapMath.mercX(at[1]), my = MapMath.mercY(at[0]);
        double worldPx = 256 * density * Math.pow(2, zoom + 1);
        double slopM = (slop * 2) / worldPx;
        List<Scene.Layer> byZ = new ArrayList<>(all.values());
        byZ.sort((a, b) -> Integer.compare(b.z, a.z));
        for (Scene.Layer l : byZ) {
            if (!l.visibleAt(zoom) || out.size() >= 30) continue;
            switch (l.kind) {
                case "points": {
                    float[] sc = screen.get(l.id);
                    if (sc == null) break;
                    // nearest first within the layer
                    List<float[]> near = new ArrayList<>();
                    for (int i = 0; i < l.n && 3 * i + 2 < sc.length; i++) {
                        if (Float.isNaN(sc[3 * i])) continue;
                        float d = (float) Math.hypot(sc[3 * i] - x, sc[3 * i + 1] - y);
                        if (d <= Math.max(sc[3 * i + 2], 0) + slop) near.add(new float[] {d, i});
                    }
                    near.sort((a, b) -> Float.compare(a[0], b[0]));
                    for (float[] n : near) out.add(new Hit(l.id, (int) n[1]));
                    break;
                }
                case "lines": {
                    if (hm == null) break;
                    for (int i = 0; i < l.parts.length; i++) {
                        if (!near(l.bbox, i, mx, my, slopM)) continue;
                        float w = l.styles[l.style[i]].w.at(zoom) * density;
                        if (lineDistance(hm, l.parts[i], x, y) <= w / 2 + slop) out.add(new Hit(l.id, i));
                    }
                    break;
                }
                case "fills": {
                    for (int i = 0; i < l.parts.length; i++) {
                        if (!near(l.bbox, i, mx, my, 0)) continue;
                        if (inside(l.parts[i], mx, my)) out.add(new Hit(l.id, i));
                    }
                    break;
                }
                default:
                    break;
            }
        }
        return out;
    }

    private static boolean near(double[] bbox, int i, double x, double y, double slop) {
        return x >= bbox[4 * i] - slop && x <= bbox[4 * i + 2] + slop && y >= bbox[4 * i + 1] - slop && y <= bbox[4 * i + 3] + slop;
    }

    private float lineDistance(double[] hm, double[][] parts, float x, float y) {
        float best = Float.MAX_VALUE;
        float[] a = new float[2], b = new float[2];
        for (double[] xy : parts) {
            boolean have = false;
            for (int k = 0; k + 1 < xy.length; k += 2) {
                if (!MapMath.apply(hm, xy[k], xy[k + 1], b)) {
                    have = false;
                    continue;
                }
                if (have) best = Math.min(best, segment(x, y, a[0], a[1], b[0], b[1]));
                a[0] = b[0];
                a[1] = b[1];
                have = true;
            }
        }
        return best;
    }

    static float segment(float px, float py, float ax, float ay, float bx, float by) {
        float dx = bx - ax, dy = by - ay;
        float len = dx * dx + dy * dy;
        float t = len == 0 ? 0 : Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / len));
        return (float) Math.hypot(px - (ax + t * dx), py - (ay + t * dy));
    }

    /** Even-odd point in polygon (Mercator). */
    static boolean inside(double[][] rings, double x, double y) {
        boolean in = false;
        for (double[] r : rings) {
            for (int i = 0, j = r.length - 2; i + 1 < r.length; j = i, i += 2) {
                double xi = r[i], yi = r[i + 1], xj = r[j], yj = r[j + 1];
                if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) in = !in;
            }
        }
        return in;
    }

    // ---- Projection ----------------------------------------------------

    /**
     * Mercator → screen for the current camera, from four screen points
     * inside the view (away from the top edge, where a tilted map is
     * farthest) and where the map's projection says they are.
     */
    double[] screenHomography(SceneCamera p) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return null;
        int[][] s = {{w / 5, h / 3}, {w * 4 / 5, h / 3}, {w * 4 / 5, h * 5 / 6}, {w / 5, h * 5 / 6}};
        double[] x = new double[4], y = new double[4], u = new double[4], v = new double[4];
        for (int i = 0; i < 4; i++) {
            double[] ll = p.at(s[i][0], s[i][1]);
            if (ll == null) return null;
            x[i] = MapMath.mercX(ll[1]);
            y[i] = MapMath.mercY(ll[0]);
            u[i] = s[i][0];
            v[i] = s[i][1];
        }
        return MapMath.screenHomography(x, y, u, v);
    }

    // ---- Statistics ----------------------------------------------------

    private void stats(long nanos) {
        long now = SystemClock.uptimeMillis();
        if (statsFrom == 0) statsFrom = now;
        frames++;
        drawNanos += nanos;
        drawMax = Math.max(drawMax, nanos);
        if (now - statsFrom >= 2000) {
            Log.i(TAG, String.format(Locale.ROOT, "overlay %.1f fps, draw avg %.2f ms max %.2f ms, %d points drawn",
                    frames * 1000.0 / (now - statsFrom), drawNanos / 1e6 / frames, drawMax / 1e6, drawn));
            statsFrom = now;
            frames = 0;
            drawNanos = 0;
            drawMax = 0;
        }
    }

    void cameraIdle() {
        statsFrom = 0;
        frames = 0;
        drawNanos = 0;
        drawMax = 0;
    }

    /** Placed labels and icons this frame, in a coarse grid. */
    private static final class Collisions {
        private static final int CELL = 96;
        private final Map<Long, List<RectF>> grid = new HashMap<>();
        private final List<RectF> pool = new ArrayList<>();
        private int used = 0;

        void clear(int w, int h) {
            grid.clear();
            used = 0;
        }

        boolean hits(RectF r) {
            int x0 = (int) Math.floor(r.left / CELL), x1 = (int) Math.floor(r.right / CELL);
            int y0 = (int) Math.floor(r.top / CELL), y1 = (int) Math.floor(r.bottom / CELL);
            for (int cx = x0; cx <= x1; cx++) {
                for (int cy = y0; cy <= y1; cy++) {
                    List<RectF> list = grid.get(key(cx, cy));
                    if (list == null) continue;
                    for (RectF o : list) if (RectF.intersects(o, r)) return true;
                }
            }
            return false;
        }

        void add(RectF r) {
            RectF c;
            if (used < pool.size()) c = pool.get(used);
            else {
                c = new RectF();
                pool.add(c);
            }
            used++;
            c.set(r);
            int x0 = (int) Math.floor(r.left / CELL), x1 = (int) Math.floor(r.right / CELL);
            int y0 = (int) Math.floor(r.top / CELL), y1 = (int) Math.floor(r.bottom / CELL);
            for (int cx = x0; cx <= x1; cx++) {
                for (int cy = y0; cy <= y1; cy++) grid.computeIfAbsent(key(cx, cy), k -> new ArrayList<>()).add(c);
            }
        }

        private static long key(int x, int y) {
            return ((long) x << 32) ^ (y & 0xffffffffL);
        }
    }
}
