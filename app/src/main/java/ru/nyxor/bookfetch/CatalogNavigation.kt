package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import coil.ImageLoader
import coil.compose.AsyncImage
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ru.nyxor.bookfetch.provider.*

internal fun matchesCatalogFilter(book: BookReference,query: String): Boolean {
    val value=query.trim()
    return value.isEmpty() || (listOf(book.title)+book.authors+book.narrators).any { it.contains(value,ignoreCase=true) }
}
internal fun defaultPersonMode(modes: Set<PersonWorksMode>,category: SearchType?): PersonWorksMode? =
    (if(category==SearchType.NARRATOR) listOf(PersonWorksMode.NARRATOR_SEARCH,PersonWorksMode.AUTHOR_TEXT,PersonWorksMode.AUTHOR_SEARCH)
    else listOf(PersonWorksMode.AUTHOR_TEXT,PersonWorksMode.AUTHOR_SEARCH,PersonWorksMode.NARRATOR_SEARCH)).firstOrNull { it in modes }

internal fun CatalogDetailRoute.identity(): Triple<String,String,String> = when(this) {
    is CatalogDetailRoute.Book -> Triple("book",book.providerId,book.id)
    is CatalogDetailRoute.Person -> Triple("person",catalog.person.providerId,catalog.person.id)
    is CatalogDetailRoute.Series -> Triple(if(state.nativeSeries!=null) "native-series" else "series",state.target.providerId,state.target.membership.id)
}
internal fun pushCatalogRoute(routes: List<CatalogDetailRoute>,route: CatalogDetailRoute): List<CatalogDetailRoute> {
    val existing=routes.indexOfLast { it.identity()==route.identity() }
    return if(existing>=0) routes.take(existing+1) else routes+route
}
internal fun activeCatalogPage(routes: List<CatalogDetailRoute>): CatalogDetailRoute? =
    routes.lastOrNull { it !is CatalogDetailRoute.Book }

@Composable
internal fun CatalogPageHeader(title: String,subtitle: String,onBack:()->Unit,enabled: Boolean=true,
    cover: String?=null,imageLoader: ImageLoader?=null) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        TextButton(onClick=onBack,enabled=enabled,modifier=Modifier.testTag("catalog-back")) {
            Text("‹ "+stringResource(R.string.series_browse_back))
        }
        if(cover!=null && imageLoader!=null) AsyncImage(model=cover,imageLoader=imageLoader,
            contentDescription=null,modifier=Modifier.padding(end=8.dp).size(44.dp))
        Column(Modifier.weight(1f)) {
            Text(title,style=MaterialTheme.typography.titleMedium,maxLines=2)
            Text(subtitle,style=MaterialTheme.typography.bodySmall)
        }
    }
    HorizontalDivider()
}

@Composable
internal fun CatalogFilterField(query: String,enabled: Boolean,onChange:(String)->Unit) {
    OutlinedTextField(query,{onChange(it.take(200))},modifier=Modifier.fillMaxWidth().testTag("catalog-filter"),
        label={Text(stringResource(R.string.catalog_filter_loaded))},singleLine=true,enabled=enabled,
        trailingIcon={if(query.isNotEmpty()) TextButton(onClick={onChange("")}) {Text("×")}})
}
@Composable
internal fun CatalogPageError(code: String) {
    Text(stringResource(when(code) {
        "auth" -> R.string.series_auth
        "network" -> R.string.search_network
        "rate" -> R.string.search_rate
        else -> R.string.search_failed
    }),color=MaterialTheme.colorScheme.error)
}
