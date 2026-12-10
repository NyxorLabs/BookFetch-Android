package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.BookReference
import java.text.Collator
import java.util.Locale

internal fun filterAccountLibraryBooks(books: List<BookReference>,kind: String?,query: String,
    alphabetical: Boolean,language: String): List<BookReference> {
    val filtered=books.filter { (kind==null || it.kind==kind) && matchesCatalogFilter(it,query) }
    if(!alphabetical) return filtered
    val collator=Collator.getInstance(Locale.forLanguageTag(language))
    return filtered.sortedWith(Comparator { a,b ->
        collator.compare(a.title,b.title).let { if(it==0) a.id.compareTo(b.id) else it }
    })
}

/** Counts describe the loaded snapshot, not an unverified remote total. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AccountLibraryFilterControls(books: List<BookReference>,kind: String?,
    alphabetical: Boolean,filter: String,shown: Int,enabled: Boolean,
    comicLabel: Int=R.string.search_category_comic,onKind:(String?)->Unit,
    onSort:()->Unit,onFilter:(String)->Unit) {
    val kinds=listOf(null to R.string.search_category_all,BookKind.TEXT to R.string.search_category_short_books,
        BookKind.AUDIO to R.string.search_category_audio,BookKind.COMIC to comicLabel)
    FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
        kinds.forEach { (value,label) ->
            val count=books.count { value==null || it.kind==value }
            FilterChip(selected=kind==value,enabled=enabled,onClick={onKind(value)},
                label={Text(stringResource(R.string.search_category_count,stringResource(label),count))},
                modifier=Modifier.testTag("library-kind-"+(value ?: "ALL")))
        }
    }
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text(stringResource(R.string.account_library_shown,shown,books.size),
            style=MaterialTheme.typography.bodySmall,modifier=Modifier.weight(1f))
        TextButton(enabled=enabled,onClick=onSort) {
            Text(stringResource(if(alphabetical) R.string.account_library_sort_alphabet
                else R.string.account_library_sort_source))
        }
    }
    OutlinedTextField(value=filter,onValueChange=onFilter,singleLine=true,enabled=enabled,
        label={Text(stringResource(R.string.account_library_search))},
        modifier=Modifier.fillMaxWidth().testTag("library-search"))
}
