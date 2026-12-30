package ru.nyxor.bookfetch

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/** One flat, ordered ID3v2.3/2.4 table. Times refer to the playable PCM timeline. */
data class Id3Chapters(val markers: List<AudioTags.ChapterMarker>, val endMs: Long) {
    companion object {
        fun read(source: File, check: () -> Unit): Id3Chapters = RandomAccessFile(source, "r").use { file ->
            check()
            valid(file.length() >= 10)
            val header = file.readInt()
            val version = header and 255
            valid(header ushr 8 == 0x494433 && version in 3..4)
            valid(file.readUnsignedShort() == 0) // revision 0, no unsync, extended header or footer
            val size = syncSize(file.readInt())
            valid(size in 1..4*1024*1024 && file.length() >= 10L + size + 4)
            val data = ByteArray(size).also { file.readFully(it) }
            valid(file.readInt() ushr 8 != 0x494433) // no stacked tags
            Reader(version, check).parse(ByteBuffer.wrap(data))
        }

        private fun invalid(): Nothing = throw EpubFailure("audio_chapters_missing_or_invalid")
        private fun valid(condition: Boolean) { if (!condition) invalid() }
        private fun syncSize(raw: Int): Int {
            valid(raw and 0x80808080.toInt() == 0)
            return ((raw ushr 24) shl 21) or ((raw ushr 16 and 127) shl 14) or
                ((raw ushr 8 and 127) shl 7) or (raw and 127)
        }
    }

    private data class Chapter(val start: Long, val end: Long, val title: String)

    private class Reader(val version: Int, val check: () -> Unit) {
        private var frameCount = 0

        private fun frames(data: ByteBuffer, nested: Boolean = false, visit: (String, ByteBuffer) -> Unit) {
            while (data.hasRemaining()) {
                check()
                if (data.get(data.position()).toInt() == 0) {
                    valid(!nested)
                    while (data.hasRemaining()) valid(data.get().toInt() == 0)
                    break
                }
                valid(data.remaining() >= 10 && ++frameCount <= 10000)
                val id = ByteArray(4).also { data.get(it) }.toString(Charsets.ISO_8859_1)
                valid(id.all { it in 'A'..'Z' || it in '0'..'9' })
                val size = if (version == 4) syncSize(data.int) else data.int
                valid(data.short.toInt() == 0 && size in 1..data.remaining())
                valid(!nested || (id != "CHAP" && id != "CTOC"))
                val body = data.slice()
                body.limit(size)
                visit(id, body)
                data.position(data.position() + size)
            }
        }

        private fun elementId(data: ByteBuffer): String {
            val id = StringBuilder()
            while (data.hasRemaining()) {
                val ch = data.get().toInt() and 255
                if (ch == 0) return id.toString().takeIf { it.isNotBlank() } ?: invalid()
                valid(id.length < 255 && !ch.toChar().isISOControl())
                id.append(ch.toChar())
            }
            invalid()
        }

        private fun title(data: ByteBuffer): String {
            valid(data.remaining() in 2..1203)
            val charset = when (data.get().toInt()) {
                0 -> Charsets.ISO_8859_1
                1 -> {
                    valid(data.remaining() >= 2 && (data.getShort(data.position()).toInt() and 65535) in setOf(0xfeff,0xfffe))
                    Charsets.UTF_16
                }
                2 -> if (version == 4) Charsets.UTF_16BE else invalid()
                3 -> if (version == 4) Charsets.UTF_8 else invalid()
                else -> invalid()
            }
            val text = try { charset.newDecoder().decode(data).toString().removeSuffix("\u0000").trim() }
                catch (_: CharacterCodingException) { invalid() }
            valid(text.length in 1..300 && text.none { it.isISOControl() || it == '\uFFFD' })
            return text
        }

        fun parse(tag: ByteBuffer): Id3Chapters {
            val chapters = mutableMapOf<String, Chapter>()
            var root: String? = null
            var order = emptyList<String>()
            frames(tag) { kind, body ->
                when (kind) {
                    "CTOC" -> {
                        valid(root == null)
                        root = elementId(body)
                        valid(body.remaining() >= 2 && body.get().toInt() == 3) // top level, ordered
                        order = List(body.get().toInt() and 255) { elementId(body) }
                        valid(order.isNotEmpty() && order.distinct().size == order.size)
                        frames(body, nested = true) { _, _ -> }
                    }
                    "CHAP" -> {
                        val id = elementId(body)
                        valid(id !in chapters && chapters.size < 255 && body.remaining() >= 16)
                        val start = body.int.toLong() and 0xffffffffL
                        val end = body.int.toLong() and 0xffffffffL
                        valid(start < end && end != 0xffffffffL && body.long == -1L)
                        var name: String? = null
                        frames(body, nested = true) { field, value ->
                            if (field == "TIT2") {
                                valid(name == null)
                                name = title(value)
                            }
                        }
                        chapters[id] = Chapter(start, end, name ?: invalid())
                    }
                }
            }
            val tocId = root ?: invalid()
            valid(tocId !in chapters && order.size == chapters.size)
            var cursor = 0L
            val markers = order.map {
                val chapter = chapters[it] ?: invalid()
                valid(chapter.start == cursor)
                cursor = chapter.end
                AudioTags.ChapterMarker(chapter.start * 1000, chapter.title)
            }
            return Id3Chapters(markers, cursor)
        }
    }
}
