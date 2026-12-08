package com.metranos.trainradar;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SceneTilesTest {
    @Test
    public void tilesOfTheShownLevelAreDrawnForTheShownZoom() {
        // Google at 14.75 shows level-14 tiles stretched by 2^0.75: drawn for 14.75.
        assertEquals(0.75, SceneTiles.fractionFor(14.75, 14), 1e-9);
        assertEquals(0.0, SceneTiles.fractionFor(14.0, 14), 1e-9);
    }

    @Test
    public void otherLevelsAndTheFirstTilesAreDrawnForTheMiddle() {
        assertEquals(0.5, SceneTiles.fractionFor(14.75, 13), 1e-9);
        assertEquals(0.5, SceneTiles.fractionFor(14.75, 15), 1e-9);
        assertEquals(0.5, SceneTiles.fractionFor(Double.NaN, 14), 1e-9);
    }
}
