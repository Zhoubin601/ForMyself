#!/usr/bin/env python3
"""Validate the effective Android logging setting before the test submits credentials."""

import json
import sys
from zipfile import BadZipFile, ZipFile

CONFIG = "assets/capacitor.config.json"
CONFIG_BYTES = 65536


def _unique_object(items):
    obj = {}
    for key, value in items:
        if key in obj:
            raise ValueError("Ambiguous Capacitor configuration")
        obj[key] = value
    return obj


def assert_silent_android_config(apk):
    with ZipFile(apk) as archive:
        configs = [item for item in archive.infolist() if item.filename == CONFIG]
        if len(configs) != 1:
            raise ValueError("Expected exactly one packaged Capacitor configuration")
        with archive.open(configs[0]) as entry:
            raw = entry.read(CONFIG_BYTES + 1)
    if len(raw) > CONFIG_BYTES:
        raise ValueError("Packaged Capacitor configuration exceeds audit bound")

    config = json.loads(raw, object_pairs_hook=_unique_object)
    if not isinstance(config, dict) or config.get("loggingBehavior") != "none":
        raise ValueError("Packaged P7 Capacitor logging must be disabled")
    android = config.get("android", {})
    # Capacitor reads android.loggingBehavior before the top-level default.
    if not isinstance(android, dict) or android.get("loggingBehavior", "none") != "none":
        raise ValueError("Packaged P7 Android logging must be disabled")


if __name__ == "__main__":
    try:
        if len(sys.argv) != 2:
            raise ValueError("Expected one APK path")
        assert_silent_android_config(sys.argv[1])
    except (BadZipFile, OSError, ValueError, RuntimeError):
        # Never expose arbitrary values from packaged configuration or filenames.
        raise SystemExit("P7 APK audit refused: ambiguous configuration or logging not disabled") from None
