# Persistent LitRes QA signing

The isolated QA APK uses package `ru.nyxor.bookfetch.litresqa`. It must be
signed with the same dedicated private key on every build. The QA key must
not be the production signing key or a public/shared debug key.

Configure repository Actions secrets `LITRES_QA_KEYSTORE_B64` and
`LITRES_QA_KEYSTORE_PASSWORD`, and repository Actions variable
`LITRES_QA_CERT_SHA256` (lowercase SHA-256 of the DER signer certificate).
The keystore is PKCS12, alias `bookfetch-litres-qa`, with the same key and
store password. Keep an encrypted offline backup of the key and password.

CI refuses to produce the QA artifact if the configuration is absent or
the key/APK fingerprint differs from the pinned certificate fingerprint.
The APK's signer fingerprint is included in SIGNER-SHA256.txt.

The previous ephemeral-debug-key QA APK may require a final uninstall.
After migrating, keep the same package and key and increase versionCode
for updates. Never uninstall the stable application.

## Alpha.54 — both providers

The primary signed QA artifact is now `BookFetch-All-1.2.0-alpha.54-qa`.
It includes Yandex and LitRes, using the existing authenticated LitRes
implementation and existing Yandex module. The package and dedicated QA
certificate are deliberately unchanged so the previous LitRes QA app can
be updated in place. The normal stable app remains separate. CI continues
to compile all four provider configurations; the public search-only QA
artifact remains a separate diagnostic build.

No production release or main-branch change is required.
