package ru.nyxor.bookfetch

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Locale

internal enum class DownloadSizeUnit { BYTE, KB, MB, GB, TB, PB, EB }
internal data class FormattedDownloadSize(val number: String, val unit: DownloadSizeUnit)

/** Decimal storage units (1 KB = 1000 bytes); persisted values remain exact bytes. */
internal fun formatDownloadSize(bytes: Long, locale: Locale): FormattedDownloadSize {
    var value = BigDecimal.valueOf(bytes.coerceAtLeast(0))
    val base = BigDecimal.valueOf(1000)
    var unit = 0
    while (unit < DownloadSizeUnit.entries.lastIndex &&
        value.setScale(2, RoundingMode.HALF_UP) >= base) {
        value = value.divide(base)
        unit++
    }
    val formatter = NumberFormat.getNumberInstance(locale).apply {
        isGroupingUsed = false
        minimumFractionDigits = 0
        maximumFractionDigits = if (unit == 0) 0 else 2
        roundingMode = RoundingMode.HALF_UP
    }
    return FormattedDownloadSize(formatter.format(value), DownloadSizeUnit.entries[unit])
}
