#!/usr/bin/env python3
"""Verify exact bounded schema asset in the two built APKs, before installation."""
import hashlib
import sys
import zipfile

ASSET = "assets/kanata-p7-bootstrap-v1.json"
MAX_BYTES = 4 * 1024 * 1024
# Fixed generated QA-only roots, not arbitrary public web asset scanning.
QA_PREFIXES = (
    "assets/kanata-p7-legacy-migration-", "assets/kanata-p7-migrated-chat-fixture",
    "assets/kanata-p7-native-reply-context-device", "assets/kanata-p7-notification-platform-test",
    "assets/kanata-p7-send-fixture", "assets/kanata-p7-default-preset-v1",
    "assets/kanata-p7-interop-ciphertext", "assets/kanata-portable-catalog-v1",
    "assets/node_interop_populated",
)

def read_plan(apk, release=False):
    with zipfile.ZipFile(apk) as archive:
        names = archive.infolist()
        if release and any(entry.filename.startswith(QA_PREFIXES) for entry in names):
            raise ValueError("isolated fixture in release asset inventory")
        matching = [entry for entry in names if entry.filename == ASSET]
        if len(matching) != 1 or not 0 < matching[0].file_size <= MAX_BYTES:
            raise ValueError("invalid bootstrap asset inventory")
        with archive.open(matching[0]) as source:
            value = source.read(MAX_BYTES + 1)
        if not 0 < len(value) <= MAX_BYTES or len(value) != matching[0].file_size:
            raise ValueError("invalid bootstrap asset length")
        return value

def main():
    try:
        release = len(sys.argv) == 4 and sys.argv[1] == "--release"
        paths = sys.argv[2:] if release else sys.argv[1:]
        if len(paths) != 2:
            raise ValueError("expected app and companion APK")
        own, companion = read_plan(paths[0], release), read_plan(paths[1])
        if own != companion:
            raise ValueError("asset mismatch")
        marker = "P7_RELEASE_BOOTSTRAP_APK_PLAN_SHA256" if release else "P7_BOOTSTRAP_APK_PLAN_SHA256"
        print(f"{marker}={hashlib.sha256(own).hexdigest()}")
        return 0
    except (OSError, RuntimeError, ValueError, zipfile.BadZipFile):
        print("P7_BOOTSTRAP_APK_PLAN_REFUSED", file=sys.stderr)
        return 1

if __name__ == "__main__":
    sys.exit(main())
