package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.BookReference
import java.text.Collator
import java.util.Locale

internal enum class AccountLibrarySort(val label: Int) {
    SOURCE(R.string.account_library_sort_source),
    TITLE_ASC(R.string.account_library_sort_alphabet),
    TITLE_DESC(R.string.account_library_sort_descending),
    AUTHOR(R.string.account_library_sort_author);
    companion object {
        fun fromStored(value: String) = entries.firstOrNull { it.name==value } ?: SOURCE
    }
}

internal fun filterAccountLibraryBooks(books: List<BookReference>,kind: String?,query: String,
    sort: AccountLibrarySort,language: String): List<BookReference> {
    val filtered=books.filter { (kind==null || it.kind==kind) && matchesCatalogFilter(it,query) }
    if(sort==AccountLibrarySort.SOURCE) return filtered
    val collator=Collator.getInstance(Locale.forLanguageTag(language))
    fun author(book: BookReference)=book.authors.firstOrNull { it.isNotBlank() }?.trim()
    return filtered.sortedWith(Comparator { a,b ->
        val authorOrder=if(sort==AccountLibrarySort.AUTHOR) {
            val left=author(a)
            val right=author(b)
            when {
                left==null && right==null -> 0
                left==null -> 1
                right==null -> -1
                else -> collator.compare(left,right)
            }
        } else 0
        if(authorOrder!=0) authorOrder
        else {
            val title=if(sort==AccountLibrarySort.TITLE_DESC) collator.compare(b.title,a.title)
                else collator.compare(a.title,b.title)
            if(title!=0) title else compareValuesBy(a,b,{it.providerId},{it.id})
        }
    })
}

/** Counts describe the loaded snapshot, not an unverified remote total.
 * Explicit pairs prevent locale-dependent 3+1 wrapping; large text gets a
 * single full-width column rather than clipped labels or reduced touch targets. */
@Composable
internal fun AccountLibraryFilterControls(books: List<BookReference>,kind: String?,
    sort: AccountLibrarySort,filter: String,shown: Int,enabled: Boolean,
    comicLabel: Int=R.string.search_category_comic,onKind:(String?)->Unit,
    onSort:(AccountLibrarySort)->Unit,onFilter:(String)->Unit) {
    val kinds=listOf(null to R.string.search_category_all,BookKind.TEXT to R.string.search_category_short_books,
        BookKind.AUDIO to R.string.search_category_audio,BookKind.COMIC to comicLabel)
    val fontScale=LocalDensity.current.fontScale
    Column(Modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns=if(maxWidth.value/fontScale>=280f) 2 else 1
            Column {
                kinds.chunked(columns).forEach { group ->
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        group.forEach { (value,label) ->
                            val count=books.count { value==null || it.kind==value }
                            FilterChip(selected=kind==value,enabled=enabled,onClick={onKind(value)},
                                label={Text(stringResource(R.string.search_category_count,stringResource(label),count))},
                                modifier=Modifier.weight(1f).testTag("library-kind-"+(value ?: "ALL")))
                        }
                    }
                }
            }
        }
        CompactSettingMenu(stringResource(R.string.account_library_sort),stringResource(sort.label),enabled,
            modifier=Modifier.testTag("library-sort")) { close ->
            AccountLibrarySort.entries.forEach { option ->
                DropdownMenuItem(text={Text(stringResource(option.label))},
                    trailingIcon={if(option==sort) Icon(Icons.Default.Check,
                        contentDescription=stringResource(R.string.audio_profile_selected))},
                    modifier=Modifier.testTag("library-sort-"+option.name),
                    onClick={close();onSort(option)})
            }
        }
        OutlinedTextField(value=filter,onValueChange=onFilter,singleLine=true,enabled=enabled,
            label={Text(stringResource(R.string.account_library_search))},
            modifier=Modifier.fillMaxWidth().testTag("library-search"))
        Text(stringResource(R.string.account_library_loaded_shown,shown,books.size),
            style=MaterialTheme.typography.bodySmall,modifier=Modifier.testTag("library-count"))
    }
}

/** Only explicitly transient failures may keep the previous in-memory list.
 * Never retain account content after an authorization/unknown failure. */
internal fun keepLibraryAfterRefreshFailure(code: String): Boolean =
    code in setOf("network","rate","library_http_429")

@Composable
internal fun AccountLibraryLoading(retained: Boolean) {
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Text(stringResource(if(retained) R.string.account_library_refreshing else R.string.account_library_loading),
            style=MaterialTheme.typography.bodySmall)
        LinearProgressIndicator(Modifier.fillMaxWidth().testTag("library-progress"))
    }
}

/** Keep the incompleteness warning visible even when the list is compact. */
@Composable
internal fun AccountLibraryLimitedNotice(message: Int) {
    Text(stringResource(message),style=MaterialTheme.typography.bodySmall,
        color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.testTag("library-limited"))
}
