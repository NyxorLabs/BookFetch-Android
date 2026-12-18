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
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.nyxor.bookfetch.ProviderAccountUi
import ru.nyxor.bookfetch.SourceAccountAdvanced
import ru.nyxor.bookfetch.SourceAccountActions
import ru.nyxor.bookfetch.SourceAccountAction
import ru.nyxor.bookfetch.SourceAccountLibrary
import ru.nyxor.bookfetch.core.android.R as SharedR

/** Isolated native sign-in QA. No credentials in rememberSaveable or host state. */
internal class FoundationAccountUi(private val account: FoundationAccount, private val coverLoader: ImageLoader) : ProviderAccountUi {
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
        AccountContent(null,{})
    }

    @Composable override fun CompactContent(onLogin: () -> Unit,onLibrary: () -> Unit,
        diagnostics: @Composable () -> Unit) {
        AccountContent(onLibrary,diagnostics)
    }

    @Composable private fun AccountContent(onLibrary: (() -> Unit)?,diagnostics: @Composable () -> Unit) {
        val scope = rememberCoroutineScope()
        var login by remember { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        var showPassword by remember { mutableStateOf(false) }
        var libraryOpen by remember { mutableStateOf(false) }
        var switching by remember { mutableStateOf(false) }
        var confirmDisconnect by remember { mutableStateOf(false) }
        if(confirmDisconnect) AlertDialog(
            onDismissRequest={confirmDisconnect=false},
            title={Text(stringResource(SharedR.string.source_account_disconnect_title))},
            text={Text(stringResource(SharedR.string.source_account_disconnect_note))},
            confirmButton={TextButton(enabled=!busy,onClick={
                confirmDisconnect=false
                switching=false;login="";password="";showPassword=false
                scope.launch { operate { account.signOut() } }
            },modifier=Modifier.heightIn(min=48.dp)) { Text(stringResource(SharedR.string.source_account_disconnect)) }},
            dismissButton={TextButton(onClick={confirmDisconnect=false},modifier=Modifier.heightIn(min=48.dp)) {
                Text(stringResource(SharedR.string.source_account_cancel))
            }}
        )
        if (libraryOpen) FoundationLibraryDialog(account, coverLoader,
            onClose = { libraryOpen = false },
            onAccountOutcome = { result, currentState ->
                outcome = result
                state = currentState
            })
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if(onLibrary==null) Status()
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            val saved=state==FoundationAccountState.SAVED_UNVERIFIED
            val verified=saved && outcome==FoundationAccountOutcome.Verified
            if(verified && !switching) SourceAccountLibrary(!busy) {
                if(onLibrary!=null) onLibrary() else libraryOpen=true
            }
            if(saved && !switching) SourceAccountActions(!busy,{switching=true},{confirmDisconnect=true})
            if(state==FoundationAccountState.STORAGE_UNAVAILABLE) {
                SourceAccountAction(stringResource(R.string.litres_clear_session),"source-account-disconnect",!busy,{confirmDisconnect=true})
            }
            if (state == FoundationAccountState.SIGNED_OUT || switching) {
                OutlinedTextField(login, { login = it }, enabled = !busy, singleLine = true,
                    label = { Text(stringResource(R.string.litres_login)) },
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(password, { password = it }, enabled = !busy, singleLine = true,
                    label = { Text(stringResource(R.string.litres_password)) },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        TextButton(enabled = !busy, onClick = { showPassword = !showPassword }) {
                            Text(stringResource(if (showPassword) R.string.litres_hide_password
                                else R.string.litres_show_password))
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth())
                Button(enabled = !busy && login.isNotBlank() && password.isNotEmpty(), onClick = {
                    if (!busy) {
                        val l = login.trim()
                        val p = password
                        password = ""
                        showPassword = false
                        scope.launch {
                            operate { account.signIn(l,p) }
                            if(outcome==FoundationAccountOutcome.Verified) {
                                switching=false
                                login=""
                            }
                        }
                    }
                },modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) { Text(stringResource(R.string.litres_sign_in)) }
                if(switching) SourceAccountAction(stringResource(SharedR.string.source_account_cancel),
                    "source-account-cancel-switch",!busy,{switching=false;login="";password="";showPassword=false})
            }

            if(saved && !verified && !switching) {
                // Recovery is a primary action when the saved session is not verified.
                Button(enabled=!busy,onClick={scope.launch { operate { account.restore() } }},
                    modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
                    Text(stringResource(R.string.litres_foundation_check))
                }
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
            SourceAccountAdvanced {
                if(saved && verified) SourceAccountAction(stringResource(R.string.litres_foundation_check),
                    "source-account-refresh",!busy,{scope.launch { operate { account.restore() } }})
                diagnostics()
                Description()
                Text(stringResource(R.string.litres_local_logout_note),style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}
