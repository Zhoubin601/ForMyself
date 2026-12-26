#!/usr/bin/env python3
"""Verify exact bounded canonical schema, preset and migration catalog plans in both APKs before installation."""
import hashlib
import sys
import zipfile

CANONICAL = (
    ("assets/kanata-p7-bootstrap-v1.json", 4 * 1024 * 1024, "BOOTSTRAP"),
    ("assets/kanata-p7-default-preset-v1.json", 256 * 1024, "PRESET"),
    ("assets/kanata-p7-legacy-migration-catalog.json", 512 * 1024, "MIGRATION_CATALOG"),
)
# Fixed generated QA-only roots, not arbitrary public web asset scanning.
QA_PREFIXES = (
    "assets/kanata-p7-legacy-migration-v1", "assets/kanata-p7-legacy-migration-device", "assets/kanata-p7-migrated-chat-fixture",
    "assets/kanata-p7-native-reply-context-device", "assets/kanata-p7-notification-platform-test",
    "assets/kanata-p7-send-fixture",
    "assets/kanata-p7-interop-ciphertext", "assets/kanata-portable-catalog-v1",
    "assets/node_interop_populated",
)

def read_plans(apk, release=False):
    with zipfile.ZipFile(apk) as archive:
        names = archive.infolist()
        if release and any(entry.filename.startswith(QA_PREFIXES) for entry in names):
            raise ValueError("isolated fixture in release asset inventory")
        plans = {}
        for asset, maximum, label in CANONICAL:
            matching = [entry for entry in names if entry.filename == asset]
            if len(matching) != 1 or not 0 < matching[0].file_size <= maximum:
                raise ValueError("invalid canonical asset inventory")
            with archive.open(matching[0]) as source:
                value = source.read(maximum + 1)
            if not 0 < len(value) <= maximum or len(value) != matching[0].file_size:
                raise ValueError("invalid canonical asset length")
            plans[label] = value
        return plans


APP_DRIVER = "assets/kanata-app-legacy-migration-driver.js"
APP_DRIVER_DIGEST = "assets/kanata-app-legacy-migration-driver.sha256"

def read_app_driver(apk, expected):
    with zipfile.ZipFile(apk) as archive:
        names = archive.infolist()
        if not expected:
            if any(entry.filename in (APP_DRIVER, APP_DRIVER_DIGEST) for entry in names):
                raise ValueError("app-owned driver incorrectly packaged in test companion")
            return None
        values = []
        for member, maximum in ((APP_DRIVER, 2 * 1024 * 1024), (APP_DRIVER_DIGEST, 65)):
            found = [entry for entry in names if entry.filename == member]
            if len(found) != 1 or not 0 < found[0].file_size <= maximum:
                raise ValueError("invalid app driver inventory")
            with archive.open(found[0]) as source:
                value = source.read(maximum + 1)
            if len(value) != found[0].file_size or len(value) > maximum:
                raise ValueError("invalid app driver length")
            values.append(value)
        digest = hashlib.sha256(values[0]).hexdigest()
        if values[1] != (digest + "\n").encode("ascii"):
            raise ValueError("app driver digest mismatch")
        return digest

def main():
    try:
        release = len(sys.argv) == 4 and sys.argv[1] == "--release"
        paths = sys.argv[2:] if release else sys.argv[1:]
        if len(paths) != 2:
            raise ValueError("expected app and companion APK")
        own, companion = read_plans(paths[0], release), read_plans(paths[1])
        if own != companion:
            raise ValueError("asset mismatch")
        driver = read_app_driver(paths[0], True)
        other_driver = read_app_driver(paths[1], release)
        if release and driver != other_driver:
            raise ValueError("debug and release driver mismatch")
        prefix = "P7_RELEASE_" if release else "P7_"
        for label, value in own.items():
            print(f"{prefix}{label}_APK_PLAN_SHA256={hashlib.sha256(value).hexdigest()}")
        print(f"{prefix}APP_MIGRATION_DRIVER_SHA256={driver}")
        return 0
    except (OSError, RuntimeError, ValueError, zipfile.BadZipFile):
        print("P7_BOOTSTRAP_APK_PLAN_REFUSED", file=sys.stderr)
        return 1

if __name__ == "__main__":
    sys.exit(main())
