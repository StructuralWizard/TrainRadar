package com.metranos.trainradar;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Chooses what a new (or reconfigured) widget shows: one of your favourite
 * stations (departures, arrivals) or trains, in the order of Favoritos, or
 * one of your saved bus stops.
 * With none saved yet, it says how to save one.
 */
public class WidgetConfigActivity extends Activity {
    private int widgetId = AppWidgetManager.INVALID_APPWIDGET_ID;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        Bundle extras = getIntent().getExtras();
        if (extras != null) widgetId = extras.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        setResult(RESULT_CANCELED, new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId));
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish();
            return;
        }
        AppWidgetManager mgr = AppWidgetManager.getInstance(this);
        String kind = ListWidget.kindOf(mgr.getAppWidgetInfo(widgetId));
        String lang = WidgetStore.lang(this);
        boolean trains = WidgetStore.TRAIN.equals(kind);
        boolean bus = WidgetStore.BUS.equals(kind);
        JSONArray favs = bus ? WidgetStore.busStops(this) : WidgetStore.favourites(this, trains ? "train" : "station");

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        box.setPadding(pad, pad, pad, pad);
        TextView title = new TextView(this);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setText(bus ? Tr.pick(lang, "¿Qué parada de autobús?", "Which bus stop?", "Que paragem de autocarro?", "どのバス停？") : trains ? Tr.pick(lang, "¿Qué tren?", "Which train?", "Que comboio?", "どの列車？") : Tr.pick(lang, "¿Qué estación?", "Which station?", "Que estação?", "どの駅？"));
        box.addView(title);
        TextView hint = new TextView(this);
        hint.setPadding(0, dp(6), 0, dp(10));
        box.addView(hint);
        if (favs.length() == 0) {
            hint.setText(bus
                    ? Tr.pick(lang, "Guarda antes una parada de autobús con ☆ Guardar en TrainRadar (modo Autobuses, Reino Unido) y vuelve a añadir el widget.", "Save a bus stop with ☆ Save in TrainRadar first (Buses mode, United Kingdom), then add the widget again.", "Guarde primeiro uma paragem de autocarro com ☆ Guardar no TrainRadar (modo Autocarros, Reino Unido) e volte a adicionar o widget.", "先に TrainRadar（バスモード、イギリス）で ☆保存 からバス停を保存し、もう一度ウィジェットを追加してください。")
                    : trains
                    ? Tr.pick(lang, "Guarda antes un tren con ☆ Guardar en TrainRadar y vuelve a añadir el widget.", "Save a train with ☆ Save in TrainRadar first, then add the widget again.", "Guarde primeiro um comboio com ☆ Guardar no TrainRadar e volte a adicionar o widget.", "先に TrainRadar で ☆保存 から列車を保存し、もう一度ウィジェットを追加してください。")
                    : Tr.pick(lang, "Guarda antes una estación con ☆ Guardar en TrainRadar y vuelve a añadir el widget.", "Save a station with ☆ Save in TrainRadar first, then add the widget again.", "Guarde primeiro uma estação com ☆ Guardar no TrainRadar e volte a adicionar o widget.", "先に TrainRadar で ☆保存 から駅を保存し、もう一度ウィジェットを追加してください。"));
            Button open = new Button(this);
            open.setText(Tr.pick(lang, "Abrir TrainRadar", "Open TrainRadar", "Abrir o TrainRadar", "TrainRadar を開く"));
            open.setOnClickListener(x -> {
                startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                finish();
            });
            box.addView(open);
        } else {
            hint.setText(Tr.pick(lang, "De tus favoritos:", "From your favourites:", "Dos seus favoritos:", "お気に入りから:"));
            for (int i = 0; i < favs.length(); i++) {
                JSONObject f = favs.optJSONObject(i);
                if (f == null) continue;
                String id = bus ? BusBoard.widgetId(f) : trains ? f.optString("number") : f.optString("id");
                if (id.isEmpty()) continue;
                String name = trains ? f.optString("label", id) : f.optString("name", id);
                String link = bus ? BusBoard.linkId(f) : "";
                Button b = new Button(this);
                b.setAllCaps(false);
                b.setText(name);
                b.setOnClickListener(x -> choose(kind, id, name, link));
                box.addView(b, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        setContentView(scroll);
    }

    private void choose(String kind, String id, String name, String link) {
        WidgetStore.setConfig(this, widgetId, kind, id, name, link);
        ListWidget.render(this, AppWidgetManager.getInstance(this), widgetId);
        WidgetsWorker.schedule(this);
        WidgetStore.prefs(this).edit().putLong("last-run", 0).apply();
        WidgetsWorker.refreshNow(this);
        setResult(RESULT_OK, new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId));
        finish();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
