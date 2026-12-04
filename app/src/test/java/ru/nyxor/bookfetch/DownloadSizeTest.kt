package ru.nyxor.bookfetch

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadSizeTest {
    private val ru = Locale.forLanguageTag("ru-RU")

    @Test fun smallValuesAndUnits() {
        assertEquals(FormattedDownloadSize("0", DownloadSizeUnit.BYTE), formatDownloadSize(0, ru))
        assertEquals(FormattedDownloadSize("999", DownloadSizeUnit.BYTE), formatDownloadSize(999, ru))
        assertEquals(FormattedDownloadSize("1", DownloadSizeUnit.KB), formatDownloadSize(1000, ru))
        assertEquals(FormattedDownloadSize("850", DownloadSizeUnit.KB), formatDownloadSize(850000, ru))
    }

    @Test fun localeAndLargeFiles() {
        assertEquals(FormattedDownloadSize("1,7", DownloadSizeUnit.MB), formatDownloadSize(1703104, ru))
        assertEquals(FormattedDownloadSize("1.7", DownloadSizeUnit.MB), formatDownloadSize(1703104, Locale.US))
        assertEquals(FormattedDownloadSize("2,35", DownloadSizeUnit.GB), formatDownloadSize(2350000000L, ru))
    }

    @Test fun roundingAtUnitBoundaryAndLongRange() {
        assertEquals(FormattedDownloadSize("1", DownloadSizeUnit.MB), formatDownloadSize(999999, ru))
        assertEquals(FormattedDownloadSize("9,22", DownloadSizeUnit.EB), formatDownloadSize(Long.MAX_VALUE, ru))
        assertEquals(FormattedDownloadSize("0", DownloadSizeUnit.BYTE), formatDownloadSize(-1, ru))
    }
}
