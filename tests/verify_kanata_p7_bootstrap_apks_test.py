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
DRIVER = "assets/kanata-app-legacy-migration-driver.js"
DRIVER_HASH = "assets/kanata-app-legacy-migration-driver.sha256"
DRIVER_BYTES = b"fixture-code-only"

def pack_driver(archive, code=DRIVER_BYTES, digest=None):
    archive.writestr(DRIVER, code)
    archive.writestr(DRIVER_HASH, digest if digest is not None else hashlib.sha256(code).hexdigest() + "\n")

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
                        if path == app:
                            pack_driver(archive)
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
                            "P7_MIGRATION_CATALOG_APK_PLAN_SHA256=" + hashlib.sha256(b"catalog-fixture").hexdigest(),
                            "P7_APP_MIGRATION_DRIVER_SHA256=" + hashlib.sha256(DRIVER_BYTES).hexdigest()])
                    else:
                        self.assertEqual(result.stderr.strip(), "P7_BOOTSTRAP_APK_PLAN_REFUSED")

    def test_unsigned_release_inventory_has_no_rehearsal_fixture_roots(self):
        with tempfile.TemporaryDirectory() as root:
            release, app = (pathlib.Path(root) / name for name in ("release.apk", "app.apk"))
            with zipfile.ZipFile(app, "w") as archive:
                archive.writestr(ASSET, b"fixture")
                archive.writestr(PRESET, b"preset-fixture")
                archive.writestr(MIGRATION,b"catalog-fixture")
                pack_driver(archive)
            for bad in ("", "assets/kanata-p7-send-fixture.json", "assets/kanata-p7-legacy-migration-v1.json",
                        "assets/kanata-portable-catalog-v1.json", "assets/node_interop_populated.kpb1"):
                with self.subTest(bad=bad):
                    with zipfile.ZipFile(release, "w") as archive:
                        archive.writestr(ASSET, b"fixture")
                        archive.writestr(PRESET, b"preset-fixture")
                        archive.writestr(MIGRATION,b"catalog-fixture")
                        pack_driver(archive)
                        if bad:
                            archive.writestr(bad,b"fixture")
                    result = subprocess.run([sys.executable,str(SCRIPT),"--release",str(release),str(app)],capture_output=True,text=True)
                    self.assertEqual(result.returncode == 0, not bad)
                    if not bad:
                        self.assertEqual(result.stdout.strip().splitlines(),[
                            "P7_RELEASE_BOOTSTRAP_APK_PLAN_SHA256=" + hashlib.sha256(b"fixture").hexdigest(),
                            "P7_RELEASE_PRESET_APK_PLAN_SHA256=" + hashlib.sha256(b"preset-fixture").hexdigest(),
                            "P7_RELEASE_MIGRATION_CATALOG_APK_PLAN_SHA256=" + hashlib.sha256(b"catalog-fixture").hexdigest(),
                            "P7_RELEASE_APP_MIGRATION_DRIVER_SHA256=" + hashlib.sha256(DRIVER_BYTES).hexdigest()])

    def test_matching_schema_without_matching_bounded_preset_is_refused(self):
        with tempfile.TemporaryDirectory() as root:
            app, companion = (pathlib.Path(root) / name for name in ("app.apk", "companion.apk"))
            with zipfile.ZipFile(app, "w") as archive:
                archive.writestr(ASSET, b"fixture")
                archive.writestr(PRESET, b"preset-fixture")
                archive.writestr(MIGRATION,b"catalog-fixture")
                pack_driver(archive)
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

    def test_app_driver_inventory_digest_and_companion_isolation(self):
        with tempfile.TemporaryDirectory() as root:
            app, companion = (pathlib.Path(root) / name for name in ("app.apk", "companion.apk"))
            def pack(path, driver=None):
                with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
                    archive.writestr(ASSET,b"fixture")
                    archive.writestr(PRESET,b"preset-fixture")
                    archive.writestr(MIGRATION,b"catalog-fixture")
                    if driver is not None:
                        pack_driver(archive,*driver)
            pack(companion)
            for driver in (None, (b"",), (b"code",b"0"*64+b"\n"), (b"x"*(2*1024*1024+1),)):
                pack(app,driver)
                result=subprocess.run([sys.executable,str(SCRIPT),str(app),str(companion)],capture_output=True,text=True)
                self.assertNotEqual(result.returncode,0)
            pack(app,(DRIVER_BYTES,))
            pack(companion,(DRIVER_BYTES,))
            result=subprocess.run([sys.executable,str(SCRIPT),str(app),str(companion)],capture_output=True,text=True)
            self.assertNotEqual(result.returncode,0)
            pack(companion,(b"different code",))
            result=subprocess.run([sys.executable,str(SCRIPT),"--release",str(app),str(companion)],capture_output=True,text=True)
            self.assertNotEqual(result.returncode,0)

if __name__ == "__main__":
    unittest.main()
