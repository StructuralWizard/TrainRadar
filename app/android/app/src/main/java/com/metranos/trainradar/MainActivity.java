package com.metranos.trainradar;

import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.util.Log;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebView;
import com.getcapacitor.BridgeActivity;
import com.getcapacitor.WebViewListener;
import com.metranos.trainradar.nativeapp.start.NativeStart;
import com.metranos.trainradar.nativeapp.ui.NativeMapActivity;
import com.metranos.trainradar.nativeapp.ui.NativeMapArgs;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends BridgeActivity {
    private static final String TAG = "TrainRadar";
    /** What happened to the activity and its page, newest last: when the page
     * reloads unexpectedly (seen on the CI emulator), the smoke test prints
     * this to tell a rebuilt activity, a page load or a renderer crash apart. */
    private static final List<String> EVENTS = new ArrayList<>();
    private static int created = 0;
    private InAppUpdates updates;

    static synchronized void event(String what) {
        String line = (System.currentTimeMillis() % 1_000_000) + " " + what;
        Log.i(TAG, "lifecycle: " + line);
        EVENTS.add(line);
        if (EVENTS.size() > 40) EVENTS.remove(0);
    }

    /** The recent events, oldest first (for the smoke test's messages). */
    public static synchronized String events() {
        return String.join(" | ", EVENTS);
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(TrainRadarPlugin.class);
        registerPlugin(NativeMapPlugin.class);
        // A link the native map opens itself: the page underneath doesn't get it.
        Intent linked = savedInstanceState == null ? nativeLink(getIntent()) : null;
        if (linked != null) getIntent().setData(null);
        super.onCreate(savedInstanceState);
        event("activity created #" + (++created) + (savedInstanceState != null ? " (restored)" : ""));
        bridge.addWebViewListener(new WebViewListener() {
            @Override
            public void onPageStarted(WebView webView) {
                event("page started " + webView.getUrl());
            }

            @Override
            public boolean onRenderProcessGone(WebView webView, RenderProcessGoneDetail detail) {
                event("renderer gone, crashed=" + detail.didCrash());
                return false;
            }
        });
        updates = new InAppUpdates(this);
        if (linked != null) {
            startActivity(linked);
            event("opened a link on the native map");
        } else {
            openNativeFirst(savedInstanceState);
        }
    }

    /**
     * The native map for a train's, a station's or a bus stop's link (the
     * widgets, the alerts, the home-screen shortcuts; NativeStart.link), or
     * null: another kind of link, or the native map can't open.
     */
    private Intent nativeLink(Intent in) {
        try {
            android.net.Uri u = in == null || !Intent.ACTION_VIEW.equals(in.getAction()) ? null : in.getData();
            if (u == null || u.getHost() == null) return null;
            List<String> parts = new ArrayList<>();
            parts.add(u.getHost());
            parts.addAll(u.getPathSegments());
            NativeStart.StartLink link = NativeStart.INSTANCE.link(u.getScheme(), parts);
            NativeMapArgs args = link == null ? null : NativeStart.INSTANCE.args(this, link);
            Intent next = args == null ? null : NativeMapActivity.intent(this, args.toJson());
            return next == null ? null : next.putExtra(NativeMapActivity.EXTRA_FIRST, true);
        } catch (RuntimeException e) {
            Log.w(TAG, "native link", e);
            return null;
        }
    }

    /** The app is open already (singleTask: the native map above this page was closed by the system for the link). */
    @Override
    protected void onNewIntent(Intent intent) {
        Intent linked = nativeLink(intent);
        if (linked != null) {
            startActivity(linked);
            event("opened a link on the native map");
            // The page underneath doesn't get the link.
            super.onNewIntent(new Intent(this, MainActivity.class));
            return;
        }
        super.onNewIntent(intent);
    }

    /** An intent's extra: open this page (the "classic app") and not the native map first. Tests use it. */
    public static final String EXTRA_CLASSIC = "classic";

    /**
     * The app opens on the native map (docs/plan-native-android.md, step
     * N4; native all the time since the maintainer's decision of 10
     * December 2026): started from its icon or a widget, not from a link,
     * and not again when the screen is rebuilt. The native map works out
     * its own arguments (NativeStart). This page still loads underneath for
     * what the widgets and links go through; no screen opens it any more
     * (the "Classic app" row is gone: native only).
     */
    private void openNativeFirst(Bundle savedInstanceState) {
        if (savedInstanceState == null) openNative(getIntent());
    }

    /**
     * The app's icon (or a widget) tapped while the app is open: Android closes the
     * native map above this page (this activity is singleTask) and brings
     * the page forward. The native map opens again over it.
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        openNative(intent);
    }

    private void openNative(Intent in) {
        if (in == null) return;
        // A link (a shortcut, an alert, a list widget's row) goes to the page, which
        // hands a train or a station to the native map. Everything else opens the
        // native map: the icon, the favourites widget, the journey's notification.
        if (Intent.ACTION_VIEW.equals(in.getAction()) && in.getData() != null) return;
        try {
            if (in.getBooleanExtra(EXTRA_CLASSIC, false)) return;
            NativeMapArgs args = NativeStart.INSTANCE.args(this);
            Intent next = args == null ? null : NativeMapActivity.intent(this, args.toJson());
            if (next == null) return;
            startActivity(next.putExtra(NativeMapActivity.EXTRA_FIRST, true));
            event("opened the native map first");
        } catch (RuntimeException e) {
            // The WebView app opens as it always did.
            Log.w(TAG, "native map first", e);
        }
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        event("configuration changed in place");
    }

    @Override
    public void onResume() {
        super.onResume();
        // Google Play: a newer version for this user's track (testers first)?
        updates.check();
    }

    @Override
    public void onDestroy() {
        event("activity destroyed" + (isChangingConfigurations() ? " to be rebuilt" : ""));
        updates.close();
        super.onDestroy();
    }
}
