package ru.nyxor.bookfetch

import java.util.Locale

/** Pure relative export naming. No filesystem access or publication side effects. */
object ExportPathTemplate {
    val variables = setOf("author","title","series","series_index","narrator","publisher","year",
        "provider","chapter_number","chapter_title","episode_number","episode_title")
    private val token = Regex("\\{([a-z_]+)\\}")
    private val forbidden = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
    private val reserved = Regex("(?i)^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?$")
    private const val maxBytes = 180
    data class Result(val folders: List<String>, val fileName: String)

    private fun validateSegment(segment: String) {
        require(segment.isNotBlank() && segment != "." && segment != "..")
        require(!forbidden.containsMatchIn(segment))
        require(!segment.endsWith('.') && !segment.endsWith(' '))
        require(!reserved.matches(segment))
    }

    private fun validateTemplate(segment: String) {
        val literal = token.replace(segment, "X")
        require('{' !in literal && '}' !in literal)
        require(token.findAll(segment).all { it.groupValues[1] in variables })
        validateSegment(literal)
    }

    private fun truncate(value: String, limit: Int): String {
        val out = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < value.length) {
            val cp = value.codePointAt(i)
            val part = String(Character.toChars(cp))
            val size = part.toByteArray(Charsets.UTF_8).size
            if (bytes + size > limit) break
            out.append(part)
            bytes += size
            i += Character.charCount(cp)
        }
        return out.toString().trimEnd(' ', '.')
    }

    private fun safeValue(value: String): String =
        forbidden.replace(value, "_").replace('{','_').replace('}','_').trim().trimEnd('.',' ')

    private fun render(segment: String, values: Map<String,String>): String? {
        validateTemplate(segment)
        // Missing metadata omits the entire optional folder or name segment.
        if (token.findAll(segment).any { safeValue(values[it.groupValues[1]].orEmpty()).isBlank() }) return null
        val rendered = truncate(token.replace(segment) { safeValue(values[it.groupValues[1]].orEmpty()) }, maxBytes)
        validateSegment(rendered)
        return rendered
    }

    fun resolve(folderTemplate: String, nameTemplate: String, values: Map<String,String>,
        extension: String, fallback: String): Result {
        require(folderTemplate.length <= 2048 && nameTemplate.length <= 512)
        require(extension.matches(Regex("[a-zA-Z0-9]{1,10}(?:\\.[a-zA-Z0-9]{1,10})?")))
        require(folderTemplate.isEmpty() || !folderTemplate.startsWith('/') && !folderTemplate.endsWith('/'))
        val segments = if (folderTemplate.isEmpty()) emptyList() else folderTemplate.split('/')
        require(segments.size <= 12)
        val folders = segments.mapNotNull { render(it, values) }
        validateTemplate(nameTemplate)
        val base = render(nameTemplate, values) ?: truncate(safeValue(fallback),maxBytes)
        validateSegment(base)
        val file = base + "." + extension.lowercase(Locale.ROOT)
        validateSegment(file)
        return Result(folders,file)
    }
}
