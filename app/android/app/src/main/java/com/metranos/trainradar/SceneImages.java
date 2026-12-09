package com.metranos.trainradar;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The page's icons (MapLibre's addImage, js/map.js), for Google's map.
 * Signed-distance-field icons (the train arrows: edge at alpha 192, 24 per
 * pixel) are tinted with the layer's colour and halo as MapLibre draws them.
 */
public final class SceneImages {
    static final class Img {
        final int w, h;
        final int[] argb;
        final boolean sdf;
        final float ratio;
        final Bitmap plain;

        Img(Bitmap b, boolean sdf, float ratio) {
            this.w = b.getWidth();
            this.h = b.getHeight();
            this.argb = new int[w * h];
            b.getPixels(argb, 0, w, 0, 0, w, h);
            this.sdf = sdf;
            this.ratio = ratio <= 0 ? 1 : ratio;
            this.plain = sdf ? null : b;
        }
    }

    private final Map<String, Img> images = new ConcurrentHashMap<>();
    /** Tinted icons, up to 24 MB. */
    private final LruCache<String, Bitmap> tinted = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap b) {
            return b.getByteCount();
        }
    };

    void put(String name, byte[] png, boolean sdf, float ratio) {
        Bitmap b = BitmapFactory.decodeByteArray(png, 0, png.length);
        if (b == null) return;
        put(name, b, sdf, ratio);
    }

    /** An icon made on the phone (the native map's, NativeIcons). */
    void put(String name, Bitmap b, boolean sdf, float ratio) {
        images.put(name, new Img(b, sdf, ratio));
        tinted.evictAll();
    }

    Img get(String name) {
        return name == null || name.isEmpty() ? null : images.get(name);
    }

    /** The icon to draw: an SDF in `colour` with a `haloPx` (image pixels)
     * halo in `halo`, rendered at `scale` screen pixels per image pixel so
     * its edge stays smooth; any other image as it is. */
    Bitmap bitmap(Img img, String name, int colour, int halo, float haloPx, float scale) {
        if (!img.sdf) return img.plain;
        float sc = Math.max(1, Math.min(4, Math.round(scale * 4) / 4f));
        String key = name + '|' + colour + '|' + halo + '|' + Math.round(haloPx * 4) + '|' + sc;
        Bitmap b = tinted.get(key);
        if (b != null) return b;
        int w = Math.max(1, Math.round(img.w * sc)), h = Math.max(1, Math.round(img.h * sc));
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            float sy = (y + 0.5f) / sc - 0.5f;
            for (int x = 0; x < w; x++) {
                float sx = (x + 0.5f) / sc - 0.5f;
                // Distance in image pixels, interpolated, then a pixel of the
                // output wide (1/sc image pixels) of antialiasing.
                float d = (alpha(img, sx, sy) - 192) / 24f;
                float aa = Math.max(0.5f / sc, 0.75f); // MapLibre smooths SDF edges about this much
                float fillCov = clamp((d + aa) / (2 * aa));
                float haloCov = haloPx > 0 ? clamp((d + haloPx + aa) / (2 * aa)) : 0;
                out[y * w + x] = over(colour, fillCov, halo, haloCov);
            }
        }
        b = Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888);
        tinted.put(key, b);
        return b;
    }

    /** The SDF's alpha at a fractional image position (bilinear). */
    private static float alpha(Img img, float x, float y) {
        int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y);
        float fx = x - x0, fy = y - y0;
        float a00 = a(img, x0, y0), a10 = a(img, x0 + 1, y0), a01 = a(img, x0, y0 + 1), a11 = a(img, x0 + 1, y0 + 1);
        return (a00 * (1 - fx) + a10 * fx) * (1 - fy) + (a01 * (1 - fx) + a11 * fx) * fy;
    }

    private static float a(Img img, int x, int y) {
        if (x < 0 || y < 0 || x >= img.w || y >= img.h) return 0;
        return (img.argb[y * img.w + x] >>> 24) & 255;
    }

    private static float clamp(float v) {
        return v < 0 ? 0 : v > 1 ? 1 : v;
    }

    /** Colour `top` at coverage a over `under` at coverage b, as ARGB. */
    static int over(int top, float a, int under, float b) {
        float ta = ((top >>> 24) & 255) / 255f * a;
        float ua = ((under >>> 24) & 255) / 255f * b;
        float oa = ta + ua * (1 - ta);
        if (oa <= 0) return 0;
        int r = Math.round((((top >> 16) & 255) * ta + ((under >> 16) & 255) * ua * (1 - ta)) / oa);
        int g = Math.round((((top >> 8) & 255) * ta + ((under >> 8) & 255) * ua * (1 - ta)) / oa);
        int bl = Math.round(((top & 255) * ta + (under & 255) * ua * (1 - ta)) / oa);
        return (Math.round(oa * 255) << 24) | (r << 16) | (g << 8) | bl;
    }
}
