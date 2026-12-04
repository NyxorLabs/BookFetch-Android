package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class NotificationProgressTest {
    @Test fun indeterminateWhenTotalUnknown() {
        assertNull(notificationPercent(12, null))
        assertNull(notificationPercent(12, 0))
    }
    @Test fun percentClampsAndHandlesLargeCounters() {
        assertEquals(65, notificationPercent(650, 1000))
        assertEquals(0, notificationPercent(-1, 1000))
        assertEquals(100, notificationPercent(1200, 1000))
        assertEquals(100, notificationPercent(Long.MAX_VALUE, Long.MAX_VALUE))
    }
}
