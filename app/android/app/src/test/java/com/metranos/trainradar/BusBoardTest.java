package com.metranos.trainradar;

import static org.junit.Assert.assertEquals;

import java.util.List;
import org.json.JSONObject;
import org.junit.Test;

/** As web/js/buses.test.mjs (tileKeyOf, departures) and native.test.mjs (busLinkId). */
public class BusBoardTest {
    @Test
    public void theTileOfAPlace() {
        assertEquals("1023/681", BusBoard.tileKey(-0.1281, 51.508));
        assertEquals("1024/681", BusBoard.tileKey(0.01, 51.5));
    }

    @Test
    public void theNextDepartures() throws Exception {
        JSONObject board = new JSONObject("{\"r\":[[\"38\",\"Arriva\"],[\"73\",\"Stagecoach\"]],\"h\":[\"Victoria\",\"Oxford Circus\"],"
                + "\"d\":[[900,0,0,\"a\"],[1000,0,0,\"b\"],[1300,1,1,\"c\"],[1900,5,9,\"d\"],[2500,0,0,\"e\"]]}");
        List<BusBoard.Row> rows = BusBoard.rows(board, 1000, 3);
        assertEquals(3, rows.size());
        assertEquals("38", rows.get(0).route);
        assertEquals("Victoria", rows.get(0).head);
        assertEquals(1300, rows.get(1).at);
        assertEquals("Oxford Circus", rows.get(1).head);
        assertEquals("", rows.get(2).route);
        assertEquals(0, BusBoard.rows(new JSONObject("{}"), 0, 6).size());
        assertEquals(0, BusBoard.rows(null, 0, 6).size());
    }

    @Test
    public void aSavedStopForAWidgetAndItsLink() throws Exception {
        JSONObject stop = new JSONObject("{\"id\":\"490000235S\",\"name\":\"Trafalgar Square\",\"lon\":-0.12812,\"lat\":51.50801}");
        assertEquals("1023/681/490000235S", BusBoard.widgetId(stop));
        assertEquals("490000235S@-0.12812,51.50801", BusBoard.linkId(stop));
        assertEquals("", BusBoard.widgetId(new JSONObject("{\"id\":\"a/b\",\"lon\":0,\"lat\":0}")));
        assertEquals("", BusBoard.widgetId(new JSONObject("{\"id\":\"a\"}")));
    }
}
