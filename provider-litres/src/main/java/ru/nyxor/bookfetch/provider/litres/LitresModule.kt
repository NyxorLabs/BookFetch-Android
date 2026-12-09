package ru.nyxor.bookfetch.provider.litres

import ru.nyxor.bookfetch.ProviderModule
import ru.nyxor.bookfetch.ProviderModuleFactory
import ru.nyxor.bookfetch.ProviderServices

object LitresModule : ProviderModuleFactory {
    override fun create(services: ProviderServices): ProviderModule {
        // Foundation and public search are enabled only in the isolated QA build.
        val qa = BuildConfig.DEBUG && BuildConfig.LITRES_AUTH_QA
        val account = if (qa) FoundationAccountUi(
            FoundationAccount(FoundationSessionStore(services.context.applicationContext)),
            services.coverLoader
        )
            else LitresAccountUi(LitresAccount(null,
                LitresSessionStore(services.context.applicationContext)::read,
                { false }, LitresSessionStore(services.context.applicationContext)::clear))
        return ProviderModule(if (qa) FoundationSearchCatalog() else LitresCatalog(), account)
    }
}
