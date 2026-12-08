package ru.nyxor.bookfetch.provider.litres

import java.time.Instant
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import org.junit.Assert.*
import org.junit.Test

class LitresRequestTimeTest {
    @Test fun explicitOffsetAndWholeSecondsMatchDocumentedFormat() {
        val instant = Instant.parse("2026-12-08T09:01:02.123456Z")
        val actual = LitresRequestTime.format(instant)
        assertEquals("2026-12-08T12:01:02+03:00", actual)
        assertEquals(instant.truncatedTo(ChronoUnit.SECONDS), OffsetDateTime.parse(actual).toInstant())
    }

    @Test fun midnightRolloverPreservesInstant() {
        val instant = Instant.parse("2026-12-08T22:59:59Z")
        val actual = LitresRequestTime.format(instant)
        assertEquals("2026-12-09T01:59:59+03:00", actual)
        assertEquals(instant, OffsetDateTime.parse(actual).toInstant())
    }
}
