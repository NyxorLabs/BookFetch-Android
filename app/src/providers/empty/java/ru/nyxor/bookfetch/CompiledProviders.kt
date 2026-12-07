package ru.nyxor.bookfetch

/** Internal build with no provider modules or credential access. */
@Suppress("UNUSED_PARAMETER")
internal fun compiledProviders(services: ProviderServices): ProviderModuleRegistry =
    ProviderModuleRegistry(emptyList())
