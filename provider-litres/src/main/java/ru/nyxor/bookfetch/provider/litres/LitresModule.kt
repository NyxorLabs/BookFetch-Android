package ru.nyxor.bookfetch.provider.litres

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ru.nyxor.bookfetch.ProviderAccountUi
import ru.nyxor.bookfetch.ProviderModule
import ru.nyxor.bookfetch.ProviderModuleFactory
import ru.nyxor.bookfetch.ProviderServices
import ru.nyxor.bookfetch.provider.Acquisition
import ru.nyxor.bookfetch.provider.BookProvider
import ru.nyxor.bookfetch.provider.CatalogFailure
import ru.nyxor.bookfetch.provider.SearchPage

/** The catalog is deliberately inactive until a verified API configuration exists. */
internal class LitresCatalog : BookProvider {
    override val id = "litres"
    override fun displayName(language: String) = if (language == "ru") "Литрес" else "LitRes"
    override val supportsSearch = false
    override suspend fun search(query: String, cursor: String?): SearchPage =
        throw CatalogFailure("unavailable")
    override suspend fun acquisitions(bookId: String): List<Acquisition> =
        throw CatalogFailure("unavailable")
}

internal class LitresPrototypeAccountUi : ProviderAccountUi {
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
        Text(stringResource(R.string.litres_configuration_required),
            style = MaterialTheme.typography.bodySmall)
    }

    @Composable override fun Description() {
        Text(stringResource(R.string.litres_prototype_description),
            style = MaterialTheme.typography.bodySmall)
    }

    @Composable override fun Content(onLogin: () -> Unit) {
        Status()
        Description()
    }
}

object LitresModule : ProviderModuleFactory {
    override fun create(services: ProviderServices): ProviderModule =
        ProviderModule(LitresCatalog(), LitresPrototypeAccountUi())
}
