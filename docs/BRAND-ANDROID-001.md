# BRAND-ANDROID-001

Owner approved the existing BookFetch mark and light lavender background on 2026-12-06. Original geometry from NyxorLabs/BookFetch docs/assets/bookfetch-catalog-icon.svg is retained in docs/assets/bookfetch-mark.svg; Android vector gradients are adapted from the SVG. The adaptive icon uses a 108 dp foreground with the mark centered in the safe area, a separate #F2EFFF background and a monochrome silhouette for Android 13+. The same adaptive resource is used for icon and roundIcon; launcher supplies the mask. Minimum API 26. The notification glyph remains unchanged.

Catalog preview: docs/assets/bookfetch-android-icon.svg (512×512). Export to PNG using any SVG renderer, e.g. `rsvg-convert -w 512 -h 512 docs/assets/bookfetch-android-icon.svg -o BookFetch-Android-icon.png`. Physical launcher masks/themed icon appearance still require visual inspection; CI compilation is not such inspection.
