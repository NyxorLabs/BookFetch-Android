package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ru.nyxor.bookfetch.provider.*

internal sealed interface CatalogDetailRoute {
    data class Book(val book: BookReference): CatalogDetailRoute
    data class Series(val state: SeriesBrowseUiState): CatalogDetailRoute
}

/** State survives opening a member card, and belongs only to this navigation entry. */
internal class SeriesBrowseUiState(val target: SeriesBrowseTarget,candidates: List<BookReference>) {
    var contents by mutableStateOf(SeriesBrowse.project(target,candidates))
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var loaded by mutableStateOf(false)
        private set
    val scroll=androidx.compose.foundation.ScrollState(0)
    val seed get()=SeriesBrowse.seed(target,contents.books)

    suspend fun refresh(provider: BookProvider) {
        val member=seed ?: return
        if(busy) return
        busy=true
        error=null
        try {
            val result=SeriesBrowse.load(provider,target,member)
            // Preserve explicit known members even when a server returns a partial page.
            val previous=contents.books
            val merged=(result.books+previous).distinctBy { it.id }
            contents=SeriesBrowse.project(target,merged,result.limited || merged.size!=result.books.size)
            loaded=true
        } catch(e: CancellationException) { throw e }
        catch(e: CatalogFailure) { error=e.code }
        catch(_: Exception) { error="invalid" }
        finally { busy=false }
    }
}

@Composable
internal fun SeriesBrowseDialog(provider: BookProvider,state: SeriesBrowseUiState,
    onOpenMember: (BookReference)->Unit,onClose: ()->Unit) {
    val scope=rememberCoroutineScope()
    val language=LocalConfiguration.current.locales[0].language
    val groups=listOf(
        R.string.search_kind_text to setOf(BookKind.TEXT,BookKind.SERIAL),
        R.string.search_category_audio to setOf(BookKind.AUDIO),
        R.string.search_category_comic to setOf(BookKind.COMIC))
    AlertDialog(onDismissRequest=onClose,
        title={Text(state.target.membership.title)},
        text={
            Column(Modifier.fillMaxWidth().verticalScroll(state.scroll).testTag("series-browse-content"),
                verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.search_source,provider.displayName(language)))
                Text(stringResource(R.string.search_multi_loaded,state.contents.books.size),
                    style=MaterialTheme.typography.bodySmall)
                if(state.contents.limited) Text(stringResource(R.string.series_browse_partial),
                    style=MaterialTheme.typography.bodySmall)
                if(state.contents.books.isEmpty()) Text(stringResource(R.string.series_browse_empty))
                if(provider.supportsSeriesFromBook && state.seed!=null) {
                    OutlinedButton(enabled=!state.busy,onClick={scope.launch { state.refresh(provider) }},
                        modifier=Modifier.fillMaxWidth().testTag("series-browse-load")) {
                        Text(stringResource(if(state.loaded) R.string.series_browse_refresh else R.string.series_browse_load))
                    }
                } else if(state.contents.limited) {
                    Text(stringResource(R.string.series_browse_no_seed),style=MaterialTheme.typography.bodySmall)
                }
                if(state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.error?.let { code ->
                    Text(stringResource(when(code) {
                        "auth" -> R.string.series_auth
                        "network" -> R.string.search_network
                        "rate" -> R.string.search_rate
                        else -> R.string.search_failed
                    }),color=MaterialTheme.colorScheme.error)
                }
                groups.forEach { (label,kinds) ->
                    val members=state.contents.books.filter { it.kind in kinds }
                    if(members.isNotEmpty()) {
                        HorizontalDivider()
                        Text(stringResource(label),style=MaterialTheme.typography.titleSmall)
                        members.forEach { book ->
                            OutlinedButton(enabled=!state.busy,onClick={onOpenMember(book)},
                                modifier=Modifier.fillMaxWidth().testTag("series-member-"+unifiedBookKey(book))) {
                                Text(listOfNotNull(book.position,book.title).joinToString(". "))
                            }
                        }
                    }
                }
            }
        },
        confirmButton={TextButton(onClick=onClose,modifier=Modifier.testTag("series-browse-back")) {
            Text(stringResource(R.string.series_browse_back))
        }})
}
