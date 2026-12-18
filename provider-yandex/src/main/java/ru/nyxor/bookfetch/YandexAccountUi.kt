package ru.nyxor.bookfetch

import ru.nyxor.bookfetch.provider.yandex.R
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.ImageLoader
import com.yandex.authsdk.YandexAuthLoginOptions
import com.yandex.authsdk.YandexAuthOptions
import com.yandex.authsdk.YandexAuthResult
import com.yandex.authsdk.YandexAuthSdk

class YandexAccountUi(
    private val account: YandexIdAccount,
    private val legacyVault: YandexTokenVault,
    private val imageLoader: ImageLoader
) : ProviderAccountUi {
    override val providerId = "yandex"

    override fun registerLogin(activity: ComponentActivity): () -> Unit {
        val sdk = YandexAuthSdk.create(YandexAuthOptions(activity, loggingEnabled = false))
        // Stable key independent of the order or number of included sources.
        val launcher = activity.activityResultRegistry.register(
            "bookfetch.account.$providerId", activity, sdk.contract
        ) { result ->
            when (result) {
                is YandexAuthResult.Success -> account.accept(result.token.value, result.token.expiresIn)
                is YandexAuthResult.Failure -> Toast.makeText(activity, R.string.yandex_sdk_failed, Toast.LENGTH_LONG).show()
                YandexAuthResult.Cancelled -> Unit
            }
        }
        return { launcher.launch(YandexAuthLoginOptions()) }
    }

    @Composable override fun Badge() {
        Surface(color = Color(0xFFFC3F1D), shape = RoundedCornerShape(12.dp), modifier = Modifier.size(44.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Text("Я", color = Color.White, style = MaterialTheme.typography.headlineSmall)
            }
        }
    }

    @Composable override fun Status() {
        val state by account.state.collectAsStateWithLifecycle()
        Text(stringResource(when(state.status) {
            "connected" -> R.string.catalog_account_connected
            "loading" -> R.string.yandex_profile_loading
            "empty" -> R.string.catalog_account_disconnected
            "expired", "invalid" -> R.string.catalog_account_expired
            else -> R.string.yandex_profile_error
        }), style = MaterialTheme.typography.bodySmall)
    }

    @Composable override fun Description() {
        Text(stringResource(R.string.catalog_yandex_description), style = MaterialTheme.typography.bodyMedium)
    }

    @Composable override fun Content(onLogin: () -> Unit) {
        YandexAccountScreen(account, legacyVault, imageLoader, onLogin)
    }

    @Composable override fun CompactContent(onLogin: () -> Unit,onLibrary: () -> Unit,
        diagnostics: @Composable () -> Unit) {
        YandexAccountScreen(account,legacyVault,imageLoader,onLogin,onLibrary,diagnostics)
    }
}
