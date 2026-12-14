#!/usr/bin/env python3
"""Exercise the actual APK audit with minimal synthetic zip files."""

from pathlib import Path
from subprocess import run
from sys import executable
from tempfile import TemporaryDirectory
from unittest import TestCase, main
from warnings import catch_warnings, simplefilter
from zipfile import ZipFile

AUDIT = Path(__file__).with_name("verify-silent-capacitor-config.py")
CONFIG = "assets/capacitor.config.json"
SILENT = '{"loggingBehavior":"none"}'


class AuditTest(TestCase):
    def check_packaged(self, entries, accepted):
        with TemporaryDirectory() as tmp:
            apk = Path(tmp) / "test.apk"
            with ZipFile(apk, "w") as archive, catch_warnings():
                simplefilter("ignore", UserWarning)
                for name, data in entries:
                    archive.writestr(name, data)
            result = run([executable, AUDIT, apk], capture_output=True, check=False)
            self.assertEqual(result.returncode, 0 if accepted else 1)
            if not accepted:
                self.assertIn(b"P7 APK audit refused:", result.stderr)

    def test_silent_default_and_android_override(self):
        for config in [SILENT, '{"loggingBehavior":"none","android":{"loggingBehavior":"none"}}']:
            with self.subTest(config=config):
                self.check_packaged([(CONFIG, config)], True)

    def test_refuses_non_silent_or_ambiguous_android_configs(self):
        for config in [
            '{"loggingBehavior":"none","android":{"loggingBehavior":"production"}}',
            '{"loggingBehavior":"none","android":{"loggingBehavior":"debug"}}',
            '{"loggingBehavior":"none","android":null}',
            '{"loggingBehavior":"debug","loggingBehavior":"none"}',
            '{"android":{"captureInput":true}}',
        ]:
            with self.subTest(config=config):
                self.check_packaged([(CONFIG, config)], False)

    def test_refuses_missing_duplicate_and_oversized_zip_entries(self):
        for entries in [
            [("other.json", SILENT)],
            [(CONFIG, SILENT), (CONFIG, SILENT)],
            [(CONFIG, SILENT + " " * 65536)],
        ]:
            self.check_packaged(entries, False)


if __name__ == "__main__":
    main()
