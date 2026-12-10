package ru.nyxor.bookfetch

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImage
import ru.nyxor.bookfetch.provider.*

/** Immediate catalog metadata. Opening this page does not issue a request. */
@Composable
internal fun BookDetailsPage(provider: BookProvider, book: BookReference, imageLoader: ImageLoader,
    route: CatalogDetailRoute.Book,modifier: Modifier,onClose: ()->Unit, onOpenSeries: ((SeriesReference)->Unit)? = null,
    queued: DownloadJobEntity? = null,engineError: Boolean=false,adding: Boolean=false,
    message: Int?=null,actionsEnabled: Boolean=true,onDownload: ()->Unit={},
    onOpenDownloads: ()->Unit={},onOpenSerial: (()->Unit)?=null,
    onOpenCollection: (()->Unit)?=null,onSourceError: ()->Unit={},
    onOpenPersonWorks: ((PersonWorksMode)->Unit)?=null,
    onOpenPerson: ((BookReference)->Unit)?=null,
    existingJobs: List<DownloadJobEntity> = listOfNotNull(queued)) {
    val context=LocalContext.current
    var sourceError by remember(provider,book) { mutableStateOf(false) }
    val language=LocalConfiguration.current.locales[0].language
    val cover=remember(provider,book.coverUrl) { book.coverUrl?.let(provider::publicCoverUrl) }
    val type=when(book.kind) {
        BookKind.TEXT -> R.string.kind_text
        BookKind.AUDIO -> R.string.kind_audio
        BookKind.COMIC -> if(book.providerId=="litres") R.string.kind_comic_pdf else R.string.kind_comic
        BookKind.SERIAL -> R.string.kind_serial
        BookKind.SERIES -> R.string.kind_series
        BookKind.PERSON -> searchBookKindLabel(book)
        BookKind.AUTHOR -> R.string.search_kind_author
        else -> R.string.kind_unknown
    }
    Column(modifier.padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        CatalogPageHeader(stringResource(R.string.book_details_open),provider.displayName(language),onClose)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(route.scroll).testTag("book-details-content"),
            verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    if(cover!=null) AsyncImage(model=cover,imageLoader=imageLoader,contentDescription=null,
                        modifier=Modifier.width(88.dp).height(126.dp))
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        Text(book.title,style=MaterialTheme.typography.titleLarge)
                        book.metadata.subtitle?.let { Text(it) }
                        if(book.authors.isNotEmpty()) Text(book.authors.joinToString(", "))
                        Text(stringResource(R.string.search_source,provider.displayName(language)))
                        Text(stringResource(type),style=MaterialTheme.typography.bodyMedium)
                    }
                }
                BookEditionDetails(book)
                val details=book.metadata
                details.ratingAverage?.let { rating ->
                    Text(stringResource(R.string.book_details_rating,rating,details.ratingCount ?: 0))
                }
                details.writtenYear?.let { Text(stringResource(R.string.book_details_written_year,it)) }
                details.paperPages?.let { Text(stringResource(R.string.book_details_paper_pages,it)) }
                details.readersCount?.let { Text(stringResource(R.string.book_details_readers,it)) }
                details.listenersCount?.let { Text(stringResource(R.string.book_details_listeners,it)) }
                book.metadata.languageCode?.let { code ->
                    val name=when(code) {
                        "ru" -> stringResource(R.string.russian)
                        "en" -> stringResource(R.string.english)
                        else -> code
                    }
                    Text(stringResource(R.string.book_details_language,name))
                }
                book.metadata.publicationDate?.let { Text(stringResource(R.string.book_details_date,it)) }
                book.metadata.minimumAge?.let { Text(stringResource(R.string.book_details_age,it)) }
                book.itemCount?.let {
                    Text(stringResource(when(book.kind) {
                        BookKind.SERIAL -> R.string.serial_count
                        BookKind.PERSON,BookKind.AUTHOR -> R.string.person_works_count
                        else -> R.string.series_count
                    },it))
                }
                Text(stringResource(R.string.edition_identifier,provider.displayBookId(book)),style=MaterialTheme.typography.bodySmall)
                if(book.relatedSeries.isNotEmpty()) {
                    HorizontalDivider()
                    Text(stringResource(R.string.book_details_series),style=MaterialTheme.typography.titleSmall)
                    book.relatedSeries.forEach { membership ->
                        if(onOpenSeries!=null) TextButton(onClick={onOpenSeries(membership)},
                            modifier=Modifier.testTag("book-details-series-"+membership.id)) { Text(membership.title) }
                        else Text(membership.title)
                        membership.position?.let { Text(stringResource(R.string.book_details_position,it),
                            style=MaterialTheme.typography.bodySmall) }
                    }
                }
                val people=book.linkedPeople().filter { provider.personWorksModes(it).isNotEmpty() }
                if(onOpenPerson!=null && people.isNotEmpty()) {
                    HorizontalDivider()
                    Text(stringResource(R.string.book_details_people),style=MaterialTheme.typography.titleSmall)
                    people.forEach { person ->
                        TextButton(onClick={onOpenPerson(person)},
                            modifier=Modifier.fillMaxWidth().testTag("book-person-"+person.id)) {
                            Text(person.title+" · "+stringResource(searchBookKindLabel(person)))
                        }
                    }
                }
                if(details.topics.isNotEmpty()) {
                    Text(stringResource(R.string.book_details_topics),style=MaterialTheme.typography.titleSmall)
                    Text(details.topics.joinToString(", "))
                }
                if(details.tags.isNotEmpty()) {
                    Text(stringResource(R.string.book_details_tags),style=MaterialTheme.typography.titleSmall)
                    Text(details.tags.joinToString(", "))
                }
                details.annotation?.let { annotation ->
                    HorizontalDivider()
                    Text(stringResource(R.string.book_details_annotation),style=MaterialTheme.typography.titleSmall)
                    val expanded=route.annotationExpanded
                    Text(annotation,maxLines=if(expanded) Int.MAX_VALUE else 5,
                        overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    if(annotation.length>180 || annotation.count { it=='\n' }>4) TextButton(onClick={route.annotationExpanded=!expanded}) {
                        Text(stringResource(if(expanded) R.string.book_details_annotation_less else R.string.book_details_annotation_more))
                    }
                }
                Text(stringResource(R.string.book_details_snapshot),style=MaterialTheme.typography.bodySmall)
                HorizontalDivider()
                if(onOpenSerial!=null) OutlinedButton(onClick=onOpenSerial,enabled=actionsEnabled,
                    modifier=Modifier.fillMaxWidth()) { Text(stringResource(R.string.serial_open)) }
                if(onOpenCollection!=null) OutlinedButton(onClick=onOpenCollection,enabled=actionsEnabled,
                    modifier=Modifier.fillMaxWidth()) { Text(stringResource(R.string.series_open)) }
                if(onOpenPersonWorks!=null) provider.personWorksModes(book).forEach { mode ->
                    OutlinedButton(onClick={onOpenPersonWorks(mode)},enabled=actionsEnabled,
                        modifier=Modifier.fillMaxWidth().testTag("person-works-"+mode.name)) {
                        Text(stringResource(when(mode) {
                            PersonWorksMode.AUTHOR_TEXT -> R.string.person_open_text_works
                            PersonWorksMode.AUTHOR_SEARCH -> R.string.person_open_author_search
                            PersonWorksMode.NARRATOR_SEARCH -> R.string.person_open_narrator_search
                        }))
                    }
                }
                if(queued!=null) {
                    Text(stringResource(R.string.book_existing_downloads,existingJobs.size),style=MaterialTheme.typography.titleSmall)
                    existingJobs.forEach { job ->
                        DownloadJobSummary(job,compact=true)
                        HorizontalDivider()
                    }
                    if(engineError && queued.state==QueueStates.QUEUED)
                        Text(stringResource(R.string.download_service_failed),color=MaterialTheme.colorScheme.error)
                }
                provider.publicSourceUrl(book)?.let { url ->
                    TextButton(onClick={
                        try { context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))) }
                        catch(_: Exception) { sourceError=true;onSourceError() }
                    },modifier=Modifier.fillMaxWidth()) { Text(stringResource(R.string.open_source)) }
                }
                if(sourceError) Text(stringResource(R.string.search_failed),color=MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(8.dp))
        }
        if(queued!=null || adding || provider.offersDownload(book)) {
            Column(Modifier.fillMaxWidth().padding(bottom=8.dp).testTag("book-details-actions"),
                verticalArrangement=Arrangement.spacedBy(4.dp)) {
                if(queued!=null) {
                    OutlinedButton(onClick=onOpenDownloads,modifier=Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.queue_open))
                    }
                    if(DownloadVariant.canChooseAnother(provider,book)) Button(
                        enabled=actionsEnabled && !adding,onClick=onDownload,modifier=Modifier.fillMaxWidth()
                            .testTag("book-details-other-format")) {
                        Text(stringResource(R.string.download_other_format))
                    }
                    message?.let { Text(stringResource(it),style=MaterialTheme.typography.bodySmall) }
                } else if(adding) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(R.string.queue_adding))
                } else if(provider.offersDownload(book)) {
                    Button(enabled=actionsEnabled,onClick=onDownload,modifier=Modifier.fillMaxWidth()
                        .testTag("book-details-download")) {
                        Text(stringResource(when(book.kind) {
                            BookKind.AUDIO -> R.string.audio_download
                            BookKind.COMIC -> R.string.comic_download
                            else -> if(provider.supportsEbookFormats && book.kind==BookKind.TEXT)
                                R.string.ebook_download_book else R.string.epub_download
                        }))
                    }
                    message?.let {
                        Text(stringResource(it),style=MaterialTheme.typography.bodySmall,
                            color=if(it==R.string.queue_error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        if(it!=R.string.queue_error) TextButton(onClick=onOpenDownloads) {
                            Text(stringResource(R.string.queue_open))
                        }
                    }
                }
            }
        }
    }
}
