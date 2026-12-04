# BookFetch for Android

Native standalone Android app. Kotlin, Jetpack Compose, no Python, server or Docker.

## Status: 1.0.0-alpha.1 foundation

This is an interface scaffold, not yet a downloader. Includes five screens, English and Russian system-locale strings, and light/dark system theme. No credentials, network permissions or provider integration. Initial icon is temporary. License must be finalized before public distribution.

## Build

JDK 17, Gradle 8.13, Android SDK 36, Build Tools 35.0.0. Run `gradle :app:lintDebug :app:assembleDebug`. The CI workflow uploads a debug APK; a persistent release signing key is not configured. Gradle wrapper is not yet committed.

## Next

Provider interfaces and local queue database; OPDS 1.x/2.0 and permitted direct acquisitions; persisted download jobs; Android storage picker; audio handling; authorized provider integration. Do not copy server-specific authentication or deployment code.
