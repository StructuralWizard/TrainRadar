package com.metranos.trainradar;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import com.google.android.gms.maps.GoogleMap;
import com.google.android.gms.maps.model.Tile;
import com.google.android.gms.maps.model.TileOverlay;
import com.google.android.gms.maps.model.TileOverlayOptions;
import com.google.android.gms.maps.model.TileProvider;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Big line layers (the network's track, its lines, bus lines, country
 * outlines) and heat maps drawn into Google tile overlays, one per source:
 * rendered on the phone in the background, they stay on the map through
 * every gesture at no cost per frame. A source's tiles are drawn again when
 * one of its layers changes.
 *
 * Google shows a whole zoom level's tiles from that level until the next,
 * stretched up to twice their size, so lines drawn for the level's zoom
 * would look up to twice as thick. Tiles are drawn for the zoom the map
 * stopped at instead (in quarter steps), and drawn again when it stops at
 * another; tiles of other levels (prefetched) for the middle of theirs.
 */
final class SceneTiles {
    /** Tile bitmaps: 512 px for Google's 256 dp tiles. */
    static final int SIZE = 512;
    private static final float PX_PER_DP = SIZE / 256f;
    private static final long REDRAW_DELAY_MS = 250;

    private final GoogleMap map;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Map<String, Group> groups = new HashMap<>();
    /** Google's zoom the tiles are drawn for (quarter steps); NaN until the map first stops. */
    private volatile double shown = Double.NaN;

    SceneTiles(GoogleMap map) {
        this.map = map;
    }

    /** A tile-mode layer, new or sent again (UI thread). */
    void put(Scene.Layer l) {
        Group g = groups.get(l.group);
        if (g == null) {
            g = new Group();
            groups.put(l.group, g);
        }
        g.put(l);
    }

    /** The map stopped at Google zoom `zoom`: tiles drawn again if the quarter step changed. */
    void zoomed(double zoom) {
        double q = Math.round(zoom * 4) / 4.0;
        if (q == shown) return;
        shown = q;
        for (Group g : groups.values()) g.redrawSoon();
    }

    /** The fraction of a zoom level a tile of level `z` is shown at. */
    static double fractionFor(double shown, int z) {
        if (Double.isNaN(shown) || Math.floor(shown) != z) return 0.5;
        return shown - z;
    }

    /** A layer gone (or moved to the canvas). */
    void remove(String id) {
        for (Group g : groups.values()) g.remove(id);
    }

    private final class Group implements TileProvider {
        private volatile List<Scene.Layer> layers = new ArrayList<>();
        private TileOverlay overlay;
        private int z = Integer.MAX_VALUE;
        private final Runnable redraw = () -> {
            if (overlay != null) overlay.clearTileCache();
        };

        void put(Scene.Layer l) {
            List<Scene.Layer> next = new ArrayList<>();
            for (Scene.Layer o : layers) if (!o.id.equals(l.id)) next.add(o);
            next.add(l);
            next.sort(Comparator.comparingInt(o -> o.z));
            layers = next;
            int minZ = next.get(0).z;
            if (overlay == null || minZ != z) {
                if (overlay != null) overlay.remove();
                z = minZ;
                overlay = map.addTileOverlay(new TileOverlayOptions().tileProvider(this).zIndex(z).fadeIn(false));
            } else {
                ui.removeCallbacks(redraw);
                ui.postDelayed(redraw, REDRAW_DELAY_MS);
            }
        }

        void redrawSoon() {
            ui.removeCallbacks(redraw);
            ui.postDelayed(redraw, REDRAW_DELAY_MS);
        }

        void remove(String id) {
            List<Scene.Layer> next = new ArrayList<>();
            for (Scene.Layer o : layers) if (!o.id.equals(id)) next.add(o);
            if (next.size() == layers.size()) return;
            layers = next;
            if (next.isEmpty()) {
                if (overlay != null) overlay.remove();
                overlay = null;
                z = Integer.MAX_VALUE;
            } else {
                ui.removeCallbacks(redraw);
                ui.postDelayed(redraw, REDRAW_DELAY_MS);
            }
        }

        @Override
        public Tile getTile(int x, int y, int zoom) {
            Bitmap bm = render(layers, x, y, zoom, shown);
            if (bm == null) return TileProvider.NO_TILE;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bm.compress(Bitmap.CompressFormat.PNG, 100, out);
            bm.recycle();
            return new Tile(SIZE, SIZE, out.toByteArray());
        }
    }

    /**
     * The tile-mode layers `ls` (in z order) drawn into one tile, or null
     * when none shows there. Any thread. For Google's overlays above, and
     * for the app's own map (SceneTileView).
     */
    static Bitmap render(List<Scene.Layer> ls, int x, int y, int zoom, double shown) {
        double frac = fractionFor(shown, zoom);
        double mlZoom = zoom - 1 + frac;
        float unit = (float) (PX_PER_DP * Math.pow(2, -frac));
        Bitmap bm = null;
        Canvas c = null;
        double n = Math.pow(2, zoom);
        // A tile's extent in Mercator, with a margin for wide lines and labels.
        double margin = 0.15 / n;
        double x0 = x / n - margin, y0 = y / n - margin, x1 = (x + 1) / n + margin, y1 = (y + 1) / n + margin;
        for (Scene.Layer l : ls) {
            if (!l.visibleAt(mlZoom)) continue;
            if (bm == null) {
                bm = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
                c = new Canvas(bm);
            }
            Tiler t = new Tiler(x, y, n, unit);
            switch (l.kind) {
                case "lines":
                    t.lines(c, l, mlZoom, x0, y0, x1, y1);
                    break;
                case "fills":
                    t.fills(c, l, mlZoom, x0, y0, x1, y1);
                    break;
                case "heat":
                    t.heat(c, l, mlZoom, x0, y0, x1, y1);
                    break;
                case "lineLabels":
                    t.labels(c, l, mlZoom, x0, y0, x1, y1);
                    break;
                default:
                    break;
            }
        }
        return bm;
    }

    /** Drawing one tile: Mercator → tile pixels. */
    private static final class Tiler {
        final int tx, ty;
        final double n;
        /** Tile pixels per CSS pixel at the zoom the tile is drawn for. */
        final float unit;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();

        Tiler(int tx, int ty, double n, float unit) {
            this.tx = tx;
            this.ty = ty;
            this.n = n;
            this.unit = unit;
        }

        float px(double mx) {
            return (float) ((mx * n - tx) * SIZE);
        }

        float py(double my) {
            return (float) ((my * n - ty) * SIZE);
        }

        static boolean overlaps(double[] bbox, int i, double x0, double y0, double x1, double y1) {
            return bbox[4 * i] <= x1 && bbox[4 * i + 2] >= x0 && bbox[4 * i + 1] <= y1 && bbox[4 * i + 3] >= y0;
        }

        /** Whether part `i` spans less than a screen pixel (2 tile pixels) both ways. */
        boolean tiny(double[] bbox, int i) {
            double k = n * SIZE;
            return (bbox[4 * i + 2] - bbox[4 * i]) * k < 2 && (bbox[4 * i + 3] - bbox[4 * i + 1]) * k < 2;
        }

        void path(double[][] parts, boolean close) {
            path.reset();
            path.setFillType(Path.FillType.EVEN_ODD);
            for (double[] xy : parts) {
                for (int k = 0; k + 1 < xy.length; k += 2) {
                    if (k == 0) path.moveTo(px(xy[k]), py(xy[k + 1]));
                    else path.lineTo(px(xy[k]), py(xy[k + 1]));
                }
                if (close && xy.length > 2) path.close();
            }
        }

        void lines(Canvas c, Scene.Layer l, double zoom, double x0, double y0, double x1, double y1) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeJoin(Paint.Join.ROUND);
            for (int i = 0; i < l.parts.length; i++) {
                if (!overlaps(l.bbox, i, x0, y0, x1, y1)) continue;
                // A piece under a pixel long (sidings, zoomed out) would be a
                // dot of its round caps; MapLibre leaves such pieces out.
                if (tiny(l.bbox, i)) continue;
                Scene.Style s = l.styles[l.style[i]];
                float w = s.w.at(zoom) * unit;
                int col = s.col.at(zoom);
                if (w <= 0 || (col >>> 24) == 0) continue;
                path(l.parts[i], false);
                paint.setColor(col);
                paint.setStrokeWidth(w);
                paint.setStrokeCap("round".equals(s.cap) ? Paint.Cap.ROUND : "square".equals(s.cap) ? Paint.Cap.SQUARE : Paint.Cap.BUTT);
                paint.setPathEffect(SceneOverlay.dash(s.dash, w));
                c.drawPath(path, paint);
            }
            paint.setPathEffect(null);
        }

        void fills(Canvas c, Scene.Layer l, double zoom, double x0, double y0, double x1, double y1) {
            for (int i = 0; i < l.parts.length; i++) {
                if (!overlaps(l.bbox, i, x0, y0, x1, y1)) continue;
                Scene.Style s = l.styles[l.style[i]];
                int col = s.col.at(zoom), out = s.out.at(zoom);
                if ((col >>> 24) == 0 && (out >>> 24) == 0) continue;
                path(l.parts[i], true);
                if ((col >>> 24) != 0) {
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(col);
                    c.drawPath(path, paint);
                }
                if ((out >>> 24) != 0) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(unit);
                    paint.setColor(out);
                    c.drawPath(path, paint);
                }
            }
        }

        /**
         * A heat map as MapLibre draws one: each point adds a soft bump of
         * density (its weight × the intensity), and each pixel's density
         * picks its colour from the layer's ramp.
         */
        void heat(Canvas c, Scene.Layer l, double zoom, double x0, double y0, double x1, double y1) {
            if (l.styles.length == 0) return;
            Scene.Style s = l.styles[0];
            float r = s.hr.at(zoom) * unit;
            if (r <= 0 || s.ramp.length == 0) return;
            float k = s.hk.at(zoom);
            float op = Math.max(0, Math.min(1, s.hop.at(zoom)));
            double rm = r / SIZE / n;
            Bitmap density = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
            Canvas dc = new Canvas(density);
            Paint add = new Paint(Paint.ANTI_ALIAS_FLAG);
            add.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD));
            boolean any = false;
            for (int i = 0; i < l.n; i++) {
                double mx = l.x[i], my = l.y[i];
                if (mx < x0 - rm || mx > x1 + rm || my < y0 - rm || my > y1 + rm) continue;
                // Peak density of one point; a Gaussian-like falloff to the radius.
                float peak = Math.max(0, Math.min(1, l.weight[i] * k * 1.2f));
                int a = Math.round(peak * 255);
                if (a == 0) continue;
                add.setShader(new RadialGradient(px(mx), py(my), r, new int[] {a << 24, (a * 3 / 5) << 24, 0}, new float[] {0, 0.5f, 1}, Shader.TileMode.CLAMP));
                dc.drawCircle(px(mx), py(my), r, add);
                any = true;
            }
            if (!any) {
                density.recycle();
                return;
            }
            if (android.util.Log.isLoggable("TrainRadarMap", android.util.Log.DEBUG)) android.util.Log.d("TrainRadarMap", "heat tile " + l.id + " " + tx + "/" + ty + " r=" + r + " k=" + k + " op=" + op);
            int[] px = new int[SIZE * SIZE];
            density.getPixels(px, 0, SIZE, 0, 0, SIZE, SIZE);
            density.recycle();
            int last = s.ramp.length - 1;
            for (int i = 0; i < px.length; i++) {
                int d = (px[i] >>> 24) & 255;
                if (d == 0) {
                    px[i] = 0;
                    continue;
                }
                int col = s.ramp[Math.min(last, Math.round(d / 255f * last))];
                int ca = Math.round(((col >>> 24) & 255) * op);
                px[i] = (ca << 24) | (col & 0xffffff);
            }
            Bitmap out = Bitmap.createBitmap(px, SIZE, SIZE, Bitmap.Config.ARGB_8888);
            c.drawBitmap(out, 0, 0, null);
            out.recycle();
        }

        /** Line labels (route numbers along bus lines): one per line in a tile, on its longest stretch. */
        void labels(Canvas c, Scene.Layer l, double zoom, double x0, double y0, double x1, double y1) {
            paint.setTextAlign(Paint.Align.CENTER);
            for (int i = 0; i < l.parts.length; i++) {
                if (!overlaps(l.bbox, i, x0, y0, x1, y1) || l.texts.length <= i || l.texts[i].isEmpty()) continue;
                Scene.Style s = l.styles[l.style[i]];
                float size = s.tsz.at(zoom) * unit;
                float best = 0, bx = 0, by = 0, ang = 0;
                for (double[] xy : l.parts[i]) {
                    for (int k = 0; k + 3 < xy.length; k += 2) {
                        float ax = px(xy[k]), ay = py(xy[k + 1]), bx2 = px(xy[k + 2]), by2 = py(xy[k + 3]);
                        float mx = (ax + bx2) / 2, my = (ay + by2) / 2;
                        if (mx < 0 || my < 0 || mx > SIZE || my > SIZE) continue;
                        float len = (float) Math.hypot(bx2 - ax, by2 - ay);
                        if (len > best) {
                            best = len;
                            bx = mx;
                            by = my;
                            ang = (float) Math.toDegrees(Math.atan2(by2 - ay, bx2 - ax));
                        }
                    }
                }
                paint.setTextSize(size);
                if (best < paint.measureText(l.texts[i]) * 1.2f) continue;
                if (ang > 90) ang -= 180;
                if (ang < -90) ang += 180;
                c.save();
                c.rotate(ang, bx, by);
                float hw = s.thw.at(zoom) * unit;
                if (hw > 0 && (s.thalo.at(zoom) >>> 24) != 0) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(hw * 2);
                    paint.setColor(s.thalo.at(zoom));
                    c.drawText(l.texts[i], bx, by + size * 0.35f, paint);
                }
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(s.tcol.at(zoom));
                c.drawText(l.texts[i], bx, by + size * 0.35f, paint);
                c.restore();
            }
        }
    }
}
