package com.metranos.trainradar;

import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.util.Log;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebView;
import com.getcapacitor.BridgeActivity;
import com.getcapacitor.WebViewListener;
import java.util.ArrayList;
import java.util.List;

/**
 * The WebView app (Capacitor's page). Since the start with no WebView page
 * (docs/plan-native-android.md) it is not what the launcher opens:
 * MainActivity starts the native map, and this only when the native map
 * can't open, and in the WebView app's own tests.
 */
public class ClassicActivity extends BridgeActivity {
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
