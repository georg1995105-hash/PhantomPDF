# Phantom PDF • Releases
Independent Android PDF reader release channel. Offline reading, bookmarks and text search.
No relationship to Phantom VPN infrastructure.

- `releases/`: digitally signed Android APKs.
- `ota.json`: current release metadata, size and SHA-256.
- Manual publisher workflow verifies the package, version, APK signature and alignment before publishing the release and OTA metadata.
- The existing signing certificate is protected by an encrypted GitHub Actions secret; no private key is committed.
