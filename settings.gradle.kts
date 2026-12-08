pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "BookFetch-Android"
val providerSet = providers.gradleProperty("bookfetchProviders").orElse("yandex").get()
require(providerSet in setOf("yandex", "litres", "all", "empty")) {
    "Unsupported bookfetchProviders='$providerSet'; supported configurations: yandex, litres, all, empty"
}
include(":app", ":provider-api", ":core", ":core-android")
if (providerSet in setOf("yandex", "all")) include(":provider-yandex")
if (providerSet in setOf("litres", "all")) include(":provider-litres")
