package com.metranos.trainradar;

/** TrainRadar Pro widget, a bus stop's next buses: see ListWidget. */
public class BusStopWidget extends ListWidget {
    @Override
    String kind() {
        return WidgetStore.BUS;
    }
}
