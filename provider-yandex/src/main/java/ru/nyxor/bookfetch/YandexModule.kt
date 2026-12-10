package ru.nyxor.bookfetch

import ru.nyxor.bookfetch.provider.YandexCatalogProvider

object YandexModule : ProviderModuleFactory {
    override fun create(services: ProviderServices): ProviderModule {
        val context = services.context.applicationContext
        val account = YandexIdAccount(context, services.publicHttp)
        val catalog = YandexCatalogProvider(services.publicHttp,
            libraryEnabled=ru.nyxor.bookfetch.provider.yandex.BuildConfig.ACCOUNT_LIBRARY_QA) { account.bookToken() }
        val accountUi = YandexAccountUi(account, YandexTokenVault(context), services.coverLoader)
        val downloads by lazy {
            YandexDownloads(context, account, services.storage, services.partials,
                services.audioCache, services.serialCache, services.publicHttp, services.mp3Native)
        }
        return ProviderModule(catalog, accountUi, ProviderTransfer { job, folder, progress ->
            downloads.download(job, folder, progress)
        })
    }
}
