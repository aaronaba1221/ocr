# Bundled tessdata (both flavors)

| File | Source | Licence | SHA-256 |
|---|---|---|---|
| `eng.traineddata` (4,113,088 bytes) | tesseract-ocr/tessdata_fast, repo HEAD `87416418657359cb625c412a48b6e1d6d41c29bd` (copied from `/workspace/ocr-bench/tessdata/fast/`, the exact file the benchmark used) | Apache-2.0 | `7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2` |

`TessDataInstaller` copies it to `<filesDir>/tesseract/tessdata/` on first use and verifies the SHA-256 (pinned in
`TessData.kt`). `androidResources.noCompress += "traineddata"` keeps it stored uncompressed in the APK.
English only in v1 (OcrLanguagePolicy.V1_ENGLISH_ONLY).
