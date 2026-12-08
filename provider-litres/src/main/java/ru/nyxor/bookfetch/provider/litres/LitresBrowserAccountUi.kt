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
        Text(stringResource(R.string.litres_website_status),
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
            for ((label, destination) in listOf(
                R.string.litres_browser_open to LitresWebsiteDestination.HOME,
                R.string.litres_website_catalog to LitresWebsiteDestination.CATALOG,
                R.string.litres_website_library to LitresWebsiteDestination.LIBRARY
            )) {
                OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                    context.startActivity(Intent(context, LitresBrowserActivity::class.java)
                        .putExtra(LitresWebsiteDestination.EXTRA, destination.name))
                }) { Text(stringResource(label)) }
            }
        }
    }
}
