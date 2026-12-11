package com.metranos.trainradar;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.graphics.drawable.IconCompat;

/**
 * The app's own links (trainradar://…) and the launcher shortcuts that open
 * them: used by the native screens (NativeShortcuts) and, while it is still
 * in the app, by the WebView page's plugin. Plain code, no Capacitor
 * (docs/plan-native-android.md, "Removing the WebView app's code", step 2).
 */
final class AppLinks {
    private AppLinks() {}

    /** Only the app's own links: trainradar://station|train|commute|busstop|busroute/… */
    static boolean ourLink(String url) {
        return url != null && url.matches("trainradar://(station|train|commute|busstop|busroute)/[a-z]{2}/[A-Za-z0-9._%:-]{1,80}");
    }

    static IconCompat iconFor(Context ctx, String kind) {
        int res = "train".equals(kind) ? R.drawable.ic_shortcut_train
                : "commute".equals(kind) ? R.drawable.ic_shortcut_commute
                : "busstop".equals(kind) || "busroute".equals(kind) ? R.drawable.ic_shortcut_bus
                : R.drawable.ic_shortcut_station;
        return IconCompat.createWithResource(ctx, res);
    }

    static ShortcutInfoCompat shortcut(Context ctx, String id, String label, String url, String kind) {
        Intent open = new Intent(Intent.ACTION_VIEW, Uri.parse(url), ctx, MainActivity.class);
        String text = label == null || label.isEmpty() ? "TrainRadar" : label;
        return new ShortcutInfoCompat.Builder(ctx, id)
                .setShortLabel(text.length() > 24 ? text.substring(0, 24) : text)
                .setLongLabel(text)
                .setIcon(iconFor(ctx, kind))
                .setIntent(open)
                .build();
    }
}
