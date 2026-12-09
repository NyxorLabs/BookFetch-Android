package ru.nyxor.bookfetch

import java.util.Locale

/** Reserve the counter before the extension ourselves. Providers may not know
 * the MIME-to-extension mapping of CBZ and can otherwise append it at the end. */
object SingleFileNames {
    private const val MAX_INDEX = 9999
    private fun split(name: String): Pair<String,String> {
        val dot=if(name.endsWith(".fb2.zip",ignoreCase=true))
            name.length-".fb2.zip".length else name.lastIndexOf('.')
        if(dot<=0 || dot==name.lastIndex) throw EpubFailure("folder")
        return name.substring(0,dot) to name.substring(dot)
    }

    fun candidate(name: String,index: Int): String {
        if(index !in 0..MAX_INDEX) throw EpubFailure("folder")
        val (stem,ext)=split(name)
        return stem+(if(index==0) "" else " ($index)")+ext
    }

    fun available(name: String,occupied: Collection<String>): String {
        val used=occupied.mapTo(hashSetOf()) { it.lowercase(Locale.ROOT) }
        for(index in 0..MAX_INDEX) {
            val proposed=candidate(name,index)
            if(proposed.lowercase(Locale.ROOT) !in used) return proposed
        }
        throw EpubFailure("folder")
    }

    fun checkExtension(requested: String,actual: String?) {
        val (_,ext)=split(requested)
        if(actual.isNullOrBlank() || actual.length<=ext.length ||
            actual.any { it.isISOControl() || it=='/' || it=='\\' } ||
            !actual.endsWith(ext,ignoreCase=true)) throw EpubFailure("folder")
    }
}
