package ru.nyxor.bookfetch

import ru.nyxor.bookfetch.provider.litres.LitresModule

internal fun compiledProviders(services: ProviderServices): ProviderModuleRegistry =
    ProviderModuleRegistry(listOf(LitresModule.create(services)))
