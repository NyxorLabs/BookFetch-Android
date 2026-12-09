package ru.nyxor.bookfetch.provider.litres

import ru.nyxor.bookfetch.ProviderModule
import ru.nyxor.bookfetch.ProviderModuleFactory
import ru.nyxor.bookfetch.ProviderServices

object LitresModule : ProviderModuleFactory {
    override fun create(services: ProviderServices): ProviderModule {
        // Foundation and public search are enabled only in the isolated QA build.
        val qa = BuildConfig.DEBUG && BuildConfig.LITRES_AUTH_QA
        val publicCatalog = if (qa) LitresPublicCatalog() else null
        val account = if (publicCatalog != null) FoundationAccountUi(
            FoundationAccount(FoundationSessionStore(services.context.applicationContext)),
            services.coverLoader, publicCatalog
        )
            else LitresAccountUi(LitresAccount(null,
                LitresSessionStore(services.context.applicationContext)::read,
                { false }, LitresSessionStore(services.context.applicationContext)::clear))
        // HTML is retained only for optional library metadata enrichment.
        return ProviderModule(if (qa) FoundationSearchCatalog() else LitresCatalog(), account)
    }
}
