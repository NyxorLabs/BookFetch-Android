# LITRES-COMIC-004 — alpha.50
Evidence: https://github.com/NyxorLabs/BookFetch-QA/blob/main/litres/comic-004/20261210T022515Z.json
- Acquired free PDF: 74748209, two original PDF entries, primary release present.
- Active subscription PDF: 70400401, is_subscription_art=false.
- DRM negative control: 70429849, PDF manifest present despite DRM.
- Recognize acquired/free and active subscription PDF candidates while retaining explicit protections and current access evidence. Main release only; never choose a preview or try an alternative after refusal.
- Shared explicit-denial and protection predicate for PDF, text and audio. Free text/audio candidates require positive acquisition or explicit download permission; no inference from catalog metadata alone.
- Existing text subscription and audio subscription checks retained. No changes to authentication, link endpoints or Yandex.
- New synthetic tests; free text/audio live verification still pending. User reports official PDF download verification; APK acceptance pending.
