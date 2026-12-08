package ru.nyxor.bookfetch.provider.litres

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.nyxor.bookfetch.ProviderAccountUi

/** Isolated native sign-in QA. No credentials in rememberSaveable or host state. */
internal class FoundationAccountUi(private val account: FoundationAccount) : ProviderAccountUi {
    override val providerId = "litres"
    private var state by mutableStateOf<FoundationAccountState?>(null)
    private var outcome by mutableStateOf<FoundationAccountOutcome?>(null)
    private var busy by mutableStateOf(false)

    override fun registerLogin(activity: ComponentActivity): (() -> Unit)? = null

    @Composable override fun Badge() {
        Surface(color = MaterialTheme.colorScheme.tertiaryContainer,
            shape = RoundedCornerShape(12.dp), modifier = Modifier.size(44.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.litres_badge), style = MaterialTheme.typography.titleLarge)
            }
        }
    }

    private suspend fun operate(action: () -> FoundationAccountOutcome) {
        if (busy) return
        busy = true
        outcome = null
        try {
            val result = withContext(Dispatchers.IO) {
                val value = action()
                Pair(value, account.state())
            }
            outcome = result.first
            state = result.second
        } finally {
            busy = false
        }
    }

    @Composable override fun Status() {
        LaunchedEffect(account) {
            if (state == null && !busy) operate {
                when (account.state()) {
                    FoundationAccountState.SAVED_UNVERIFIED -> account.restore()
                    FoundationAccountState.SIGNED_OUT -> FoundationAccountOutcome.NoSession
                    FoundationAccountState.STORAGE_UNAVAILABLE -> FoundationAccountOutcome.StorageFailure
                }
            }
        }
        val label = when {
            busy || state == null -> R.string.litres_checking_session
            outcome == FoundationAccountOutcome.Verified -> R.string.litres_foundation_verified
            state == FoundationAccountState.STORAGE_UNAVAILABLE -> R.string.litres_storage_failure
            state == FoundationAccountState.SAVED_UNVERIFIED -> R.string.litres_saved_unverified
            else -> R.string.litres_signed_out
        }
        Text(stringResource(label), style = MaterialTheme.typography.bodySmall)
    }

    @Composable override fun Description() {
        Text(stringResource(R.string.litres_foundation_description),
            style = MaterialTheme.typography.bodySmall)
    }

    @Composable override fun Content(onLogin: () -> Unit) {
        val scope = rememberCoroutineScope()
        var appId by remember { mutableStateOf("") }
        var login by remember { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Status()
            Description()
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())

            if (state == FoundationAccountState.SIGNED_OUT) {
                OutlinedTextField(appId, { appId = it.filter { c -> c in '0'..'9' }.take(18) },
                    enabled = !busy, singleLine = true,
                    label = { Text(stringResource(R.string.litres_foundation_app_id)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(login, { login = it }, enabled = !busy, singleLine = true,
                    label = { Text(stringResource(R.string.litres_login)) },
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(password, { password = it }, enabled = !busy, singleLine = true,
                    label = { Text(stringResource(R.string.litres_password)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth())
                Button(enabled = !busy && appId.matches(Regex("[1-9][0-9]{0,17}")) &&
                    login.isNotBlank() && password.isNotEmpty(), onClick = {
                    if (!busy) {
                        val a = appId
                        val l = login.trim()
                        val p = password
                        password = ""
                        scope.launch { operate { account.signIn(a, l, p) } }
                    }
                }) { Text(stringResource(R.string.litres_sign_in)) }
            }

            if (state == FoundationAccountState.SAVED_UNVERIFIED) {
                OutlinedButton(enabled = !busy, onClick = {
                    scope.launch { operate { account.restore() } }
                }) { Text(stringResource(R.string.litres_foundation_check)) }
            }
            if (state == FoundationAccountState.SAVED_UNVERIFIED ||
                state == FoundationAccountState.STORAGE_UNAVAILABLE) {
                OutlinedButton(enabled = !busy, onClick = {
                    login = ""; password = ""; appId = ""
                    scope.launch { operate { account.signOut() } }
                }) { Text(stringResource(R.string.litres_clear_session)) }
                Text(stringResource(R.string.litres_local_logout_note),
                    style = MaterialTheme.typography.bodySmall)
            }
            val message = when (val result = outcome) {
                FoundationAccountOutcome.StorageFailure -> R.string.litres_storage_failure
                is FoundationAccountOutcome.Refused -> when (val reason = result.result) {
                    FoundationAuthResult.ConfigurationRequired -> R.string.litres_configuration_required
                    FoundationAuthResult.InvalidInput -> R.string.litres_invalid_input
                    FoundationAuthResult.ChallengeRequired -> R.string.litres_foundation_challenge
                    FoundationAuthResult.TransportFailure -> R.string.litres_network_failure
                    FoundationAuthResult.InvalidResponse -> R.string.litres_invalid_response
                    is FoundationAuthResult.Rejected -> when (reason.status) {
                        401 -> R.string.litres_foundation_unauthorized
                        403, 429 -> R.string.litres_foundation_refused
                        else -> R.string.litres_rejected
                    }
                    is FoundationAuthResult.Verified -> R.string.litres_invalid_response
                }
                else -> null
            }
            if (message != null) Text(stringResource(message),
                color = MaterialTheme.colorScheme.error)
        }
    }
}
