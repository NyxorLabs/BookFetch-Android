package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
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
    BookKind.PERSON -> R.string.search_kind_person
    BookKind.AUTHOR -> R.string.search_kind_author
    else -> R.string.kind_unknown
}

/** One accessible click target. Full metadata and actions are in the detail view. */
@Composable
internal fun CompactSearchBookCard(provider: BookProvider,book: BookReference,imageLoader: ImageLoader,
    language: String,duplicateEdition: Boolean,queued: Boolean,adding: Boolean,message: Int?,
    modifier: Modifier=Modifier,onOpen: ()->Unit) {
    val cover=remember(provider,book.coverUrl) { book.coverUrl?.let(provider::publicCoverUrl) }
    Card(onClick=onOpen,modifier=modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(8.dp),horizontalArrangement=Arrangement.spacedBy(10.dp),
            verticalAlignment=Alignment.CenterVertically) {
            if(cover!=null) AsyncImage(model=cover,imageLoader=imageLoader,contentDescription=null,
                modifier=Modifier.width(58.dp).height(82.dp))
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                Text(book.title,style=MaterialTheme.typography.titleSmall,maxLines=2,overflow=TextOverflow.Ellipsis)
                if(book.authors.isNotEmpty()) Text(book.authors.joinToString(", "),
                    style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text(provider.displayName(language)+" · "+stringResource(searchBookKindLabel(book)),
                    style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary)
                if(book.narrators.isNotEmpty()) Text(stringResource(R.string.edition_narrator,book.narrators.joinToString(", ")),
                    style=MaterialTheme.typography.bodySmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                if(duplicateEdition) Text(stringResource(R.string.edition_identifier,provider.displayBookId(book)),
                    style=MaterialTheme.typography.bodySmall)
                if(adding) LinearProgressIndicator(Modifier.fillMaxWidth())
                if(queued) Text(stringResource(R.string.queue_open),style=MaterialTheme.typography.labelSmall)
                else if(message!=null) Text(stringResource(message),style=MaterialTheme.typography.bodySmall,
                    color=if(message==R.string.queue_error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
