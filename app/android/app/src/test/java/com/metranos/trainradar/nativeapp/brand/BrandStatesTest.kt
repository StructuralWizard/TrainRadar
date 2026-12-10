package com.metranos.trainradar.nativeapp.brand

import com.metranos.trainradar.R
import org.junit.Assert.assertEquals
import org.junit.Test

class BrandStatesTest {
    @Test
    fun radiPingsOnlyWhenLoadingTakesOverASecond() {
        assertEquals(MapState.NONE, BrandStates.mapState(loading = true, offline = false, failed = false, loadingForMs = 999))
        assertEquals(MapState.PINGING, BrandStates.mapState(loading = true, offline = false, failed = false, loadingForMs = 1_000))
        assertEquals(MapState.NONE, BrandStates.mapState(loading = false, offline = false, failed = false, loadingForMs = 5_000))
    }

    @Test
    fun offlineWinsOverLoading() {
        assertEquals(MapState.OFFLINE, BrandStates.mapState(loading = true, offline = true, failed = false, loadingForMs = 5_000))
        assertEquals(MapState.OFFLINE, BrandStates.mapState(loading = false, offline = false, failed = true, loadingForMs = 0))
    }

    @Test
    fun eachStateHasItsRadiOnBlue() {
        assertEquals(R.drawable.radi_pinging_blue, BrandStates.drawing(MapState.PINGING))
        assertEquals(R.drawable.radi_offline_blue, BrandStates.drawing(MapState.OFFLINE))
    }
}
