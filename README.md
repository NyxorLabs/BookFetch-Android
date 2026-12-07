<div align="center">

<img src="docs/assets/bookfetch-android-icon.svg" width="128" height="128" alt="BookFetch">

# BookFetch for Android

**Books and audiobooks — directly on your Android device.**

[![Android CI](https://github.com/NyxorLabs/BookFetch-Android/actions/workflows/android-ci.yml/badge.svg)](https://github.com/NyxorLabs/BookFetch-Android/actions/workflows/android-ci.yml)
[![License](https://img.shields.io/badge/license-PolyForm%20Noncommercial-7054dc)](LICENSE)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3ddc84)](https://www.android.com/)

[Download APK](https://github.com/NyxorLabs/BookFetch-Android/releases) · [Русский](README.ru.md) · [Server edition](https://github.com/NyxorLabs/BookFetch) · [Report a problem](https://github.com/NyxorLabs/BookFetch-Android/issues)

</div>

BookFetch is a standalone native Android application for downloading books and audiobooks from supported sources for offline use, where export is authorized. It runs on your phone or tablet without a server, Docker or Python.

## Features

> The comic features below are available in the 1.1.0 release candidate. The published stable version 1.0.0 does not include them yet.

- Search the Yandex Books catalog, view covers and book details, and sign in with Yandex ID.
- Export supported, authorized e-books in EPUB format, including combining selected text serial episodes into one EPUB.
- Export supported, authorized comics as CBZ or PDF (1.1.0 candidate), excluding matched redundant previews while retaining original JPEG streams and page order. PNG PDF export has format and size limits.
- Save audiobooks as chapter files or a supported merged audio file (M4A, M4B or MP3); use processing profiles for conversion.
- Manage a persistent background download queue with progress, pause/resume, cancellation and up to four concurrent transfers.
- Save to Downloads or a user-selected folder. Open completed books in your preferred reader or player.
- Russian and English interface, light/dark/system themes, adaptive phone and tablet layouts.

The first release focuses on Yandex Books. OPDS and LitRes are planned, not currently available. BookFetch does not provide an internal book reader or audiobook player.

## Installation

Download an APK from [Releases](https://github.com/NyxorLabs/BookFetch-Android/releases). Android 8.0 (API 26) or newer is required.

| APK variant | Device |
| --- | --- |
| `arm64-v8a` | Most modern Android phones and tablets |
| `armeabi-v7a` | Older 32-bit ARM devices |
| `x86_64` | 64-bit x86 devices and emulators |
| `x86` | 32-bit x86 devices |
| `universal` | All supported architectures; choose this if unsure |

Choose one APK, not all five. Android may ask permission to install apps from the browser or file manager. Install updates over the existing official installation to retain your settings and download history. All official variants use the same application ID and signing certificate.

## Getting started

1. Open **Catalogs → Yandex Books** and sign in with your own Yandex ID.
2. Search for a book or audiobook and select an available export.
3. For audiobooks, select source quality and a processing profile if needed. For comics in 1.1.0, choose CBZ or PDF.
4. Confirm that you are authorized to export the content, then start the download.
5. Follow the transfer in **Downloads** and open the completed item from **My books**.

The default destination is the system Downloads folder. A custom directory can be selected in Settings. Authentication is local to your device; no BookFetch server or separate BookFetch account is required.

## Important limitations

BookFetch is an independent project, not affiliated with Yandex or Bookmate. Provider interfaces may change or become unavailable. A subscription, login or visible catalog entry is not itself permission to export or redistribute content. Use only material you are authorized to export; the app does not remove DRM or bypass access controls. Android background restrictions and external storage providers may interrupt transfers. If a final save outcome cannot be established, BookFetch blocks automatic retry until the user checks the destination.

## Build and contribute

Kotlin, Jetpack Compose, Room and Android Gradle Plugin. See [build instructions and corresponding source](native/mp3/DISTRIBUTION.md) for the exact toolchain, native LAME build, local signing and library replacement. See [ABI packaging](docs/ABI-APKS.md) and [changelog](CHANGELOG.md). Report problems in Issues and share reproducible steps without tokens, signed URLs or copyrighted book contents.

## License

The authorized first-party code is licensed under [PolyForm Noncommercial 1.0.0](LICENSE): public source, noncommercial use and modification. Third-party components retain their original terms. See [NOTICE](NOTICE.md), [third-party license register](THIRD_PARTY_LICENSES.md) and [LAME distribution instructions](native/mp3/DISTRIBUTION.md). Official release assets include exact corresponding source and checksums. The separate LGPL interoperability permission in NOTICE is preserved.

**NyxorLabs / SNAK84**
