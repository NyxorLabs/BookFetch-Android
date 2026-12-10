package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ru.nyxor.bookfetch.provider.*

internal class PersonWorksState(val person: BookReference,val mode: PersonWorksMode) {
    private val seenCursors=mutableSetOf<String>()
    var books by mutableStateOf(emptyList<BookReference>())
        private set
    var nextCursor by mutableStateOf<String?>(null)
        private set
    var loaded by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var limited by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    val scroll=androidx.compose.foundation.lazy.LazyListState()

    suspend fun load(provider: BookProvider) {
        if(busy || (loaded && nextCursor==null)) return
        val cursor=nextCursor
        busy=true
        error=null
        try {
            if(mode !in provider.personWorksModes(person)) throw CatalogFailure("unavailable")
            val page=provider.personWorks(person,mode,cursor)
            val validated=provider.validateBooks(page.books)
            val oldIds=books.map { it.id }.toSet()
            val wrongKind=validated.any { when(mode) {
                PersonWorksMode.AUTHOR_TEXT -> it.kind!=BookKind.TEXT
                PersonWorksMode.AUTHOR_SEARCH -> !BookKind.downloadable(it.kind)
                PersonWorksMode.NARRATOR_SEARCH -> it.kind!=BookKind.AUDIO
            } }
            val repeated=page.nextCursor?.let { it==cursor || it in seenCursors }==true
            val directInvalid=mode==PersonWorksMode.AUTHOR_TEXT &&
                (validated.any { it.id in oldIds } || validated.distinctBy { it.id }.size!=validated.size ||
                    (page.nextCursor!=null && validated.isEmpty()))
            if(wrongKind || repeated || directInvalid) {
                nextCursor=null
                limited=true
                loaded=true
                error="invalid"
            } else {
                books=(books+validated).distinctBy { it.id }
                cursor?.let { seenCursors.add(it) }
                nextCursor=page.nextCursor
                limited=limited || page.limited
                loaded=true
            }
        } catch(e: CancellationException) { throw e }
        catch(e: CatalogFailure) { error=e.code }
        catch(_: Exception) { error="invalid" }
        finally { busy=false }
    }
}

@Composable
internal fun PersonWorksDialog(provider: BookProvider,state: PersonWorksState,imageLoader: ImageLoader,
    onOpen:(BookReference)->Unit,onClose:()->Unit) {
    val scope=rememberCoroutineScope()
    LaunchedEffect(provider.id,state) {
        if(!state.loaded && state.error==null) state.load(provider)
    }
    AlertDialog(onDismissRequest=onClose,title={Text(state.person.title)},text={
        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(stringResource(if(state.mode==PersonWorksMode.AUTHOR_TEXT) R.string.person_text_works_note
                else R.string.person_search_works_note),style=MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.search_multi_loaded,state.books.size))
            if(state.limited) Text(stringResource(R.string.person_works_partial))
            state.error?.let { code ->
                Text(stringResource(when(code) {
                    "network" -> R.string.search_network
                    "rate" -> R.string.search_rate
                    else -> R.string.search_failed
                }),color=MaterialTheme.colorScheme.error)
            }
            if(state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if(state.loaded && state.books.isEmpty()) Text(stringResource(
                if(state.nextCursor!=null) R.string.person_search_empty_page else R.string.search_no_results))
            LazyColumn(state=state.scroll,modifier=Modifier.heightIn(max=360.dp)
                .testTag("person-works-list"),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                items(state.books,key={it.id}) { book ->
                    Card(onClick={onOpen(book)},modifier=Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(8.dp),verticalAlignment=Alignment.CenterVertically,
                            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            val cover=book.coverUrl?.let(provider::publicCoverUrl)
                            if(cover!=null) AsyncImage(model=cover,imageLoader=imageLoader,contentDescription=null,
                                modifier=Modifier.width(42.dp).height(60.dp))
                            Column(Modifier.weight(1f)) {
                                Text(book.title,style=MaterialTheme.typography.titleSmall)
                                Text(stringResource(searchBookKindLabel(book)),style=MaterialTheme.typography.labelSmall)
                                if(book.authors.isNotEmpty()) Text(book.authors.joinToString(", "),
                                    style=MaterialTheme.typography.bodySmall)
                                if(book.narrators.isNotEmpty()) Text(stringResource(R.string.edition_narrator,book.narrators.joinToString(", ")),
                                    style=MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
            if(!state.loaded || state.nextCursor!=null) OutlinedButton(enabled=!state.busy,
                onClick={scope.launch { state.load(provider) }},modifier=Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.series_load_more))
            }
        }
    },confirmButton={TextButton(onClick=onClose) {Text(stringResource(R.string.series_browse_back))}})
}
