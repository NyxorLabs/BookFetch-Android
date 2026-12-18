package ru.nyxor.bookfetch

import org.json.JSONObject
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.BookReference

/** Immutable input to publication, persisted with the queue row. Null legacy rows
 * deliberately retain their old runtime destination behavior. No credentials or URLs. */
data class ExportJobSnapshot(
    val root: String?,
    val rule: ExportRule,
    val metadata: Map<String,String>
) {
    fun encode(): String = JSONObject().apply {
        put("version",1)
        put("root",root ?: JSONObject.NULL)
        put("custom",rule.custom)
        put("folders",rule.folders)
        put("name",rule.name)
        put("chapter",rule.chapterName)
        put("metadata",JSONObject(metadata))
    }.toString()

    companion object {
        fun capture(prefs:ExportPreferences,generalRoot:String?,book:BookReference):ExportJobSnapshot {
            val slot=when(book.kind) {
                BookKind.TEXT,BookKind.SERIAL -> ExportSlot.BOOK
                BookKind.AUDIO -> ExportSlot.AUDIO
                BookKind.COMIC -> ExportSlot.COMIC
                else -> throw IllegalArgumentException("Unsupported export kind")
            }
            val rule=prefs.effective(slot).copy(root=null)
            rule.validate()
            val series=book.relatedSeries.distinctBy { it.id }.singleOrNull()
            val metadata=buildMap {
                put("title",book.title)
                put("provider",book.providerId)
                put("author",book.authors.filter { it.isNotBlank() }.joinToString(", "))
                put("narrator",book.narrators.filter { it.isNotBlank() }.joinToString(", "))
                book.publisher?.let { put("publisher",it) }
                series?.title?.let { put("series",it) }
                series?.position?.let { put("series_index",it.toString()) }
                // Do not infer publication year from unrelated or unparsed dates.
                book.metadata.publicationDate?.takeIf { it.matches(Regex("[0-9]{4}(?:-[0-9]{2}(?:-[0-9]{2})?)?")) }
                    ?.let { put("year",it.take(4)) }
            }.filterValues { it.isNotBlank() }
            return ExportJobSnapshot(prefs.rootFor(slot,generalRoot),rule,metadata)
        }

        fun decode(raw:String):ExportJobSnapshot {
            val json=JSONObject(raw)
            require(json.getInt("version")==1 && json.has("root"))
            val root=if(json.isNull("root")) null else json.getString("root")
            require(root==null || root.startsWith("content://"))
            val rule=ExportRule(json.getBoolean("custom"),json.getString("folders"),
                json.getString("name"),json.getString("chapter"))
            rule.validate()
            val values=json.getJSONObject("metadata")
            val metadata=values.keys().asSequence().associateWith { key ->
                require(key in ExportPathTemplate.variables)
                values.getString(key)
            }
            return ExportJobSnapshot(root,rule,metadata)
        }
    }
}
