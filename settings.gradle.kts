pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "BookFetch-Android"
val providerSet = providers.gradleProperty("bookfetchProviders").orElse("yandex").get()
require(providerSet in setOf("yandex", "empty")) {
    "Unsupported bookfetchProviders='$providerSet'; supported configurations: yandex, empty"
}
include(":app", ":provider-api", ":core", ":core-android")
if (providerSet == "yandex") include(":provider-yandex")

// Isolated development module; no change to the installed app's provider set.
if (providers.gradleProperty("bookfetchLitresPrototype").orNull == "true") {
    include(":provider-litres")
}
