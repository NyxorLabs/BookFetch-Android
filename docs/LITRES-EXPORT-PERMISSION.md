# LITRES-EXPORT-PERMISSION — alpha.52

Refactor only: centralize source metadata permission rules in FoundationExportPermission.
- Text, PDF and audio handlers delegate their existing access checks.
- DRM, explicit denials, positive access evidence, format-specific subscription behavior, pending flags and diagnostic codes are preserved.
- Format, identifier, manifest, original file, official link and transfer integrity checks remain at their appropriate boundaries. No new endpoints, authentication changes or bypasses.
- New common permission-policy regression tests; existing export tests retained.
- CI and phone acceptance pending.
