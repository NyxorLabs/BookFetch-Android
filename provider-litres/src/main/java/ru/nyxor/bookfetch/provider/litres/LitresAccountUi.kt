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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.nyxor.bookfetch.ProviderAccountUi

internal class LitresAccountUi(private val account: LitresAccount) : ProviderAccountUi {
    override val providerId = "litres"
    private var state by mutableStateOf<LitresAccountState?>(null)
    private var outcome by mutableStateOf<LitresAccountOutcome?>(null)
    private var busy by mutableStateOf(false)
    private var errorCode by mutableStateOf<Int?>(null)

    override fun registerLogin(activity: ComponentActivity): (() -> Unit)? = null

    @Composable override fun Badge() {
        Surface(color = MaterialTheme.colorScheme.tertiaryContainer,
            shape = RoundedCornerShape(12.dp), modifier = Modifier.size(44.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.litres_badge), style = MaterialTheme.typography.titleLarge)
            }
        }
    }

    @Composable override fun Status() {
        LaunchedEffect(account) {
            if (!busy) state = withContext(Dispatchers.IO) { account.state() }
        }
        Text(stringResource(when (state) {
            null -> R.string.litres_checking_session
            LitresAccountState.SAVED_UNVERIFIED -> R.string.litres_saved_unverified
            LitresAccountState.STORAGE_UNAVAILABLE -> R.string.litres_storage_failure
            LitresAccountState.SIGNED_OUT -> if (account.configured) R.string.litres_signed_out
                else R.string.litres_configuration_required
        }), style = MaterialTheme.typography.bodySmall)
    }

    @Composable override fun Description() {
        Text(stringResource(if (account.configured) R.string.litres_qa_description
            else R.string.litres_prototype_description),
            style = MaterialTheme.typography.bodySmall)
    }

    @Composable override fun Content(onLogin: () -> Unit) {
        val scope = rememberCoroutineScope()
        var login by remember { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        var showPassword by remember { mutableStateOf(false) }
        var pin by remember { mutableStateOf("") }
        var usePin by remember { mutableStateOf(false) }
        fun execute(operation: () -> LitresAccountOutcome) {
            if (busy) return
            busy = true
            outcome = null
            errorCode = null
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) {
                        val value = operation()
                        Triple(value, account.lastRejectionCode(), account.state())
                    }
                    outcome = result.first
                    errorCode = result.second
                    state = result.third
                } finally {
                    busy = false
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Status()
            Description()
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (account.configured && state == LitresAccountState.SIGNED_OUT) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !usePin, enabled = !busy, onClick = {
                        usePin = false; pin = ""
                    }, label = { Text(stringResource(R.string.litres_password_mode)) })
                    FilterChip(selected = usePin, enabled = !busy, onClick = {
                        usePin = true; login = ""; password = ""; showPassword = false
                    }, label = { Text(stringResource(R.string.litres_pin_mode)) })
                }
                if (usePin) {
                    OutlinedTextField(pin, { pin = it }, enabled = !busy, singleLine = true,
                        label = { Text(stringResource(R.string.litres_pin_mode)) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth())
                } else {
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
                }
                Button(enabled = !busy && if (usePin) pin.isNotEmpty() && pin.all { it in '0'..'9' }
                    else login.isNotBlank() && password.isNotEmpty(), onClick = {
                    val l = login; val p = password; val code = pin; val mode = usePin
                    password = ""; pin = ""; showPassword = false
                    execute { if (mode) account.signInPin(code) else account.signIn(l, p) }
                }) { Text(stringResource(R.string.litres_sign_in)) }
            }
            if (state == LitresAccountState.SAVED_UNVERIFIED || state == LitresAccountState.STORAGE_UNAVAILABLE) {
                OutlinedButton(enabled = !busy, onClick = {
                    login = ""; password = ""; pin = ""; showPassword = false
                    execute { account.signOut() }
                }) { Text(stringResource(R.string.litres_clear_session)) }
                Text(stringResource(R.string.litres_local_logout_note),
                    style = MaterialTheme.typography.bodySmall)
            }
            outcome?.let { result ->
                Text(stringResource(when (result) {
                    LitresAccountOutcome.SAVED -> R.string.litres_saved_unverified
                    LitresAccountOutcome.SIGNED_OUT -> R.string.litres_signed_out
                    LitresAccountOutcome.CONFIGURATION_REQUIRED -> R.string.litres_configuration_required
                    LitresAccountOutcome.INVALID_INPUT -> R.string.litres_invalid_input
                    LitresAccountOutcome.REJECTED -> when (errorCode) {
                        101013 -> R.string.litres_bad_credentials
                        101014 -> R.string.litres_rate_limited
                        101017 -> R.string.litres_invalid_time
                        101043, 101046 -> R.string.litres_registration_needed
                        101121 -> R.string.litres_invalid_pin
                        else -> R.string.litres_rejected
                    }
                    LitresAccountOutcome.NETWORK_FAILURE -> R.string.litres_network_failure
                    LitresAccountOutcome.INVALID_RESPONSE -> R.string.litres_invalid_response
                    LitresAccountOutcome.STORAGE_FAILURE -> R.string.litres_storage_failure
                }))
                if (result == LitresAccountOutcome.REJECTED) {
                    Text(errorCode?.let { stringResource(R.string.litres_error_code, it) }
                        ?: stringResource(R.string.litres_no_error_code),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
