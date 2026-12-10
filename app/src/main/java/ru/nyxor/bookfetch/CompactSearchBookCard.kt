package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImage
import ru.nyxor.bookfetch.provider.*

internal fun searchBookKindLabel(book: BookReference): Int=when(book.kind) {
    BookKind.TEXT -> R.string.kind_text
    BookKind.AUDIO -> R.string.kind_audio
    BookKind.COMIC -> if(book.providerId=="litres") R.string.kind_comic_pdf else R.string.kind_comic
    BookKind.SERIAL -> R.string.kind_serial
    BookKind.SERIES -> R.string.kind_series
    BookKind.PERSON -> when(book.personRoles) {
        setOf(PersonRole.AUTHOR) -> R.string.search_kind_author
        setOf(PersonRole.NARRATOR) -> R.string.search_kind_narrator
        setOf(PersonRole.AUTHOR,PersonRole.NARRATOR) -> R.string.search_kind_author_narrator
        else -> R.string.search_kind_person
    }
    BookKind.AUTHOR -> R.string.search_kind_author
    else -> R.string.kind_unknown
}

/** Compact details target plus a separate quick action, which uses the existing confirmation. */
@Composable
internal fun CompactSearchBookCard(provider: BookProvider,book: BookReference,imageLoader: ImageLoader,
    language: String,duplicateEdition: Boolean,queued: Boolean,adding: Boolean,message: Int?,
    modifier: Modifier=Modifier,quickEnabled: Boolean=true,onQuickAction: ()->Unit={},
    showQuickAction: Boolean=true,displayTitle: String=book.title,onOpen: ()->Unit) {
    val cover=remember(provider,book.coverUrl) { book.coverUrl?.let(provider::publicCoverUrl) }
    Card(onClick=onOpen,modifier=modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(8.dp),horizontalArrangement=Arrangement.spacedBy(10.dp),
            verticalAlignment=Alignment.CenterVertically) {
            if(cover!=null) AsyncImage(model=cover,imageLoader=imageLoader,contentDescription=null,
                modifier=Modifier.width(58.dp).height(82.dp))
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                Text(displayTitle,style=MaterialTheme.typography.titleSmall,maxLines=2,overflow=TextOverflow.Ellipsis)
                if(book.authors.isNotEmpty()) Text(book.authors.joinToString(", "),
                    style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text(provider.displayName(language)+" · "+stringResource(searchBookKindLabel(book)),
                    style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary)
                if(book.kind==BookKind.PERSON || book.kind==BookKind.AUTHOR) book.itemCount?.let {
                    Text(stringResource(R.string.person_works_count,it),style=MaterialTheme.typography.bodySmall)
                }
                book.metadata.ratingAverage?.let { rating ->
                    Text(stringResource(R.string.book_details_rating,rating,book.metadata.ratingCount ?: 0),
                        style=MaterialTheme.typography.bodySmall)
                }
                if(book.kind==BookKind.SERIES) book.itemCount?.let {
                    Text(stringResource(R.string.series_card_count,it),style=MaterialTheme.typography.bodySmall)
                }
                if(book.narrators.isNotEmpty()) Text(stringResource(R.string.edition_narrator,book.narrators.joinToString(", ")),
                    style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                if(duplicateEdition) Text(stringResource(R.string.edition_identifier,provider.displayBookId(book)),
                    style=MaterialTheme.typography.bodySmall)
                if(adding) LinearProgressIndicator(Modifier.fillMaxWidth())
                if(queued) Text(stringResource(R.string.queue_open),style=MaterialTheme.typography.labelSmall)
                else if(message!=null) Text(stringResource(message),style=MaterialTheme.typography.bodySmall,
                    color=if(message==R.string.queue_error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if(showQuickAction && (queued || (provider.offersDownload(book) && !adding))) {
                val label=stringResource(if(queued) R.string.queue_open else R.string.queue_add)
                IconButton(onClick=onQuickAction,enabled=quickEnabled || queued,
                    modifier=Modifier.testTag("book-quick-"+unifiedBookKey(book)).semantics {
                        contentDescription=label
                    }) {
                    val tint=if(quickEnabled || queued) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface.copy(alpha=0.38f)
                    Canvas(Modifier.size(24.dp)) {
                        val stroke=2.dp.toPx()
                        val w=size.width; val h=size.height
                        if(queued) {
                            drawLine(tint,Offset(w*0.25f,h*0.5f),Offset(w*0.43f,h*0.68f),stroke,StrokeCap.Round)
                            drawLine(tint,Offset(w*0.43f,h*0.68f),Offset(w*0.78f,h*0.30f),stroke,StrokeCap.Round)
                        } else {
                            drawLine(tint,Offset(w*0.5f,h*0.15f),Offset(w*0.5f,h*0.65f),stroke,StrokeCap.Round)
                            drawLine(tint,Offset(w*0.26f,h*0.42f),Offset(w*0.5f,h*0.66f),stroke,StrokeCap.Round)
                            drawLine(tint,Offset(w*0.74f,h*0.42f),Offset(w*0.5f,h*0.66f),stroke,StrokeCap.Round)
                            drawLine(tint,Offset(w*0.18f,h*0.85f),Offset(w*0.82f,h*0.85f),stroke,StrokeCap.Round)
                        }
                    }
                }
            }
        }
    }
}
