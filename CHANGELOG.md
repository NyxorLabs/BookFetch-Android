# Changelog

## 1.0.0-alpha.4 (development)
- Experimental anonymous Yandex catalog search via native Kotlin provider.
- Result cards, cover images, pagination, cancellation and official book links.
- Add normalization tests and upstream MIT notice. No acquisitions yet.

## 1.0.0-alpha.3 (CI passed; device acceptance pending)
- Add manual Yandex OAuth developer preview with explicitly authorized Client ID and state-bound result validation.
- Store token in Android Keystore-backed AES-GCM vault with expiration and local removal.
- Add parser tests; Books API access remains unverified.

## 1.0.0-alpha.2 (CI passed; device acceptance pending)
- Add Room catalog and job database schema with DAOs.
- Persist theme and SAF folder selection in DataStore.
- Add system/Russian/English per-app language preference.
- Add provider contracts and registry unit tests.
- Prepare optional permanent distribution signing via Actions secrets.

## 1.0.0-alpha.1
- Native Kotlin/Compose scaffold, Russian/English, five screens and CI.
- Owner acceptance: 6/6 checks passed on Android.
