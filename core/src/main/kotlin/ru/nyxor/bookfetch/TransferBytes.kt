package ru.nyxor.bookfetch

import java.io.File

/** Byte counts are signed Longs, not an application download quota. */
object TransferBytes {
    fun add(current: Long, increment: Long): Long {
        require(current >= 0 && increment >= 0 && increment <= Long.MAX_VALUE-current)
        return current+increment
    }

    fun sum(sizes: Iterable<Long>): Long = sizes.fold(0L, ::add)

    /** Reject inconsistent Content-Length and integer overflow, not large files. */
    fun advance(current: Long, increment: Int, expected: Long?, invalidCode: String): Long {
        if (current < 0 || increment < 0 || increment.toLong() > Long.MAX_VALUE-current ||
            (expected != null && (expected < current || increment.toLong() > expected-current)))
            throw EpubFailure(invalidCode)
        return current+increment
    }

    /** Best-effort preflight for the known remaining bytes in private staging.
     * Space can change concurrently; actual write errors still take precedence. */
    fun requireSpace(file: File, remaining: Long?) {
        if (remaining == null || remaining <= 0) return
        val directory = file.parentFile ?: return
        if (directory.isDirectory && remaining > directory.usableSpace)
            throw EpubFailure("storage_full")
    }

    /** Streamed ZIP validation must reject disproportionate expansion. Scale
     * the allowance with compressed archive size instead of capping books
     * at 300 MiB. Keep the former floor for small text-heavy EPUBs. */
    fun expandedBudget(archiveBytes: Long): Long {
        require(archiveBytes > 0)
        val scaled = if (archiveBytes > Long.MAX_VALUE/100) Long.MAX_VALUE else archiveBytes*100
        return maxOf(300L*1024*1024,scaled)
    }
}
