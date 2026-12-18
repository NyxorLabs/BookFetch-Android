package ru.nyxor.bookfetch

import ru.nyxor.bookfetch.provider.yandex.R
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun YandexAccountScreen(account: YandexIdAccount, legacyVault: YandexTokenVault,
    imageLoader: ImageLoader, onLogin: () -> Unit,
    onLibrary: (() -> Unit)?=null,diagnostics: @Composable ()->Unit = {}) {
    val state by account.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var legacyStatus by remember { mutableStateOf("loading") }
    var legacyBusy by remember { mutableStateOf(false) }
    var legacyError by remember { mutableStateOf(false) }
    var confirmDisconnect by remember { mutableStateOf(false) }
    var confirmLegacy by remember { mutableStateOf(false) }
    LaunchedEffect(legacyVault) {
        legacyStatus = withContext(Dispatchers.IO) { legacyVault.status() }
    }
    val busy = state.status == "loading"
    if(confirmDisconnect && state.status!="empty") {
        DestructiveConfirmation(
            title=stringResource(R.string.yandex_disconnect_title),
            message=stringResource(R.string.yandex_disconnect_warning),
            confirmLabel=stringResource(R.string.yandex_disconnect_action),
            enabled=!busy,
            onDismiss={confirmDisconnect=false},
            onConfirm={
                confirmDisconnect=false
                account.disconnect()
            }
        )
    }
    if(confirmLegacy && legacyStatus!="empty" && legacyStatus!="loading") {
        DestructiveConfirmation(
            title=stringResource(R.string.yandex_legacy_title),
            message=stringResource(R.string.yandex_legacy_warning),
            confirmLabel=stringResource(R.string.yandex_legacy_action),
            enabled=!legacyBusy,
            onDismiss={confirmLegacy=false},
            onConfirm={
                confirmLegacy=false
                legacyBusy=true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { legacyVault.clear() }
                        legacyStatus="empty"
                        legacyError=false
                    } catch(e: CancellationException) { throw e }
                    catch(_: Exception) { legacyError=true }
                    finally { legacyBusy=false }
                }
            }
        )
    }
    if(onLibrary==null) Text(stringResource(when(state.status) {
        "connected" -> R.string.yandex_id_connected
        "expired", "invalid" -> R.string.yandex_expired
        "error" -> R.string.yandex_profile_error
        "loading" -> R.string.yandex_profile_loading
        else -> R.string.catalog_account_disconnected
    }))
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if(state.status=="connected" && onLibrary!=null) {
        SourceAccountLibrary(!busy,onLibrary)
        SourceAccountActions(!busy,onLogin,{confirmDisconnect=true})
    } else {
        Button(onClick=onLogin,enabled=!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
            Text(stringResource(if(state.status=="connected") R.string.yandex_switch else R.string.yandex_sdk_login))
        }
        if(state.status!="empty" && !busy) {
            SourceAccountAction(stringResource(R.string.yandex_local_logout),"source-account-disconnect",true,{confirmDisconnect=true})
        }
    }
    SourceAccountAdvanced {
        state.profile?.let { profile ->
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                profile.avatarUrl?.let { AsyncImage(model=it,imageLoader=imageLoader,
                    contentDescription=null,modifier=Modifier.size(44.dp)) }
                Text(profile.name.ifBlank { stringResource(R.string.yandex_account) },Modifier.weight(1f))
            }
        }
        if(state.status!="empty" && !busy) {
            SourceAccountAction(stringResource(R.string.yandex_profile_refresh),"source-account-refresh",true,{account.refresh()})
        }
        diagnostics()
        Text(stringResource(R.string.account_diagnostics),style=MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.yandex_books_separate),style=MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.books_current_account_note),style=MaterialTheme.typography.bodySmall)
        Text(stringResource(when(legacyStatus) {
            "loading" -> R.string.yandex_probe_checking
            "stored" -> R.string.catalog_export_token_stored
            "expired" -> R.string.catalog_export_token_expired
            "error" -> R.string.yandex_vault_error
            else -> R.string.catalog_export_token_empty
        }))
        if(legacyStatus!="empty" && legacyStatus!="loading") {
            SourceAccountAction(stringResource(R.string.yandex_legacy_clear),"source-account-clear-legacy",!legacyBusy,{confirmLegacy=true})
        }
        if(legacyError) Text(stringResource(R.string.yandex_vault_error),color=MaterialTheme.colorScheme.error)
    }
}
