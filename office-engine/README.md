# Office viewer

PDF Pro uses the MIT-licensed [@silurus/ooxml](https://github.com/yukiyokotani/office-open-xml-viewer) engine and its OpenDocument and legacy Office companions, all pinned to 0.91.1 with npm integrity hashes. Upstream copyright is Yuki Yokotani (2026). Each package's LICENSE and THIRD_PARTY_NOTICES.md is copied into the distributed APK assets. Only generated runtime artifacts are bundled (not TypeScript declarations or the Node entry point). The preparation script resolves one fixed companion module path per add-on to a local relative import. No external engine assets are downloaded at runtime.

Supported in the read-only preview:
* DOCX, XLSX, PPTX.
* ODT, ODS, ODP: experimental OpenDocument support; visual fidelity may differ.
* DOC, XLS, PPT (Office 97–2003 CFB): bounded experimental subset; unsupported elements or encryption can cause the file to be rejected. Macros, embedded actions, or active content are not executed.

A modern Android System WebView is necessary for Wasm/module workers. There is no JavaScript interface into Android, there are no external font sources, click-through links are disabled, the WebView cannot access arbitrary files or network URLs, and the document is served only through a synthetic local origin. Files are capped at 32MB (legacy 16MB); archive entries are independently checked before browser parsing (maximum 4096 entries, 32MB per entry, 96MB total inflated).

## Reproducible tests

From the repository root:

```sh
npm --prefix office-engine ci --ignore-scripts --no-audit --no-fund
python office-engine/smoke.py
```

The browser test needs Python packages playwright, python-docx, openpyxl, python-pptx and a Chromium executable (either Playwright-installed or set CHROMIUM_PATH). It generates small, real OOXML and ODF fixtures locally, blocks all requests outside the local test server, and checks actual canvas pixels, JavaScript errors, and external requests. To include old formats, set LEGACY_OFFICE_FIXTURES to a directory with Apache POI test-data fixtures `SampleDoc.doc`, `Simple.xls`, and `pictures.ppt` from commit `2915fbea02307270f9137d678ffaa79343f97f18` of [apache/poi](https://github.com/apache/poi); the files are not redistributed here.

Android instrumentation additionally checks exact local-origin request boundaries and opens one DOCX through the installed application's library, verifying that a nonblank canvas was painted with WebView network access disabled.
