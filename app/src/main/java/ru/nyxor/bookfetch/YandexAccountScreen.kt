package ru.nyxor.bookfetch

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun YandexAccountScreen(vault: YandexTokenVault) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var client by rememberSaveable { mutableStateOf(vault.clientId()) }
    var state by rememberSaveable { mutableStateOf("") }
    var pendingClient by rememberSaveable { mutableStateOf("") }
    var deadline by rememberSaveable { mutableLongStateOf(0L) }
    var result by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("empty") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }

    LaunchedEffect(vault) { status = withContext(Dispatchers.IO) { vault.status() } }
    DisposableEffect(context) {
        val window = (context as? Activity)?.window
        val alreadySecure = window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (!alreadySecure) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    fun cancelAttempt() {
        state = ""; pendingClient = ""; deadline = 0; result = ""
    }
    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true; error = false
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }

    Text(stringResource(R.string.yandex_account), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(when(status) {
        "stored" -> R.string.yandex_stored
        "expired" -> R.string.yandex_expired
        "error" -> R.string.yandex_vault_error
        else -> R.string.yandex_empty
    }))
    Text(stringResource(R.string.yandex_instructions))
    OutlinedTextField(value = client, onValueChange = { client = it; cancelAttempt() },
        label = { Text(stringResource(R.string.yandex_client)) },
        modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy)
    Button(enabled = !busy && YandexOAuth.validClientId(client.trim()), onClick = {
        cancelAttempt()
        try {
            val next = YandexOAuth.newState()
            val id = client.trim()
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(YandexOAuth.authorizationUrl(id, next))))
            state = next; pendingClient = id; deadline = SystemClock.elapsedRealtime() + 600000
            error = false
        } catch (_: Exception) { error = true }
    }) { Text(stringResource(R.string.yandex_open)) }

    if (state.isNotEmpty()) {
        OutlinedTextField(value = result, onValueChange = { if (it.length <= 8192) result = it },
            label = { Text(stringResource(R.string.yandex_result)) }, modifier = Modifier.fillMaxWidth(),
            visualTransformation = PasswordVisualTransformation(), singleLine = true, enabled = !busy)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy && result.isNotBlank(), onClick = {
                perform {
                    require(SystemClock.elapsedRealtime() < deadline)
                    val parsed = YandexOAuth.parseResult(result.trim(), state)
                    withContext(Dispatchers.IO) { vault.save(pendingClient, parsed) }
                    cancelAttempt()
                    status = withContext(Dispatchers.IO) { vault.status() }
                }
            }) { Text(stringResource(R.string.yandex_save)) }
            OutlinedButton(enabled = !busy, onClick = { cancelAttempt(); error = false }) {
                Text(stringResource(R.string.yandex_cancel))
            }
        }
    }
    if (status != "empty") {
        OutlinedButton(enabled = !busy, onClick = {
            perform {
                withContext(Dispatchers.IO) { vault.clear() }
                cancelAttempt(); status = "empty"
            }
        }) { Text(stringResource(R.string.yandex_clear)) }
    }
    if (error) Text(stringResource(R.string.yandex_error), color = MaterialTheme.colorScheme.error)
}
