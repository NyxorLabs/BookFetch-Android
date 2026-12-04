package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.ImageLoader
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun YandexAccountScreen(account: YandexIdAccount, legacyVault: YandexTokenVault,
    imageLoader: ImageLoader, onLogin: () -> Unit) {
    val state by account.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var legacy by remember { mutableStateOf(false) }
    var legacyError by remember { mutableStateOf(false) }
    LaunchedEffect(legacyVault) {
        legacy = withContext(Dispatchers.IO) { legacyVault.status() != "empty" }
    }
    val busy = state.status == "loading"
    Text(stringResource(R.string.yandex_account), style = MaterialTheme.typography.titleMedium)
    state.profile?.let { profile ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            profile.avatarUrl?.let { AsyncImage(model = it, imageLoader = imageLoader,
                contentDescription = null, modifier = Modifier.size(56.dp)) }
            Text(profile.name.ifBlank { stringResource(R.string.yandex_account) },
                style = MaterialTheme.typography.titleMedium)
        }
    }
    Text(stringResource(when(state.status) {
        "connected" -> R.string.yandex_id_connected
        "expired", "invalid" -> R.string.yandex_expired
        "error" -> R.string.yandex_profile_error
        "loading" -> R.string.yandex_profile_loading
        else -> R.string.yandex_empty
    }))
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    Button(onClick = onLogin, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (state.status == "connected") R.string.yandex_switch else R.string.yandex_sdk_login))
    }
    if (state.status != "empty" && !busy) {
        OutlinedButton(onClick = { account.refresh() }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.yandex_profile_refresh))
        }
        OutlinedButton(onClick = { account.disconnect() }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.yandex_local_logout))
        }
    }
    Text(stringResource(R.string.yandex_books_separate), style = MaterialTheme.typography.bodySmall)
    if (legacy) {
        Text(stringResource(R.string.yandex_legacy_present))
        OutlinedButton(onClick = {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { legacyVault.clear() }
                    legacy = false
                    legacyError = false
                } catch (_: Exception) { legacyError = true }
            }
        }) { Text(stringResource(R.string.yandex_legacy_clear)) }
    }
    if (legacyError) Text(stringResource(R.string.yandex_vault_error), color = MaterialTheme.colorScheme.error)
}
