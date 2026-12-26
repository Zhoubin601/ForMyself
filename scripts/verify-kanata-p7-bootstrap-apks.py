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


def main():
    try:
        release = len(sys.argv) == 4 and sys.argv[1] == "--release"
        paths = sys.argv[2:] if release else sys.argv[1:]
        if len(paths) != 2:
            raise ValueError("expected app and companion APK")
        own, companion = read_plans(paths[0], release), read_plans(paths[1])
        if own != companion:
            raise ValueError("asset mismatch")
        prefix = "P7_RELEASE_" if release else "P7_"
        for label, value in own.items():
            print(f"{prefix}{label}_APK_PLAN_SHA256={hashlib.sha256(value).hexdigest()}")
        return 0
    except (OSError, RuntimeError, ValueError, zipfile.BadZipFile):
        print("P7_BOOTSTRAP_APK_PLAN_REFUSED", file=sys.stderr)
        return 1

if __name__ == "__main__":
    sys.exit(main())
