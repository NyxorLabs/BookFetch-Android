package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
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

/** Stable artwork slot, including source-approved covers which are missing or fail to load. */
@Composable
private fun SearchCardArtwork(book: BookReference,cover: String?,imageLoader: ImageLoader) {
    val person = book.kind == BookKind.PERSON || book.kind == BookKind.AUTHOR
    var loaded by remember(cover) { mutableStateOf(false) }
    Surface(
        modifier = Modifier.width(58.dp).height(if (person) 58.dp else 82.dp)
            .testTag("book-artwork-" + unifiedBookKey(book)),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(6.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (!loaded) Icon(
                imageVector = when {
                    person -> Icons.Default.Person
                    book.kind == BookKind.AUDIO -> Icons.Default.PlayArrow
                    else -> Icons.Default.List
                },
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp).testTag("book-artwork-placeholder")
            )
            if (cover != null) AsyncImage(
                model = cover, imageLoader = imageLoader, contentDescription = null,
                contentScale = ContentScale.Fit,
                onLoading = { loaded = false }, onSuccess = { loaded = true },
                onError = { loaded = false },
                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(6.dp))
            )
        }
    }
}

/** Compact details target plus a separate quick action, which uses the existing confirmation. */
@Composable
internal fun CompactSearchBookCard(provider: BookProvider,book: BookReference,imageLoader: ImageLoader,
    language: String,duplicateEdition: Boolean,queued: Boolean,adding: Boolean,message: Int?,
    modifier: Modifier=Modifier,quickEnabled: Boolean=true,onQuickAction: ()->Unit={},
    showQuickAction: Boolean=true,displayTitle: String=book.title,onOpen: ()->Unit) {
    val cover=remember(provider,book.coverUrl) { book.coverUrl?.let(provider::publicCoverUrl) }
    val hasQuick = showQuickAction && (queued || (provider.offersDownload(book) && !adding))
    val largeText = LocalDensity.current.fontScale >= 1.5f
    Card(onClick=onOpen,modifier=modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(8.dp)) {
            val separateAction = maxWidth < 280.dp || largeText
            Column {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp),
                    verticalAlignment=Alignment.Top) {
                    SearchCardArtwork(book,cover,imageLoader)
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                        Text(displayTitle,style=MaterialTheme.typography.titleMedium,
                            maxLines=if(largeText) 4 else 3,overflow=TextOverflow.Ellipsis)
                        if(book.authors.isNotEmpty()) Text(book.authors.joinToString(", "),
                            style=MaterialTheme.typography.bodyMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
                        val kind = stringResource(searchBookKindLabel(book))
                        val sourceColor = MaterialTheme.colorScheme.primary
                        Text(buildAnnotatedString {
                            withStyle(SpanStyle(color=sourceColor,fontWeight=FontWeight.SemiBold)) {
                                append(provider.displayName(language))
                            }
                            append(" · ")
                            append(kind)
                        },style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        if(book.kind==BookKind.PERSON || book.kind==BookKind.AUTHOR) book.itemCount?.let {
                            Text(stringResource(R.string.person_works_count,it),style=MaterialTheme.typography.bodySmall)
                        }
                        book.metadata.ratingAverage?.let { rating ->
                            val count = book.metadata.ratingCount
                            Text(if(count == null) stringResource(R.string.book_card_rating_only,rating)
                                else stringResource(R.string.book_details_rating,rating,count),
                                style=MaterialTheme.typography.bodySmall)
                        }
                        if(book.kind==BookKind.SERIES) book.itemCount?.let {
                            Text(stringResource(R.string.series_card_count,it),style=MaterialTheme.typography.bodySmall)
                        }
                        if(book.narrators.isNotEmpty()) Text(stringResource(R.string.edition_narrator,book.narrators.joinToString(", ")),
                            style=MaterialTheme.typography.bodySmall,maxLines=2,overflow=TextOverflow.Ellipsis)
                        if(duplicateEdition) Text(stringResource(R.string.edition_identifier,provider.displayBookId(book)),
                            style=MaterialTheme.typography.bodySmall)
                        if(adding) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if(queued) Text(stringResource(R.string.queue_open),style=MaterialTheme.typography.labelSmall)
                        else if(message!=null) Text(stringResource(message),style=MaterialTheme.typography.bodySmall,
                            color=if(message==R.string.queue_error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if(hasQuick && !separateAction) SearchCardQuickAction(book,queued,quickEnabled,onQuickAction)
                }
                if(hasQuick && separateAction) {
                    Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.CenterEnd) {
                        SearchCardQuickAction(book,queued,quickEnabled,onQuickAction)
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchCardQuickAction(book: BookReference,queued: Boolean,quickEnabled: Boolean,onQuickAction: ()->Unit) {
    val label=stringResource(if(queued) R.string.queue_open else R.string.queue_add)
    FilledTonalIconButton(onClick=onQuickAction,enabled=quickEnabled || queued,
        modifier=Modifier.size(48.dp).testTag("book-quick-"+unifiedBookKey(book)).semantics {
            contentDescription=label
        }) {
        val tint=LocalContentColor.current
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
