package ru.nyxor.bookfetch

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import ru.nyxor.bookfetch.provider.BookProvider
import ru.nyxor.bookfetch.provider.CatalogFailure

@Composable
fun CatalogsScreen(app: BookFetchApplication, catalogCount: Int, onYandexLogin: () -> Unit) {
    var opened by rememberSaveable { mutableStateOf(false) }
    val state by app.yandexId.state.collectAsStateWithLifecycle()
    BackHandler(enabled = opened) { opened = false }

    if (opened) {
        OutlinedButton(onClick = { opened = false }) {
            Text(stringResource(R.string.catalog_back))
        }
        Text(stringResource(R.string.yandex_search_title), style = MaterialTheme.typography.headlineSmall)
        YandexAccountScreen(app.yandexId, app.yandexVault, app.coverLoader, onYandexLogin)
        HorizontalDivider()
        CatalogDiagnostics(requireNotNull(app.providers.get("yandex")))
    } else {
        Text(stringResource(R.string.catalog_builtin), style = MaterialTheme.typography.titleMedium)
        OutlinedCard(onClick = { opened = true }, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(color = Color(0xFFFC3F1D), shape = RoundedCornerShape(12.dp), modifier = Modifier.size(44.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("Я", color = Color.White, style = MaterialTheme.typography.headlineSmall)
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.yandex_search_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(when(state.status) {
                            "connected" -> R.string.catalog_account_connected
                            "loading" -> R.string.yandex_profile_loading
                            "empty" -> R.string.catalog_account_disconnected
                            "expired", "invalid" -> R.string.catalog_account_expired
                            else -> R.string.yandex_profile_error
                        }), style = MaterialTheme.typography.bodySmall)
                    }
                    Icon(Icons.Default.Settings, contentDescription = null)
                }
                Text(stringResource(R.string.catalog_yandex_description), style = MaterialTheme.typography.bodyMedium)
                HorizontalDivider()
                Text(stringResource(R.string.catalog_source_settings), color = MaterialTheme.colorScheme.primary)
            }
        }
        Text(stringResource(R.string.catalog_custom), style = MaterialTheme.typography.titleMedium)
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (catalogCount == 0) stringResource(R.string.catalog_opds_empty) else stringResource(R.string.saved_catalogs, catalogCount))
                Text(stringResource(R.string.catalog_opds_planned), style = MaterialTheme.typography.bodySmall)
            }
        }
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
