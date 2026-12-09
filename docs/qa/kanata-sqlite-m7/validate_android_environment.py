#!/usr/bin/env python3
"""R6 guest environment gate; no ADB, host RAM or benchmark results are inferred here."""
import json
import re
import sys
from pathlib import Path

EXPECTED = dict(api=34, target='google_apis', abi='x86_64', acceleration='KVM', accel='on', ramMiB=2048, cores=2)
# Linux /proc/meminfo kB means KiB. Allow up to 512 MiB reserved/unavailable
# to the kernel; this is an environment sanity interval, not a performance gate.
MIN_KIB = 1536 * 1024
MAX_KIB = 2048 * 1024
COMMANDS = ('meminfo', 'getprop', 'uname', 'cpu-online')


def parse_memtotal(raw):
    lines = [line for line in raw.replace('\r\n', '\n').split('\n') if re.match(r'^[ \t]*MemTotal\b', line)]
    if len(lines) != 1:
        raise ValueError('expected exactly one MemTotal field')
    match = re.fullmatch(r'MemTotal:[ \t]+([1-9][0-9]{0,9})[ \t]+kB[ \t]*', lines[0])
    if not match:
        raise ValueError('invalid MemTotal field: expected a positive decimal integer in kB')
    return int(match.group(1))


def prop(raw, key):
    lines = [line for line in raw.splitlines() if line.startswith(f'[{key}]')]
    if len(lines) != 1:
        raise ValueError(f'expected exactly one {key} property')
    match = re.fullmatch(r'\[' + re.escape(key) + r'\]: \[([^\[\]\r\n]+)\]', lines[0])
    if not match or not match.group(1).strip():
        raise ValueError(f'invalid or empty {key} property')
    return match.group(1)


def one_line(raw, pattern, label):
    lines = raw.splitlines()
    if len(lines) != 1 or not re.fullmatch(pattern, lines[0]):
        raise ValueError(f'invalid or missing {label}')
    return lines[0]


def validate(directory, candidate):
    errors = []
    observed = dict(serial=None, memTotalKiB=None, api=None, abi=None, release=None,
                    fingerprint=None, product=None, kernel=None, cpuOnline=None)

    def read(name):
        return (directory / name).read_bytes().decode('utf-8').replace('\r\n', '\n')

    def attempt(label, action):
        try:
            return action()
        except (OSError, UnicodeError, ValueError) as exc:
            errors.append(f'{label}: {exc}')
            return None

    if not re.fullmatch(r'[0-9a-f]{40}', candidate):
        errors.append('invalid candidate SHA')
    expected_lines = [f'candidate={candidate}', *(f'{k}={v}' for k, v in EXPECTED.items())]
    expected = attempt('expected workflow config', lambda: read('environment-expected.txt').splitlines())
    if expected != expected_lines:
        errors.append('expected workflow config or candidate mismatch')
    serial = attempt('guest serial', lambda: one_line(read('guest-serial.txt'), r'emulator-[0-9]+', 'emulator serial'))
    observed['serial'] = serial
    exits = attempt('guest capture exit statuses', lambda: read('guest-command-exits.txt').splitlines())
    if exits != [f'{name}=0' for name in COMMANDS]:
        errors.append('guest capture failed, missing or ambiguous command exit statuses')

    mem = attempt('guest /proc/meminfo', lambda: parse_memtotal(read('guest-meminfo.txt')))
    observed['memTotalKiB'] = mem
    if mem is not None and not MIN_KIB <= mem <= MAX_KIB:
        errors.append(f'guest MemTotal {mem} KiB outside [{MIN_KIB}, {MAX_KIB}] KiB for requested 2048 MiB')
    raw = attempt('guest getprop', lambda: read('guest-getprop.txt'))
    if raw is not None:
        for name, key in (('api', 'ro.build.version.sdk'), ('abi', 'ro.product.cpu.abi'),
                          ('release', 'ro.build.version.release'), ('fingerprint', 'ro.build.fingerprint'),
                          ('product', 'ro.product.name')):
            observed[name] = attempt(key, lambda: prop(raw, key))
        if observed['api'] != str(EXPECTED['api']):
            errors.append('guest API mismatch (expected 34)')
        if observed['abi'] != EXPECTED['abi']:
            errors.append('guest primary ABI mismatch (expected x86_64)')
    observed['kernel'] = attempt('guest uname', lambda: one_line(read('guest-uname.txt'), r'Linux[ \t]+[^\r\n]+', 'Linux kernel identity'))
    observed['cpuOnline'] = attempt('guest CPU online', lambda: one_line(read('guest-cpu-online.txt'), r'(?:0-1|0,1)', 'two online guest CPUs'))
    return dict(status='PASS' if not errors else 'FAILED_OR_INCOMPLETE', candidate=candidate,
                expected=EXPECTED, memTotalAcceptanceKiB=dict(min=MIN_KIB, max=MAX_KIB),
                observed=observed, errors=errors,
                scope='hosted Linux KVM configuration with observed Android guest; not M0 or P7 WHPX')


def main():
    if len(sys.argv) != 3:
        sys.exit('usage: validate_android_environment.py ARTIFACT_DIR CANDIDATE_SHA')
    directory = Path(sys.argv[1])
    result = validate(directory, sys.argv[2])
    output = json.dumps(result, indent=2) + '\n'
    (directory / 'environment-result.json').write_text(output, encoding='utf-8')
    print(output, end='')
    return int(result['status'] != 'PASS')


if __name__ == '__main__':
    sys.exit(main())
