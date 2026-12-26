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
                        self.assertEqual(result.stdout.strip(), "P7_BOOTSTRAP_APK_PLAN_SHA256=" + hashlib.sha256(b"fixture").hexdigest())
                    else:
                        self.assertEqual(result.stderr.strip(), "P7_BOOTSTRAP_APK_PLAN_REFUSED")

    def test_unsigned_release_inventory_has_no_rehearsal_fixture_roots(self):
        with tempfile.TemporaryDirectory() as root:
            release, app = (pathlib.Path(root) / name for name in ("release.apk", "app.apk"))
            with zipfile.ZipFile(app, "w") as archive:
                archive.writestr(ASSET, b"fixture")
            for bad in ("", "assets/kanata-p7-send-fixture.json", "assets/kanata-p7-legacy-migration-v1.json",
                        "assets/kanata-portable-catalog-v1.json", "assets/node_interop_populated.kpb1"):
                with self.subTest(bad=bad):
                    with zipfile.ZipFile(release, "w") as archive:
                        archive.writestr(ASSET, b"fixture")
                        if bad:
                            archive.writestr(bad,b"fixture")
                    result = subprocess.run([sys.executable,str(SCRIPT),"--release",str(release),str(app)],capture_output=True,text=True)
                    self.assertEqual(result.returncode == 0, not bad)
                    if not bad:
                        self.assertEqual(result.stdout.strip(),"P7_RELEASE_BOOTSTRAP_APK_PLAN_SHA256=" + hashlib.sha256(b"fixture").hexdigest())

if __name__ == "__main__":
    unittest.main()
