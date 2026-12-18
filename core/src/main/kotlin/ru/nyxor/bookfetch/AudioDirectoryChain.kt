package ru.nyxor.bookfetch

import java.io.File

/** An audio export contains author / optional series / book, below its root. */
object AudioDirectoryChain {
    fun fromPath(path: List<String>, root: String, leaf: String, member: Boolean): List<String> {
        if (path.lastOrNull() != leaf || path.distinct().size != path.size) return emptyList()
        val index = path.indexOf(root)
        if (index < 0) return emptyList()
        val chain = path.drop(index + 1).let { if (member) it.dropLast(1) else it }
        return chain.takeIf { it.size in 2..3 && it.none(String::isBlank) }.orEmpty()
    }

    /** Only for Android's external-storage provider, whose IDs encode paths. */
    fun external(root: String, leaf: String, member: Boolean): List<String> {
        val prefix = if (root.endsWith(":")) root else root + "/"
        if (!leaf.startsWith(prefix)) return emptyList()
        val parts = leaf.removePrefix(prefix).split('/')
        if (parts.any { it.isBlank() || it == "." || it == ".." || it.contains('\\') }) return emptyList()
        val path = listOf(root) + parts.indices.map { prefix + parts.take(it + 1).joinToString("/") }
        return fromPath(path, root, leaf, member)
    }

    fun local(root: File, book: File, depth:IntRange=2..3): List<File> {
        val base = root.canonicalFile
        if (book.canonicalFile != book.absoluteFile || !book.path.startsWith(base.path + File.separator))
            return emptyList()
        val parts = book.relativeTo(base).invariantSeparatorsPath.split('/')
        if (parts.size !in depth || parts.any { it.isBlank() || it == "." || it == ".." }) return emptyList()
        return parts.indices.map { File(base, parts.take(it + 1).joinToString(File.separator)) }
    }
}
