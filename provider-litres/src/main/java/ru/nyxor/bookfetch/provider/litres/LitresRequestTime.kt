package ru.nyxor.bookfetch.provider.litres

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** ISO-8601 with explicit numeric offset and whole seconds, as in CataLit examples. */
internal object LitresRequestTime {
    private val format = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssxxx", Locale.ROOT)
    private val offset = ZoneOffset.ofHours(3)

    fun format(instant: Instant = Instant.now()): String =
        format.format(instant.atOffset(offset))
}
