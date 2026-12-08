package ru.nyxor.bookfetch.provider.litres

import ru.nyxor.bookfetch.ProviderModule
import ru.nyxor.bookfetch.ProviderModuleFactory
import ru.nyxor.bookfetch.ProviderServices

object LitresModule : ProviderModuleFactory {
    override fun create(services: ProviderServices): ProviderModule {
        // The isolated QA build uses only the official website. No CataLit credentials.
        val account = if (BuildConfig.DEBUG && BuildConfig.LITRES_AUTH_QA) LitresBrowserAccountUi()
            else LitresAccountUi(LitresAccount(null,
                LitresSessionStore(services.context.applicationContext)::read,
                { false }, LitresSessionStore(services.context.applicationContext)::clear))
        return ProviderModule(LitresCatalog(), account)
    }
}
