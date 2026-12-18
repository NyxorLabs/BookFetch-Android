package ru.nyxor.bookfetch

import java.util.Locale

/** Publication names only: never rename private staged media or change cache keys. */
object AudioExportNaming {
    data class Plan(val folders:List<String>,val names:List<String>)

    fun plan(snapshot:ExportJobSnapshot, extensions:List<String>,merged:Boolean,
        chapterTitles:List<String?> = emptyList()):Plan {
        require(snapshot.rule.custom)
        require(extensions.size in 1..AudioLimits.MAX_CHAPTERS)
        require(!merged || extensions.size==1)
        require(extensions.all { it in setOf("mp3","m4a","m4b") && (merged || it!="m4b") })
        require(chapterTitles.isEmpty() || !merged && chapterTitles.size==extensions.size)
        val rule=snapshot.rule
        val values=snapshot.metadata
        val fallback=values["title"]?.takeIf { it.isNotBlank() } ?: "Book"
        val base=ExportPathTemplate.resolve(rule.folders,"{title}",values,"mp3",fallback)
        // Audio groups always need an isolated directory for exact receipt ownership,
        // sidecars and safe rollback. The final template segment is the group directory.
        val folders=base.folders.ifEmpty { listOf(base.fileName.removeSuffix(".mp3")) }
        val occupied=mutableSetOf("cover.jpg","metadata.json")
        val names=extensions.mapIndexed { i,ext ->
            val number=(i+1).toString().padStart(maxOf(2,extensions.size.toString().length),'0')
            val chapterValues=if(merged) values else values+mapOf("chapter_number" to number)+
                (chapterTitles.getOrNull(i)?.takeIf { it.isNotBlank() }?.let { mapOf("chapter_title" to it) } ?: emptyMap())
            val requested=ExportPathTemplate.resolve("",if(merged)rule.name else rule.chapterName,
                chapterValues,ext,if(merged)fallback else number).fileName
            SingleFileNames.available(requested,occupied).also { occupied.add(it) }
        }
        return Plan(folders,names)
    }

    /** Accept published custom names without weakening private staging validation. */
    fun isPublishedName(name:String):Boolean {
        val ext=name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if(ext !in setOf("mp3","m4a","m4b")) return false
        return name.length in 5..240 && name.substringBeforeLast('.').isNotBlank() &&
            name.none { it.isISOControl() || it in "/\\:*?\"<>|" } &&
            !name.startsWith('.') && !name.endsWith(' ')
    }
}
