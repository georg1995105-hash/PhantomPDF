# PDF Pro (PhantomPDF) — release channel

Independent Android document app. No relationship to Phantom VPN infrastructure.

## Download

- [Direct download of the latest signed APK](https://raw.githubusercontent.com/georg1995105-hash/PhantomPDF/main/releases/Phantom-PDF.apk) — fixed alias with the same bytes as the current OTA APK; no separate signing or build.
- [Latest GitHub release](https://github.com/georg1995105-hash/PhantomPDF/releases/latest) — permanent landing page for the latest published APK.
- [OTA metadata](https://raw.githubusercontent.com/georg1995105-hash/PhantomPDF/main/ota.json) — authoritative version, exact APK URL, size, SHA-256 and notes.
- [All releases](https://github.com/georg1995105-hash/PhantomPDF/releases) — previous signed APKs remain available.

## Source and maintenance

- [source](https://github.com/georg1995105-hash/PhantomPDF/tree/source) is the single canonical source branch (Android package `pro.veor.phantompdf`).
- `main` is the publication channel: only signed APKs under `releases/`, the current `ota.json`, and release-channel documentation/workflow entrypoints. Do not build the app from `main`.
- Dispatch **Build and publish Phantom PDF** on `source` or the reviewed `work/pdf-*` candidate. Match the version fields in `app/build.gradle.kts`; use the existing signing certificate. The legacy standalone publisher is retired.
- Direct distribution uses the built-in OTA updater. RuStore is built separately with `-PrustoreBuild=true` and does not request installer or internet permissions. Do not submit the direct OTA APK to RuStore.
- Keep all previous signed releases; never overwrite a published version or lower the current OTA version. Android data-safe recovery uses the last good source rebuilt with a **higher** versionCode and the same package/signing certificate; installing a lower APK over a newer one may fail. Export notes/attachments before any uninstall.
- No private signing key is committed. The existing encrypted Actions signing bundle is not to be replaced.
