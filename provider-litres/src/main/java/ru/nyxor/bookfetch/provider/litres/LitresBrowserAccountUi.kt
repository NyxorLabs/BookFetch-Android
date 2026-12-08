package ru.nyxor.bookfetch.provider.litres

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ru.nyxor.bookfetch.ProviderAccountUi

internal class LitresBrowserAccountUi : ProviderAccountUi {
    override val providerId = "litres"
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
        Text(stringResource(when (LitresBrowserCheck.result) {
            LitresBrowserCheckResult.NOT_CHECKED -> R.string.litres_browser_unverified
            LitresBrowserCheckResult.CHECKING -> R.string.litres_browser_checking
            LitresBrowserCheckResult.VERIFIED -> R.string.litres_browser_verified
            LitresBrowserCheckResult.SIGN_IN_REQUIRED -> R.string.litres_browser_signin_required
            LitresBrowserCheckResult.REFUSED -> R.string.litres_browser_refused
            LitresBrowserCheckResult.UNAVAILABLE -> R.string.litres_browser_unavailable
            LitresBrowserCheckResult.UNRECOGNIZED -> R.string.litres_browser_unrecognized
        }),
            style = MaterialTheme.typography.bodySmall)
    }

    @Composable override fun Description() {
        Text(stringResource(R.string.litres_browser_description),
            style = MaterialTheme.typography.bodySmall)
    }

    @Composable override fun Content(onLogin: () -> Unit) {
        val context = LocalContext.current
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Status()
            Description()
            Button(onClick = {
                context.startActivity(Intent(context, LitresBrowserActivity::class.java))
            }) { Text(stringResource(if (LitresBrowserCheck.result == LitresBrowserCheckResult.VERIFIED)
                R.string.litres_browser_manage else R.string.litres_browser_open)) }
        }
    }
}
