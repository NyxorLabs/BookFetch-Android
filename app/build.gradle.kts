import com.android.build.api.variant.FilterConfiguration.FilterType.ABI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}
// The settings project graph is the single source of truth for enabled modules.
val withYandex = findProject(":provider-yandex") != null
val withLitres = findProject(":provider-litres") != null
val providerSet = when {
    withYandex && withLitres -> "all"
    withYandex -> "yandex"
    withLitres -> "litres"
    else -> "empty"
}
val litresAuthQa = providers.gradleProperty("bookfetchLitresAuthQa").orNull == "true"
require(!litresAuthQa || withLitres) { "Authenticated QA requires the LitRes module (litres or all)" }
val combinedSearchQa = providers.gradleProperty("bookfetchCombinedSearchQa").orNull == "true"
require(!combinedSearchQa || providerSet == "all") { "Combined search QA requires both providers" }
require(!combinedSearchQa || !litresAuthQa) { "Search QA and authenticated LitRes QA are separate builds" }
// Shared host strings must not name Yandex when multiple sources are present.
val providerResources = if (providerSet == "yandex") "yandex" else "empty"
val mp3NativeDir = providers.gradleProperty("bookfetchMp3NativeDir").orNull
val mp3NoticeDir = providers.gradleProperty("bookfetchMp3NoticeDir").orNull
val testFixtureDir = providers.gradleProperty("bookfetchTestFixtureDir").orNull
// Opt in only for distribution assembly; debug/instrumentation stays universal.
val abiApks = providers.gradleProperty("bookfetchAbiApks").orNull == "true"
require(providerSet == "yandex" || !abiApks) { "Prototype and empty provider builds are debug-only" }
require(!abiApks || mp3NativeDir != null) {
    "ABI APKs require the complete staged native libraries"
}
require(mp3NativeDir == null || mp3NoticeDir != null) {
    "Native MP3 builds require the corresponding LAME notice assets"
}
android {
    sourceSets.getByName("main").java.srcDir("src/providers/$providerSet/java")
    sourceSets.getByName("main").res.srcDir("src/providers/$providerResources/res")
    if (withYandex) sourceSets.getByName("test").java.srcDir("src/providers/yandex/test")
    if (mp3NativeDir != null) {
        sourceSets.getByName("main").jniLibs.srcDir(mp3NativeDir)
        sourceSets.getByName("main").assets.srcDir(requireNotNull(mp3NoticeDir))
    }
    if (testFixtureDir != null) sourceSets.getByName("androidTest").assets.srcDir(testFixtureDir)
    if (abiApks) {
        splits {
            abi {
                isEnable = true
                reset()
                include("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
                isUniversalApk = true
            }
        }
    }
    namespace = "ru.nyxor.bookfetch"
    compileSdk = 36
    defaultConfig {
        applicationId = "ru.nyxor.bookfetch"
        minSdk = 26
        targetSdk = 36
        // Reserve ten codes per candidate; use the next decade for every new build.
        versionCode = if (litresAuthQa) 1770 else 1190
        versionName = if (litresAuthQa) "1.2.0-alpha.54-qa" else "1.1.1"
        if (combinedSearchQa) {
            versionCode = 1770
            versionName = "1.2.0-alpha.54-search-qa"
        }
        manifestPlaceholders["bookfetchAppLabel"] = "@string/app_name"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean","MP3_NATIVE",(mp3NativeDir != null).toString())
        if (withYandex) manifestPlaceholders["YANDEX_CLIENT_ID"] = "93bce4cd1e4945d38dd7566b66bd3d3e"
    }
    if (litresAuthQa) buildTypes.getByName("debug") {
        applicationIdSuffix = ".litresqa"
        // Retain the package and persistent signer to update earlier LitRes QA installations.
        resValue("string", "litres_qa_app_label", if (withYandex) "BookFetch QA" else "BookFetch LitRes QA")
        manifestPlaceholders["bookfetchAppLabel"] = "@string/litres_qa_app_label"
    }
    // Search-only QA has its own package and ordinary debug signing.
    if (combinedSearchQa) buildTypes.getByName("debug") {
        applicationIdSuffix = ".searchqa"
        resValue("string","search_qa_app_label","BookFetch Search QA")
        manifestPlaceholders["bookfetchAppLabel"] = "@string/search_qa_app_label"
    }
    // Dedicated persistent QA identity. Never fall back to a runner-generated debug key.
    if (litresAuthQa) {
        val qaKey = requireNotNull(System.getenv("BOOKFETCH_LITRES_QA_KEYSTORE")) {
            "Persistent LitRes QA keystore is required"
        }
        val qaPassword = requireNotNull(System.getenv("BOOKFETCH_LITRES_QA_PASSWORD")) {
            "Persistent LitRes QA keystore password is required"
        }
        require(file(qaKey).isFile && qaPassword.isNotBlank()) { "Invalid LitRes QA signing configuration" }
        val qaSigning = signingConfigs.create("litresQa") {
            storeFile = file(qaKey)
            storePassword = qaPassword
            keyAlias = "bookfetch-litres-qa"
            keyPassword = qaPassword
            storeType = "PKCS12"
        }
        buildTypes.getByName("debug") { signingConfig = qaSigning }
    }
    val ciDebugKey = System.getenv("BOOKFETCH_CI_DEBUG_KEYSTORE")
    if (!ciDebugKey.isNullOrBlank()) {
        signingConfigs.getByName("debug") {
            storeFile = file(ciDebugKey)
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
            storeType = "JKS"
        }
    }
    val signingFile = System.getenv("BOOKFETCH_SIGNING_FILE")
    if (!signingFile.isNullOrBlank()) {
        signingConfigs.create("distribution") {
            storeFile = file(signingFile)
            storePassword = requireNotNull(System.getenv("BOOKFETCH_STORE_PASSWORD"))
            keyAlias = requireNotNull(System.getenv("BOOKFETCH_KEY_ALIAS"))
            keyPassword = requireNotNull(System.getenv("BOOKFETCH_KEY_PASSWORD"))
        }
        buildTypes.getByName("release") {
            signingConfig = signingConfigs.getByName("distribution")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
// BUILD-002: F-Droid must prefer the highest compatible ABI code, with
// universal as a fallback. The next candidate must start at least 10 higher.
val abiVersionOffsets = mapOf(
    "armeabi-v7a" to 1,
    "arm64-v8a" to 2,
    "x86" to 3,
    "x86_64" to 4,
)
androidComponents {
    // Empty and LitRes prototype APKs are internal debug fixtures.
    if (providerSet != "yandex") beforeVariants(selector().withBuildType("release")) { it.enable = false }
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val base = output.versionCode.get()
            require(base >= 1040 && base % 10 == 0 && base <= 2_099_999_990) {
                "Invalid BookFetch versionCode base: $base"
            }
            val abi = output.filters.singleOrNull { it.filterType == ABI }?.identifier
            if (abi != null) {
                output.versionCode.set(base + abiVersionOffsets.getValue(abi))
            }
        }
    }
}
kotlin { jvmToolchain(17) }
ksp { arg("room.schemaLocation", "${projectDir}/schemas") }
dependencies {
    implementation(project(":provider-api"))
    implementation(project(":core"))
    implementation(project(":core-android"))
    if (withYandex) implementation(project(":provider-yandex"))
    if (withLitres) implementation(project(":provider-litres"))
    implementation(platform("androidx.compose:compose-bom:2025.08.00"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("androidx.room:room-runtime:2.8.4")
    implementation("androidx.room:room-ktx:2.8.4")
    ksp("androidx.room:room-compiler:2.8.4")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    testImplementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.08.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
