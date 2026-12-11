package com.metranos.trainradar;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import com.metranos.trainradar.nativeapp.start.NativeStart;
import com.metranos.trainradar.nativeapp.ui.NativeMapActivity;
import com.metranos.trainradar.nativeapp.ui.NativeMapArgs;
import java.util.ArrayList;
import java.util.List;

/**
 * The app's entry (docs/plan-native-android.md, "A start with no WebView
 * page"): the launcher's icon, the app links, the widgets, the alerts and
 * the shortcuts all still come here, so nothing on a home screen changes.
 * It loads no page: it works out what was asked for, starts the native
 * map (in the map's own task) and finishes. The WebView app (ClassicActivity) opens only when the
 * native map can't, or when asked for by the tests' extra.
 */
public class MainActivity extends Activity {
    private static final String TAG = "TrainRadar";

    /** An intent's extra: open the WebView app and not the native map. Tests use it. */
    public static final String EXTRA_CLASSIC = "classic";

    /** An intent's extra: start the native map over, whatever is open ("Delete all my data"). */
    public static final String EXTRA_FRESH = "fresh";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent in = getIntent();
        boolean classic = in != null && in.getBooleanExtra(EXTRA_CLASSIC, false);
        NativeStart.StartLink link = classic ? null : link(in);
        boolean fresh = in != null && in.getBooleanExtra(EXTRA_FRESH, false);
        Intent next = classic ? null : nativeMap(link);
        if (next == null) {
            next = new Intent(this, ClassicActivity.class);
            if (in != null) {
                next.setAction(in.getAction()).setData(in.getData());
                if (in.getExtras() != null) next.putExtras(in.getExtras());
            }
        } else if (link != null || fresh) {
            // A link (or a start over): the map opens again, on what was asked for.
            next.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        } else {
            // The icon, or a widget with no link. The native map lives in its own task
            // (its taskAffinity in the manifest): when the app is open Android brings that
            // task forward as it is, and otherwise the map starts.
            next.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        startActivity(next);
        finish();
        overridePendingTransition(0, 0);
    }

    /** The link the native map opens (NativeStart.link), or null: no link, or not one it knows. */
    private NativeStart.StartLink link(Intent in) {
        try {
            Uri u = in == null || !Intent.ACTION_VIEW.equals(in.getAction()) ? null : in.getData();
            if (u == null || u.getHost() == null) return null;
            List<String> parts = new ArrayList<>();
            parts.add(u.getHost());
            parts.addAll(u.getPathSegments());
            return NativeStart.INSTANCE.link(u.getScheme(), parts);
        } catch (RuntimeException e) {
            Log.w(TAG, "link", e);
            return null;
        }
    }

    /** The native map, on [link]'s target when there is one; null when it can't open (the WebView app does). */
    private Intent nativeMap(NativeStart.StartLink link) {
        try {
            NativeMapArgs args = NativeStart.INSTANCE.args(this, link);
            Intent next = args == null ? null : NativeMapActivity.intent(this, args.toJson());
            return next == null ? null : next.putExtra(NativeMapActivity.EXTRA_FIRST, true);
        } catch (RuntimeException e) {
            Log.w(TAG, "native map", e);
            return null;
        }
    }
}
