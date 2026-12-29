#!/usr/bin/env python3
"""Offline regression tests for the exact signed upgrade baseline."""
import importlib.util
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location("upgrade", Path(__file__).with_name("select-upgrade-base.py"))
upgrade = importlib.util.module_from_spec(spec)
spec.loader.exec_module(upgrade)


class UpgradeBaseTest(unittest.TestCase):
    stable = {
        "versionCode": 15,
        "versionName": "3.0.2",
        "apkUrl": upgrade.BASE + "releases/Phantom-PDF-3.0.2.apk",
        "sha256": "54d351ed1b1769bd4059ca8a9727f39fb272291253f063e85e817f41f0e9a831",
        "size": 43555917,
    }

    def test_next_release_uses_current_stable(self):
        self.assertEqual(upgrade.select(self.stable, 16, "3.0.3"), upgrade.validated(self.stable))

    def test_same_version_uses_historical_baseline(self):
        self.assertEqual(upgrade.select(self.stable, 15, "3.0.2"), upgrade.validated(upgrade.LEGACY))

    def test_downgrade_or_mismatched_version_refused(self):
        for code, name in [(14, "3.0.1"), (15, "3.0.1"), (16, "3.0.2"), (16, "2.9.9")]:
            with self.subTest(code=code, name=name), self.assertRaises(ValueError):
                upgrade.select(self.stable, code, name)

    def test_invalid_manifest_refused(self):
        for patch in [
            {"apkUrl": "https://example.invalid/app.apk"},
            {"sha256": "not-a-digest"},
            {"size": 0},
            {"size": 65 * 1024 * 1024},
            {"versionCode": True},
            {"versionName": "../3.0.2"},
        ]:
            with self.subTest(patch=patch), self.assertRaises(ValueError):
                upgrade.select(dict(self.stable, **patch), 16, "3.0.3")


    def test_exact_v2_upgrade_asset_and_bound(self):
        v=dict(self.stable,apkUrl="https://github.com/georg1995105-hash/PhantomPDF/releases/download/v3.0.2/Phantom-PDF-3.0.2.apk",size=2_000_000_000)
        self.assertEqual(upgrade.validated(v)[4],2_000_000_000)
        for bad in (dict(v,size=2_000_000_001),dict(v,apkUrl=v["apkUrl"]+"?other"),dict(v,apkUrl=v["apkUrl"].replace("PhantomPDF","other"))):
            with self.assertRaises(ValueError):upgrade.validated(bad)

if __name__ == "__main__":
    unittest.main()
