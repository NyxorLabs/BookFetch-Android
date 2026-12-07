package ru.nyxor.bookfetch

/** Only this composition root names specific providers; build selection replaces it in D2. */
internal fun compiledProviders(services: ProviderServices): ProviderModuleRegistry =
    ProviderModuleRegistry(listOf(YandexModule.create(services)))
