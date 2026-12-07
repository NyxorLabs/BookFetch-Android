package ru.nyxor.bookfetch

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ru.nyxor.bookfetch.provider.BookProvider
import ru.nyxor.bookfetch.provider.CatalogFailure
import ru.nyxor.bookfetch.provider.ProviderRegistry
import ru.nyxor.bookfetch.provider.validateBooks

@Composable
internal fun CatalogsScreen(providers: ProviderRegistry, accounts: ProviderAccountRegistry,
    catalogCount: Int, opened: String?, onOpenedChange: (String?) -> Unit,
    onSourceLogin: (String) -> Unit) {
    val language = LocalConfiguration.current.locales[0].language
    val current = opened?.let(providers::get)
    BackHandler(enabled = current != null) { onOpenedChange(null) }

    if (current != null) {
        key(current.id) {
            OutlinedButton(onClick = { onOpenedChange(null) }) {
                Text(stringResource(R.string.catalog_back))
            }
            Text(current.displayName(language), style = MaterialTheme.typography.headlineSmall)
            val account = accounts.get(current.id)
            if (account != null) account.Content { onSourceLogin(current.id) }
            else Text(stringResource(R.string.catalog_account_controls_unavailable))
            if (current.supportsSearch && current.publicSearch) {
                HorizontalDivider()
                CatalogDiagnostics(current)
            }
        }
    } else {
        Text(stringResource(R.string.catalog_builtin), style = MaterialTheme.typography.titleMedium)
        val sources = providers.all()
        if (sources.isEmpty()) Text(stringResource(R.string.catalog_no_sources))
        for (provider in sources) key(provider.id) {
            val account = accounts.get(provider.id)
            val name = provider.displayName(language)
            OutlinedCard(onClick = { onOpenedChange(provider.id) }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (account != null) account.Badge()
                        else Surface(color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(12.dp), modifier = Modifier.size(44.dp)) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(name.take(1), style = MaterialTheme.typography.headlineSmall)
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            Text(name, style = MaterialTheme.typography.titleMedium)
                            if (account != null) account.Status()
                            else Text(stringResource(R.string.catalog_account_controls_unavailable),style=MaterialTheme.typography.bodySmall)
                        }
                        Icon(Icons.Default.Settings, contentDescription = null)
                    }
                    if (account != null) account.Description()
                    HorizontalDivider()
                    Text(stringResource(R.string.catalog_source_settings), color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        if(catalogCount>0) Text(stringResource(R.string.saved_catalogs,catalogCount),style=MaterialTheme.typography.bodySmall)
    }
}

internal enum class CatalogProbeResult { NOT_CHECKED, CHECKING, AVAILABLE, EMPTY, NETWORK, RATE, UNAVAILABLE }

internal fun catalogProbeFailure(code: String): CatalogProbeResult = when(code) {
    "network" -> CatalogProbeResult.NETWORK
    "rate" -> CatalogProbeResult.RATE
    else -> CatalogProbeResult.UNAVAILABLE
}

@Composable
private fun CatalogDiagnostics(provider: BookProvider) {
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf(CatalogProbeResult.NOT_CHECKED) }
    Text(stringResource(R.string.catalog_diagnostics), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.catalog_public_check_note), style = MaterialTheme.typography.bodySmall)
    Text(stringResource(when(result) {
        CatalogProbeResult.NOT_CHECKED -> R.string.catalog_probe_idle
        CatalogProbeResult.CHECKING -> R.string.catalog_probe_checking
        CatalogProbeResult.AVAILABLE -> R.string.catalog_probe_ok
        CatalogProbeResult.EMPTY -> R.string.catalog_probe_empty
        CatalogProbeResult.NETWORK -> R.string.search_network
        CatalogProbeResult.RATE -> R.string.search_rate
        CatalogProbeResult.UNAVAILABLE -> R.string.search_failed
    }))
    if (result == CatalogProbeResult.CHECKING) LinearProgressIndicator(Modifier.fillMaxWidth())
    OutlinedButton(enabled = result != CatalogProbeResult.CHECKING, modifier = Modifier.fillMaxWidth(), onClick = {
        result = CatalogProbeResult.CHECKING
        scope.launch {
            result = try {
                val page = provider.search("Пушкин")
                provider.validateBooks(page.books)
                if (page.books.isEmpty()) CatalogProbeResult.EMPTY else CatalogProbeResult.AVAILABLE
            } catch (e: CancellationException) {
                throw e
            } catch (e: CatalogFailure) {
                catalogProbeFailure(e.code)
            } catch (_: Exception) {
                CatalogProbeResult.UNAVAILABLE
            }
        }
    }) { Text(stringResource(R.string.catalog_probe_button)) }
    Text(stringResource(R.string.catalog_export_unverified), style = MaterialTheme.typography.bodySmall)
}
