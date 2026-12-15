package ru.nyxor.bookfetch

object AudioTagDiagnostics {
    private const val PREFIX = "audio_tags_skipped:"
    private val known = setOf("structure","id3_header","metadata_limit","mp4_movie","mp4_meta","mp4_fragmented","mp4_top","chapter_limit","book_limit","validation","validation_protected","cover_skipped","merged_text_unreadable","merged_author_missing","merged_chapters_limit")
    data class Reason(val code: String, val count: Int, val first: Int)
    data class Report(val total: Int, val reasons: List<Reason>) {
        val skipped get() = reasons.sumOf { it.count }
    }
    fun encode(total: Int, reasons: Map<String, Pair<Int,Int>>): String {
        require(total in 1..500 && reasons.isNotEmpty())
        require(reasons.all { (code,pair) -> code in known && pair.first in 1..total && pair.second in 1..total })
        require(reasons.values.sumOf { it.first } <= total)
        return PREFIX + total + ":" + reasons.entries.joinToString(",") { (code,pair) -> code + "=" + pair.first + "=" + pair.second }
    }
    fun decode(value: String?): Report? {
        if (value == null || !value.startsWith(PREFIX) || value.length > 1024) return null
        return runCatching {
            val parts = value.removePrefix(PREFIX).split(':')
            require(parts.size == 2)
            val total = parts[0].toInt()
            val reasons = parts[1].split(',').map {
                val fields = it.split('=')
                require(fields.size == 3)
                Reason(fields[0],fields[1].toInt(),fields[2].toInt())
            }
            require(reasons.map { it.code }.distinct().size == reasons.size)
            encode(total,reasons.associate { it.code to (it.count to it.first) })
            Report(total,reasons)
        }.getOrNull()
    }
}
