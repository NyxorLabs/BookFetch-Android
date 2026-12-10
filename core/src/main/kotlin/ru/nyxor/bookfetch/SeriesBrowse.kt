package ru.nyxor.bookfetch

import ru.nyxor.bookfetch.provider.*

/** A series identity is always scoped to its source. A title alone is not membership. */
data class SeriesBrowseTarget(val providerId: String, val membership: SeriesReference)

object SeriesBrowse {
    fun fromEntity(book: BookReference): SeriesBrowseTarget? =
        book.seriesIdentity?.takeIf { book.kind==BookKind.SERIES && it.id.isNotBlank() }
            ?.let { SeriesBrowseTarget(book.providerId,it) }

    fun fromMember(book: BookReference, membership: SeriesReference): SeriesBrowseTarget? =
        membership.takeIf { it.id.isNotBlank() && book.relatedSeries.any { own -> own.id==it.id } }
            ?.let { SeriesBrowseTarget(book.providerId,it) }

    private fun group(kind: String): Int = when(kind) {
        BookKind.TEXT,BookKind.SERIAL -> 0
        BookKind.AUDIO -> 1
        BookKind.COMIC -> 2
        else -> 3
    }

    /** Only explicit source-reported memberships. Search pages are always partial. */
    fun project(target: SeriesBrowseTarget, candidates: List<BookReference>,
        reportedLimited: Boolean = true): SeriesContents {
        val members=candidates.mapNotNull { book ->
            if (book.providerId!=target.providerId || book.id.isBlank() || !BookKind.downloadable(book.kind))
                return@mapNotNull null
            val membership=book.relatedSeries.firstOrNull { it.id==target.membership.id }
                ?: return@mapNotNull null
            book.copy(position=membership.position?.takeIf { it>0 }?.toString())
        }.distinctBy { it.id }.sortedWith(compareBy<BookReference> { group(it.kind) }
            .thenBy { it.position?.toIntOrNull() ?: Int.MAX_VALUE }.thenBy { it.id })
        return SeriesContents(members,reportedLimited || members.size!=candidates.size ||
            members.any { it.position==null })
    }

    fun seed(target: SeriesBrowseTarget, candidates: List<BookReference>): BookReference? =
        project(target,candidates).books.firstOrNull()

    /** Direct catalog operation with explicit source identity, no seed required. */
    suspend fun loadDirect(provider: BookProvider,target: SeriesBrowseTarget,
        cursor: String?=null): SeriesContents {
        if (provider.id!=target.providerId || !provider.supportsSeriesById ||
            target.membership.id.isBlank()) throw CatalogFailure("unavailable")
        val response=provider.seriesPage(target.membership.id,cursor)
        val checked=project(target,provider.validateBooks(response.books),response.limited)
        val valid=checked.books.size==response.books.size && checked.books.all { it.position!=null }
        return checked.copy(limited=checked.limited || !valid || response.nextCursor!=null,
            nextCursor=response.nextCursor.takeIf { valid },totalItems=response.totalItems)
    }

    /** Reject overlapping pages, changed totals and stalled cursors rather than
     * hiding data loss behind deduplication. Retain all previously loaded editions. */
    fun appendPage(target: SeriesBrowseTarget,current: SeriesContents,page: SeriesContents): SeriesContents {
        val cursor=current.nextCursor ?: return current
        val previousIds=current.books.map { it.id }.toSet()
        val total=current.totalItems
        val count=current.books.size.toLong()+page.books.size
        val invalid=total==null || page.totalItems!=total || count>total.toLong() ||
            page.books.isEmpty() || page.books.any { it.id in previousIds } ||
            page.nextCursor==cursor || (page.nextCursor!=null && count>=total.toLong())
        if(invalid) return current.copy(limited=true,nextCursor=null)
        val merged=project(target,current.books+page.books,page.limited || page.nextCursor!=null || count!=total.toLong())
        val valid=merged.books.size.toLong()==count && merged.books.all { it.position!=null }
        return if(valid) merged.copy(nextCursor=page.nextCursor,totalItems=total)
            else current.copy(limited=true,nextCursor=null)
    }

    /** Existing provider operation; no speculative lookup by series title or guessed ID. */
    suspend fun load(provider: BookProvider,target: SeriesBrowseTarget,seed: BookReference): SeriesContents {
        if (provider.id!=target.providerId || !provider.supportsSeriesFromBook ||
            fromMember(seed,target.membership)==null || seed.providerId!=target.providerId ||
            !BookKind.downloadable(seed.kind))
            throw CatalogFailure("unavailable")
        val response=provider.seriesForBook(seed.id,target.membership.id)
        val checked=project(target,provider.validateBooks(response.books),response.limited)
        return if (checked.books.any { it.id==seed.id }) checked
            else project(target,checked.books+seed,true)
    }
}
