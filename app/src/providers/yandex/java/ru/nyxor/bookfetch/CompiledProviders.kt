package ru.nyxor.bookfetch

/** Included only when the Yandex module is present in the Gradle project graph. */
internal fun compiledProviders(services: ProviderServices): ProviderModuleRegistry =
    ProviderModuleRegistry(listOf(YandexModule.create(services)))
