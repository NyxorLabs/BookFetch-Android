package ru.nyxor.bookfetch

import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogDiagnosticsTest {
    @Test fun distinguishesNetworkRateAndOtherFailures() {
        assertEquals(CatalogProbeResult.NETWORK, catalogProbeFailure("network"))
        assertEquals(CatalogProbeResult.RATE, catalogProbeFailure("rate"))
        assertEquals(CatalogProbeResult.UNAVAILABLE, catalogProbeFailure("invalid"))
        assertEquals(CatalogProbeResult.UNAVAILABLE, catalogProbeFailure("unavailable"))
        assertEquals(CatalogProbeResult.UNAVAILABLE, catalogProbeFailure("unknown"))
    }
}
