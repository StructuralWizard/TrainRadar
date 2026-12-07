package com.metranos.trainradar;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * A journey under way (docs/uk-multimodal/PLAN.md, M3): while it runs, an
 * ongoing notification says the stop to get off at, and a second one, with
 * sound and vibration, says "get off" as the phone nears that stop (or, with
 * no position, two minutes before the timetable's arrival). TripRules
 * decides when.
 *
 * A foreground service of type "location", started from the app's
 * "Start" on a journey while the app is on screen. The position is read
 * here, compared with the stops of the journey, and kept nowhere: nothing
 * about it leaves the device. It stops with the journey's last stop, the
 * notification's "Stop", the app's "Stop", or two hours after the last
 * arrival.
 */
public class TripService extends Service {
    static final String ACTION_START = "com.metranos.trainradar.TRIP_START";
    static final String ACTION_STOP = "com.metranos.trainradar.TRIP_STOP";
    static final String EXTRA_TRIP = "trip";
    static final String CH_ONGOING = "trip";
    static final String CH_ALERT = "getoff";
    static final int ID_ONGOING = 7301;
    static final int ID_ALERT = 7302;
    static final long TICK_MS = 20_000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::check;
    private JSONObject trip;
    private JSONArray legs;
    private int next;
    private boolean hasFix;
    private double lat;
    private double lon;
    private long fixS;
    private LocationManager locations;
    private final LocationListener listener = new LocationListener() {
        @Override
        public void onLocationChanged(@NonNull Location l) {
            hasFix = true;
            lat = l.getLatitude();
            lon = l.getLongitude();
            fixS = System.currentTimeMillis() / 1000;
            check();
        }

        @Override
        public void onProviderEnabled(@NonNull String provider) {}

        @Override
        public void onProviderDisabled(@NonNull String provider) {}

        @Override
        public void onStatusChanged(String provider, int status, android.os.Bundle extras) {}
    };

    /** Whether the app may read the position (asked by "My location"). */
    static boolean canLocate(Context ctx) {
        return ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static void start(Context ctx, String tripJson) {
        Intent i = new Intent(ctx, TripService.class).setAction(ACTION_START).putExtra(EXTRA_TRIP, tripJson);
        ContextCompat.startForegroundService(ctx, i);
    }

    static void stop(Context ctx) {
        ctx.stopService(new Intent(ctx, TripService.class));
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            finish();
            return START_NOT_STICKY;
        }
        JSONObject t = intent == null ? null : TripRules.parse(intent.getStringExtra(EXTRA_TRIP));
        if (t == null || !canLocate(this)) {
            // Nothing to follow, or no leave to read the position (a
            // location service may not start without it): not started.
            finish();
            return START_NOT_STICKY;
        }
        trip = t;
        legs = t.optJSONArray("legs");
        next = 0;
        hasFix = false;
        channels();
        try {
            ServiceCompat.startForeground(this, ID_ONGOING, ongoing(),
                    Build.VERSION.SDK_INT >= 29 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : 0);
        } catch (Exception e) {
            // Refused by the system (started from the background, say).
            finish();
            return START_NOT_STICKY;
        }
        listen();
        handler.removeCallbacks(tick);
        handler.postDelayed(tick, TICK_MS);
        return START_NOT_STICKY;
    }

    private void channels() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        String lang = WidgetStore.lang(this);
        if (nm.getNotificationChannel(CH_ONGOING) == null) {
            nm.createNotificationChannel(new NotificationChannel(CH_ONGOING,
                    Tr.pick(lang, "Viaje en curso", "Journey under way", "Viagem em curso", "移動中の経路"), NotificationManager.IMPORTANCE_LOW));
        }
        if (nm.getNotificationChannel(CH_ALERT) == null) {
            NotificationChannel c = new NotificationChannel(CH_ALERT,
                    Tr.pick(lang, "Aviso para bajar", "Time to get off", "Aviso para sair", "降車のお知らせ"), NotificationManager.IMPORTANCE_HIGH);
            c.enableVibration(true);
            c.setVibrationPattern(new long[] {0, 500, 250, 500, 250, 800});
            nm.createNotificationChannel(c);
        }
    }

    private PendingIntent openApp() {
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, ID_ONGOING, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** "On the way · Get off at X", with "Stop". */
    private Notification ongoing() {
        JSONObject leg = legs.optJSONObject(Math.min(next, legs.length() - 1));
        String lang = WidgetStore.lang(this);
        PendingIntent stop = PendingIntent.getService(this, ID_ONGOING + 1,
                new Intent(this, TripService.class).setAction(ACTION_STOP), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this, CH_ONGOING)
                .setSmallIcon(R.drawable.ic_stat_train)
                .setContentTitle(trip.optString("ongoing", "TrainRadar"))
                .setContentText(leg == null ? "" : leg.optString("title"))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp())
                .addAction(0, Tr.pick(lang, "Terminar", "Stop", "Terminar", "終了"), stop)
                .build();
    }

    private void listen() {
        locations = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        if (locations == null) return;
        for (String provider : new String[] {LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            try {
                if (locations.isProviderEnabled(provider)) locations.requestLocationUpdates(provider, 10_000, 25, listener, Looper.getMainLooper());
            } catch (SecurityException | IllegalArgumentException e) {
                // no leave, or no such provider on this phone: the clock alone
            }
        }
    }

    /** Is it time to say "get off"? Then the next leg, or the end. */
    private void check() {
        handler.removeCallbacks(tick);
        if (legs == null) return;
        long now = System.currentTimeMillis() / 1000;
        while (next < legs.length() && TripRules.due(legs.optJSONObject(next), now, hasFix, lat, lon, fixS)) {
            alert(legs.optJSONObject(next));
            next += 1;
        }
        if (TripRules.over(legs, next, now)) {
            finish();
            return;
        }
        try {
            NotificationManagerCompat.from(this).notify(ID_ONGOING, ongoing());
        } catch (SecurityException e) {
            // notifications switched off: the service still runs
        }
        handler.postDelayed(tick, TICK_MS);
    }

    private void alert(JSONObject leg) {
        if (leg == null) return;
        Notification n = new NotificationCompat.Builder(this, CH_ALERT)
                .setSmallIcon(R.drawable.ic_stat_train)
                .setContentTitle(leg.optString("title"))
                .setContentText(leg.optString("text"))
                .setStyle(new NotificationCompat.BigTextStyle().bigText(leg.optString("text")))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVibrate(new long[] {0, 500, 250, 500, 250, 800})
                .setDefaults(NotificationCompat.DEFAULT_SOUND)
                .setContentIntent(openApp())
                .setAutoCancel(true)
                .build();
        try {
            NotificationManagerCompat.from(this).notify(ID_ALERT + next, n);
        } catch (SecurityException e) {
            // notifications switched off
        }
    }

    private void finish() {
        handler.removeCallbacks(tick);
        if (locations != null) {
            try {
                locations.removeUpdates(listener);
            } catch (Exception ignored) {
                // already gone
            }
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(tick);
        if (locations != null) {
            try {
                locations.removeUpdates(listener);
            } catch (Exception ignored) {
                // already gone
            }
        }
        super.onDestroy();
    }
}
