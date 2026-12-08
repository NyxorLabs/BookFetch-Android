package ru.nyxor.bookfetch

import ru.nyxor.bookfetch.provider.litres.LitresModule

internal fun compiledProviders(services: ProviderServices): ProviderModuleRegistry =
    ProviderModuleRegistry(listOf(YandexModule.create(services), LitresModule.create(services)))
