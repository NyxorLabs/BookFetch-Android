package ru.nyxor.bookfetch.provider.litres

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

object LitresModule : ProviderModuleFactory {
    override fun create(services: ProviderServices): ProviderModule {
        val store = LitresSessionStore(services.context.applicationContext)
        // No registered signing configuration is available yet. Do not collect credentials.
        val account = LitresAccount(null, store::read, store::save, store::clear)
        return ProviderModule(LitresCatalog(), LitresAccountUi(account))
    }
}
