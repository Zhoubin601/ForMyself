"""Host-only checks for the APK plan evidence collector; no real APK/device."""
import hashlib
import pathlib
import subprocess
import sys
import tempfile
import unittest
import warnings
import zipfile

SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "scripts" / "verify-kanata-p7-bootstrap-apks.py"
ASSET = "assets/kanata-p7-bootstrap-v1.json"
PRESET = "assets/kanata-p7-default-preset-v1.json"
MIGRATION = "assets/kanata-p7-legacy-migration-catalog.json"

class BootstrapApkReportTest(unittest.TestCase):
    def test_exact_plan_and_closed_invalid_inventory(self):
        with tempfile.TemporaryDirectory() as root:
            app, companion = (pathlib.Path(root) / name for name in ("app.apk", "companion.apk"))
            def pack(path, entries):
                with warnings.catch_warnings():
                    warnings.simplefilter("ignore", UserWarning)
                    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
                        for name, value in entries:
                            archive.writestr(name, value)
                        archive.writestr(PRESET, b"preset-fixture")
                        archive.writestr(MIGRATION,b"catalog-fixture")
            pack(app, [(ASSET, b"fixture")])
            for entries, expected in (
                ([(ASSET, b"fixture")], True), ([], False),
                ([(ASSET, b"other")], False), ([(ASSET, b"")], False),
                ([(ASSET, b"x" * (4 * 1024 * 1024 + 1))], False),
                ([(ASSET, b"fixture"), (ASSET, b"fixture")], False),
            ):
                with self.subTest(expected=expected, entry_count=len(entries)):
                    pack(companion, entries)
                    result = subprocess.run([sys.executable, str(SCRIPT), str(app), str(companion)], capture_output=True, text=True)
                    self.assertEqual(result.returncode == 0, expected)
                    if expected:
                        self.assertEqual(result.stdout.strip().splitlines(), [
                            "P7_BOOTSTRAP_APK_PLAN_SHA256=" + hashlib.sha256(b"fixture").hexdigest(),
                            "P7_PRESET_APK_PLAN_SHA256=" + hashlib.sha256(b"preset-fixture").hexdigest(),
                            "P7_MIGRATION_CATALOG_APK_PLAN_SHA256=" + hashlib.sha256(b"catalog-fixture").hexdigest()])
                    else:
                        self.assertEqual(result.stderr.strip(), "P7_BOOTSTRAP_APK_PLAN_REFUSED")

    def test_unsigned_release_inventory_has_no_rehearsal_fixture_roots(self):
        with tempfile.TemporaryDirectory() as root:
            release, app = (pathlib.Path(root) / name for name in ("release.apk", "app.apk"))
            with zipfile.ZipFile(app, "w") as archive:
                archive.writestr(ASSET, b"fixture")
                archive.writestr(PRESET, b"preset-fixture")
                archive.writestr(MIGRATION,b"catalog-fixture")
            for bad in ("", "assets/kanata-p7-send-fixture.json", "assets/kanata-p7-legacy-migration-v1.json",
                        "assets/kanata-portable-catalog-v1.json", "assets/node_interop_populated.kpb1"):
                with self.subTest(bad=bad):
                    with zipfile.ZipFile(release, "w") as archive:
                        archive.writestr(ASSET, b"fixture")
                        archive.writestr(PRESET, b"preset-fixture")
                        archive.writestr(MIGRATION,b"catalog-fixture")
                        if bad:
                            archive.writestr(bad,b"fixture")
                    result = subprocess.run([sys.executable,str(SCRIPT),"--release",str(release),str(app)],capture_output=True,text=True)
                    self.assertEqual(result.returncode == 0, not bad)
                    if not bad:
                        self.assertEqual(result.stdout.strip().splitlines(),[
                            "P7_RELEASE_BOOTSTRAP_APK_PLAN_SHA256=" + hashlib.sha256(b"fixture").hexdigest(),
                            "P7_RELEASE_PRESET_APK_PLAN_SHA256=" + hashlib.sha256(b"preset-fixture").hexdigest(),
                            "P7_RELEASE_MIGRATION_CATALOG_APK_PLAN_SHA256=" + hashlib.sha256(b"catalog-fixture").hexdigest()])

    def test_matching_schema_without_matching_bounded_preset_is_refused(self):
        with tempfile.TemporaryDirectory() as root:
            app, companion = (pathlib.Path(root) / name for name in ("app.apk", "companion.apk"))
            with zipfile.ZipFile(app, "w") as archive:
                archive.writestr(ASSET, b"fixture")
                archive.writestr(PRESET, b"preset-fixture")
                archive.writestr(MIGRATION,b"catalog-fixture")
            for asset,other,good,limit in ((PRESET,MIGRATION,b"catalog-fixture",256*1024),
                                                (MIGRATION,PRESET,b"preset-fixture",512*1024)):
                for value in (None,b"",b"other",b"x"*(limit+1)):
                    with self.subTest(asset=asset,value_size=None if value is None else len(value)):
                        with zipfile.ZipFile(companion,"w",compression=zipfile.ZIP_DEFLATED) as archive:
                            archive.writestr(ASSET,b"fixture")
                            archive.writestr(other,good)
                            if value is not None:
                                archive.writestr(asset,value)
                        result=subprocess.run([sys.executable,str(SCRIPT),str(app),str(companion)],capture_output=True,text=True)
                        self.assertNotEqual(result.returncode,0)
                        self.assertEqual(result.stderr.strip(),"P7_BOOTSTRAP_APK_PLAN_REFUSED")

if __name__ == "__main__":
    unittest.main()
