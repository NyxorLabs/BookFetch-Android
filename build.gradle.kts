plugins {
    id("com.android.application") version "8.13.2" apply false
    id("com.android.library") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.2.21" apply false
    id("org.jetbrains.kotlin.jvm") version "2.2.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21" apply false
    id("com.google.devtools.ksp") version "2.2.21-2.0.5" apply false
}

// Single configuration for the installable QA identity and OAuth client.
val bookfetchQaBuild = providers.gradleProperty("bookfetchQa").orNull == "true" ||
    providers.gradleProperty("bookfetchLitresAuthQa").orNull == "true"
require(providers.gradleProperty("bookfetchCombinedSearchQa").orNull != "true") {
    "The separate search QA package was retired; use -PbookfetchQa=true"
}
val productionYandexClientId = "93bce4cd1e4945d38dd7566b66bd3d3e"
val configuredYandexClientId = if (bookfetchQaBuild && findProject(":provider-yandex") != null) {
    val value = requireNotNull(providers.gradleProperty("bookfetchYandexQaClientId").orNull) {
        "Provide the registered QA OAuth Client ID using -PbookfetchYandexQaClientId"
    }
    require(value.matches(Regex("[A-Za-z0-9_-]{1,128}")) && value != productionYandexClientId) {
        "QA requires a valid, distinct Yandex OAuth Client ID"
    }
    value
} else productionYandexClientId
extra["bookfetchQaBuild"] = bookfetchQaBuild
extra["bookfetchResolvedYandexClientId"] = configuredYandexClientId
