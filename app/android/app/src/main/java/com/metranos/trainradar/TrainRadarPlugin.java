package com.metranos.trainradar;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.telephony.TelephonyManager;
import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.content.pm.ShortcutManagerCompat;
import androidx.core.graphics.drawable.IconCompat;
import androidx.core.location.LocationManagerCompat;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import com.google.android.gms.common.api.ResolvableApiException;
import com.google.android.gms.location.LocationRequest;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.LocationSettingsRequest;
import com.google.android.gms.location.Priority;
import com.google.android.play.core.integrity.IntegrityManager;
import com.google.android.play.core.integrity.IntegrityManagerFactory;
import com.google.android.play.core.integrity.IntegrityTokenRequest;
import com.metranos.trainradar.nativeapp.ui.NativeMapActivity;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * The app's own native bits (phase C5c), reached from web/js/native.js as
 * Capacitor.Plugins.TrainRadar: delay alerts in the background, in-app
 * notifications, the widget, and home-screen shortcuts (TrainRadar Pro: an
 * icon that opens a favourite station, train or commute, and the app icon's
 * long-press menu).
 */
@CapacitorPlugin(
        name = "TrainRadar",
        requestCodes = {TrainRadarPlugin.LOCATION_SETTINGS},
        permissions = {@Permission(alias = "notifications", strings = {Manifest.permission.POST_NOTIFICATIONS})})
public class TrainRadarPlugin extends Plugin {
    static final String WORK = "delay-alerts";

    /**
     * The phone's country, for the first map the app opens: the SIM's
     * country (where the phone's line was bought), else the mobile network's
     * (where it is now), else the language setting's region. Two-letter
     * lower-case code, or "" when none is known. Nothing leaves the phone.
     */
    @PluginMethod
    public void deviceCountry(PluginCall call) {
        String cc = "";
        try {
            TelephonyManager tm = (TelephonyManager) getContext().getSystemService(Context.TELEPHONY_SERVICE);
            if (tm != null) {
                cc = tm.getSimCountryIso();
                if (cc == null || cc.length() != 2) cc = tm.getNetworkCountryIso();
            }
        } catch (RuntimeException e) {
            cc = "";
        }
        if (cc == null || cc.length() != 2) cc = Locale.getDefault().getCountry();
        JSObject r = new JSObject();
        r.put("country", cc == null || cc.length() != 2 ? "" : cc.toLowerCase(Locale.ROOT));
        call.resolve(r);
    }

    /** Turn the 15-minute background check on or off. */
    @PluginMethod
    public void setAlerts(PluginCall call) {
        boolean on = call.getBoolean("enabled", false);
        WorkManager wm = WorkManager.getInstance(getContext());
        if (on) {
            Notifier.ensureChannel(getContext(), call.getString("lang", "es"));
            Constraints c = new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP,
                    new PeriodicWorkRequest.Builder(AlertsWorker.class, 15, TimeUnit.MINUTES).setConstraints(c).build());
        } else {
            wm.cancelUniqueWork(WORK);
        }
        call.resolve();
    }

    /** The request code of the system's "turn on device location" dialog. */
    static final int LOCATION_SETTINGS = 9471;
    /** The call waiting for that dialog's answer. */
    private PluginCall locationCall;

    private boolean locationOn() {
        LocationManager lm = (LocationManager) getContext().getSystemService(Context.LOCATION_SERVICE);
        return lm != null && LocationManagerCompat.isLocationEnabled(lm);
    }

    private void resolveLocation(PluginCall call, boolean asked) {
        JSObject r = new JSObject();
        r.put("on", locationOn());
        r.put("asked", asked);
        call.resolve(r);
    }

    /**
     * "My location" with the phone's location off: the system's dialog that
     * turns it on with one tap (Google Play services), then {on, asked}.
     * Already on, or no dialog to show (no Play services): {on} at once. The
     * app can't switch the phone's location itself; only this dialog can, and
     * only with the user's OK. No position is read here.
     */
    @PluginMethod
    public void ensureLocation(PluginCall call) {
        if (locationOn()) {
            resolveLocation(call, false);
            return;
        }
        Activity activity = getActivity();
        if (activity == null) {
            resolveLocation(call, false);
            return;
        }
        try {
            LocationSettingsRequest request = new LocationSettingsRequest.Builder()
                    .addLocationRequest(new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5000).build())
                    .build();
            LocationServices.getSettingsClient(activity).checkLocationSettings(request)
                    .addOnSuccessListener(x -> resolveLocation(call, false))
                    .addOnFailureListener(e -> {
                        if (!(e instanceof ResolvableApiException)) {
                            resolveLocation(call, false);
                            return;
                        }
                        try {
                            locationCall = call;
                            ((ResolvableApiException) e).startResolutionForResult(activity, LOCATION_SETTINGS);
                        } catch (Exception sendFailed) {
                            locationCall = null;
                            resolveLocation(call, false);
                        }
                    });
        } catch (Exception e) {
            resolveLocation(call, false);
        }
    }

    /** The dialog's answer: OK (location now on) or "No, thanks". */
    @Override
    protected void handleOnActivityResult(int requestCode, int resultCode, Intent data) {
        super.handleOnActivityResult(requestCode, resultCode, data);
        if (requestCode != LOCATION_SETTINGS || locationCall == null) return;
        PluginCall call = locationCall;
        locationCall = null;
        resolveLocation(call, true);
    }

    /**
     * A journey under way: starts the service that says "get off" before
     * each stop to get off at (TripService), from the trip the app made
     * ({legs: [{name, lat, lon, arr, near, title, text}], ongoing}).
     * Resolves {started}; false with {reason: "location"} when the app
     * may not read the position yet ("My location" asks for it), or
     * "trip" when there is nothing to follow.
     */
    @PluginMethod
    public void startTrip(PluginCall call) {
        JSObject r = new JSObject();
        String trip = call.getString("trip", "");
        if (TripRules.parse(trip) == null) {
            r.put("started", false);
            r.put("reason", "trip");
        } else if (!TripService.canLocate(getContext())) {
            r.put("started", false);
            r.put("reason", "location");
        } else {
            try {
                TripService.start(getContext(), trip);
                r.put("started", true);
            } catch (Exception e) {
                r.put("started", false);
                r.put("reason", "system");
            }
        }
        call.resolve(r);
    }

    /** The journey is over, or was stopped in the app. */
    @PluginMethod
    public void stopTrip(PluginCall call) {
        TripService.stop(getContext());
        call.resolve();
    }

    /** Ask for permission to notify (Android 13+); resolves {granted}. */
    @PluginMethod
    public void requestNotifications(PluginCall call) {
        if (Build.VERSION.SDK_INT < 33 || getPermissionState("notifications") == PermissionState.GRANTED) {
            JSObject r = new JSObject();
            r.put("granted", true);
            call.resolve(r);
            return;
        }
        requestPermissionForAlias("notifications", call, "notificationsResult");
    }

    @PermissionCallback
    private void notificationsResult(PluginCall call) {
        JSObject r = new JSObject();
        r.put("granted", getPermissionState("notifications") == PermissionState.GRANTED);
        call.resolve(r);
    }

    /** A notification from the app while it is open (live alerts). */
    @PluginMethod
    public void notify(PluginCall call) {
        Notifier.show(getContext(), call.getString("trainNo", ""), call.getString("title", ""), call.getString("body", ""));
        call.resolve();
    }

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

    /** Ask the launcher for a home-screen icon; resolves {pinned}. */
    @PluginMethod
    public void pinShortcut(PluginCall call) {
        Context ctx = getContext();
        String url = call.getString("url", "");
        String id = call.getString("id", "");
        JSObject r = new JSObject();
        if (!ourLink(url) || id.isEmpty() || !ShortcutManagerCompat.isRequestPinShortcutSupported(ctx)) {
            r.put("pinned", false);
            call.resolve(r);
            return;
        }
        boolean ok = ShortcutManagerCompat.requestPinShortcut(ctx,
                shortcut(ctx, id, call.getString("label", ""), url, call.getString("kind", "station")), null);
        r.put("pinned", ok);
        call.resolve(r);
    }

    /**
     * The home-screen icons the user has pinned now (their ids): the free
     * edition allows one, Pro any number. Removing an icon from the launcher
     * frees the free one.
     */
    @PluginMethod
    public void pinnedShortcuts(PluginCall call) {
        JSArray ids = new JSArray();
        try {
            for (ShortcutInfoCompat s : ShortcutManagerCompat.getShortcuts(getContext(), ShortcutManagerCompat.FLAG_MATCH_PINNED)) {
                ids.put(s.getId());
            }
        } catch (RuntimeException e) {
            // Unknown: the app then lets the user pin (it never blocks on an error).
        }
        JSObject r = new JSObject();
        r.put("ids", ids);
        call.resolve(r);
    }

    /** The app icon's long-press menu: up to four favourites ([] clears it). */
    @PluginMethod
    public void setShortcuts(PluginCall call) {
        Context ctx = getContext();
        JSArray items = call.getArray("items", new JSArray());
        List<ShortcutInfoCompat> list = new ArrayList<>();
        int max = Math.min(4, ShortcutManagerCompat.getMaxShortcutCountPerActivity(ctx));
        for (int i = 0; i < items.length() && list.size() < max; i++) {
            JSONObject o = items.optJSONObject(i);
            if (o == null || !ourLink(o.optString("url")) || o.optString("id").isEmpty()) continue;
            list.add(shortcut(ctx, o.optString("id"), o.optString("label"), o.optString("url"), o.optString("kind")));
        }
        try {
            ShortcutManagerCompat.setDynamicShortcuts(ctx, list);
        } catch (RuntimeException e) {
            // Rate-limited by the launcher: the next change tries again.
        }
        call.resolve();
    }

    /**
     * The native app's first screen (docs/plan-native-android.md, step N0),
     * from More when "Native app (preview)" is on: Google's map with the
     * live trains. `live` is the feeds' base from the web bundle (an https
     * URL, or "rt/" for the feeds bundled in a test build), `status` whether
     * it has the live bucket's status.json, `lang` the app's language.
     */
    @PluginMethod
    public void openNativeMap(PluginCall call) {
        Activity activity = getActivity();
        Intent intent = activity == null ? null : NativeMapActivity.intent(activity,
                call.getString("live", ""), Boolean.TRUE.equals(call.getBoolean("status", false)), call.getString("lang", "es"));
        if (intent == null) {
            call.reject("live");
            return;
        }
        activity.startActivity(intent);
        call.resolve();
    }

    /** Redraw the widgets (favourites, Pro or the language changed). */
    @PluginMethod
    public void refreshWidget(PluginCall call) {
        Widget.refreshSoon(getContext());
        ListWidget.renderAll(getContext());
        if (!ListWidget.allIds(getContext()).isEmpty()) WidgetsWorker.refreshIfStale(getContext());
        call.resolve();
    }

    /**
     * A Google Play Integrity token for a travellers' report (web/js/reports.js):
     * proof to backend-reports that the request comes from this app, installed
     * from Google Play, on a real phone. The nonce is a hash of the report, so
     * the token can't be reused for another. Only sent when the user reports.
     */
    @PluginMethod
    public void integrityToken(PluginCall call) {
        String nonce = call.getString("nonce", "");
        if (nonce == null || nonce.length() < 16 || nonce.length() > 500) {
            call.reject("nonce");
            return;
        }
        IntegrityManager manager = IntegrityManagerFactory.create(getContext());
        manager.requestIntegrityToken(IntegrityTokenRequest.builder().setNonce(nonce).build())
                .addOnSuccessListener(r -> {
                    JSObject o = new JSObject();
                    o.put("token", r.token());
                    call.resolve(o);
                })
                .addOnFailureListener(e -> call.reject("integrity"));
    }
}
