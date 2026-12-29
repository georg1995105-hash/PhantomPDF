#!/usr/bin/env python3
"""Select the verified signed APK for an in-place upgrade test."""
import json
import re
import sys
from pathlib import Path

BASE = "https://raw.githubusercontent.com/georg1995105-hash/PhantomPDF/main/"
LEGACY = {
    "versionCode": 12,
    "versionName": "2.1.2",
    "apkUrl": BASE + "releases/Phantom-PDF-2.1.2.apk",
    "sha256": "1ab745ba865e7c7fcd37bd92302f9a026bfff3c8a065cbe7b2b9ad1798a6aaf7",
    "size": 25363478,
}


def validated(m):
    code, name, url, sha, size = (m[k] for k in ("versionCode", "versionName", "apkUrl", "sha256", "size"))
    if type(code) is not int or code <= 0:
        raise ValueError("Invalid published versionCode")
    if not isinstance(name, str) or not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", name):
        raise ValueError("Invalid published versionName")
    raw=BASE + "releases/Phantom-PDF-" + name + ".apk"
    asset="https://github.com/georg1995105-hash/PhantomPDF/releases/download/v"+name+"/Phantom-PDF-"+name+".apk"
    if url not in (raw, asset):
        raise ValueError("Unexpected published APK location")
    if not isinstance(sha, str) or not re.fullmatch(r"[0-9a-f]{64}", sha):
        raise ValueError("Invalid published APK SHA-256")
    if type(size) is not int or not 0 < size <= (64 * 1024 * 1024 if url==raw else 2_000_000_000):
        raise ValueError("Invalid published APK size")
    return code, name, url, sha, size


def select(current, target_code, target_name):
    current_code, current_name, *_ = validated(current)
    if target_code < current_code:
        raise ValueError("Candidate is older than the stable OTA")
    if target_code == current_code:
        if target_name != current_name or target_code <= LEGACY["versionCode"]:
            raise ValueError("Invalid same-version verification target")
        # Current-version verification still exercises a real historical update.
        return validated(LEGACY)
    if not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", target_name):
        raise ValueError("Invalid candidate versionName")
    if tuple(map(int, target_name.split("."))) <= tuple(map(int, current_name.split("."))):
        raise ValueError("Candidate versionName must increase")
    # A new release must test the current stable APK users actually have.
    return validated(current)


def main():
    manifest, code, name = sys.argv[1:]
    for value in select(json.loads(Path(manifest).read_text()), int(code), name):
        print(value)


if __name__ == "__main__":
    main()
