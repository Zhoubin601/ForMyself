#!/usr/bin/env python3
"""R7/R8 hosted-only emulator option receipt, separate from R6 guest and performance gates."""
import hashlib
import json
import os
import re
import subprocess
import sys
from pathlib import Path

from validate_android_environment import MIN_KIB, MAX_KIB, parse_memtotal

VERSION = '37.3.10.0'
BUILD = '16970787'
HEADLESS_ENGINE = 'qemu/linux-x86_64/qemu-system-x86_64-headless'
PROFILE = 'api34-google_apis-x86_64-kvm-2048mib-2cores-lowram'
HELP_PATTERN = r'(?im)^[ \t]*-lowram[ \t]+[^\r\n]*low[ -]+ram[^\r\n]*$'
VERSION_PATTERN = r'(?i)\bAndroid emulator version ([0-9.]+)\s+\(build_id ([0-9]+)\)'


def expected_lines(candidate):
    return [f'candidate={candidate}', f'profile={PROFILE}', f'emulatorVersion={VERSION}',
            f'emulatorBuild={BUILD}', 'memoryMiB=2048', 'option=-lowram', 'diagnosticOption=-debug-init']


def digest(path):
    h = hashlib.sha256()
    with path.open('rb') as stream:
        for data in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(data)
    return h.hexdigest()


def read(directory, name):
    return (directory / name).read_text(encoding='utf-8')


def capture(directory, name, command):
    """Keep stdout/stderr separately and explicit status, even for timeouts."""
    rc, stdout, stderr = 125, b'', b''
    try:
        result = subprocess.run(command, capture_output=True, timeout=30, check=False)
        rc, stdout, stderr = result.returncode, result.stdout, result.stderr
    except subprocess.TimeoutExpired as exc:
        rc, stdout, stderr = 124, exc.stdout or b'', (exc.stderr or b'') + b'\ncommand timed out\n'
    except OSError as exc:
        stderr = str(exc).encode('utf-8', errors='replace')
    (directory / f'{name}.stdout.txt').write_bytes(stdout)
    (directory / f'{name}.stderr.txt').write_bytes(stderr)
    (directory / f'{name}.exit.txt').write_text(f'{rc}\n', encoding='ascii')


def json_object(directory, name):
    def unique(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ValueError(f'duplicate {name} key {key}')
            result[key] = value
        return result

    result = json.loads(read(directory, name), object_pairs_hook=unique)
    if not isinstance(result, dict):
        raise ValueError(f'{name} is not a JSON object')
    return result


def output(directory, name):
    if read(directory, f'{name}.exit.txt').splitlines() != ['0']:
        raise ValueError(f'{name} failed or missing successful exit')
    return read(directory, f'{name}.stdout.txt') + '\n' + read(directory, f'{name}.stderr.txt')


def preflight_receipt(directory, candidate):
    if not re.fullmatch(r'[0-9a-f]{40}', candidate):
        raise ValueError('invalid candidate SHA')
    if read(directory, 'emulator-launch-expected.txt').splitlines() != expected_lines(candidate):
        raise ValueError('launch profile or candidate mismatch')
    if output(directory, 'emulator-git-head').strip() != candidate:
        raise ValueError('checked-out candidate mismatch before emulator launch')
    # The launcher can log its own INFO banner before exec, then the engine's
    # -version prints an unprefixed line on stdout. Require the engine response
    # and reject any conflicting/additional version or nonzero command exit.
    version_output = output(directory, 'emulator-version')
    versions = re.findall(VERSION_PATTERN, version_output)
    engine_versions = re.findall(r'(?m)^' + VERSION_PATTERN.removeprefix('(?i)') + r'[^\r\n]*$',
                                 read(directory, 'emulator-version.stdout.txt'))
    launcher_versions = re.findall(r'(?m)^INFO[ \t]*\|[ \t]*' + VERSION_PATTERN.removeprefix('(?i)') + r'[^\r\n]*$',
                                   version_output)
    if (engine_versions != [(VERSION, BUILD)] or launcher_versions not in ([], [(VERSION, BUILD)])
            or versions != [(VERSION, BUILD)] * (1 + len(launcher_versions))):
        raise ValueError(f'expected exactly official emulator {VERSION} build {BUILD}; observed {versions!r}')
    if len(re.findall(HELP_PATTERN, output(directory, 'emulator-help'))) != 1:
        raise ValueError('official binary does not uniquely advertise -lowram in top-level help')
    specific = output(directory, 'emulator-help-lowram')
    if (not re.search(r'(?i)\blow[ -]+ram\b', specific)
            or re.search(r'(?i)\b(?:unknown|invalid|unrecognized|unsupported)\b', specific)):
        raise ValueError('official binary option-specific help does not confirm -lowram')
    accel = output(directory, 'emulator-accel-check')
    if not re.search(r'(?im)\bKVM\b[^\r\n]*\busable\b', accel):
        raise ValueError('official emulator accel-check did not report usable KVM')
    identity = json_object(directory, 'emulator-binaries-preflight.json')
    for key in ('launcherPath', 'enginePath'):
        if not isinstance(identity.get(key), str) or not identity[key].startswith('/'):
            raise ValueError(f'missing absolute {key}')
    if Path(identity['enginePath']).name != Path(HEADLESS_ENGINE).name:
        raise ValueError('preflight engine is not the official headless SDK path')
    for key in ('launcherSha256', 'engineSha256'):
        if not isinstance(identity.get(key), str) or not re.fullmatch(r'[0-9a-f]{64}', identity[key]):
            raise ValueError(f'missing {key}')
    return {'candidate': candidate, 'profile': PROFILE, 'version': VERSION, 'build': BUILD,
            'advertisedOption': '-lowram', 'binaries': identity}


def effective_ram(raw):
    lines = [line for line in raw.splitlines() if re.match(r'^[ \t]*hw\.ramSize\b', line)]
    if len(lines) != 1:
        raise ValueError('expected exactly one effective hw.ramSize in hardware-qemu.ini')
    match = re.fullmatch(r'[ \t]*hw\.ramSize[ \t]*=[ \t]*([1-9][0-9]{0,5})(?:M)?[ \t]*', lines[0])
    if not match:
        raise ValueError('malformed effective hw.ramSize')
    return int(match.group(1))


def verify_argv(argv, serial):
    if not isinstance(argv, list) or not all(isinstance(a, str) for a in argv):
        raise ValueError('missing actual emulator process argv')
    if not re.fullmatch(r'emulator-[0-9]+', serial):
        raise ValueError('invalid selected serial')
    for flag, value in (('-port', serial.removeprefix('emulator-')), ('-avd', 'test'),
                        ('-memory', '2048'), ('-cores', '2'), ('-accel', 'on')):
        positions = [i for i, arg in enumerate(argv) if arg == flag]
        if len(positions) != 1 or argv[positions[0]+1:positions[0]+2] != [value]:
            raise ValueError(f'actual emulator argv does not confirm {flag} {value}')
    if argv.count('-lowram') != 1:
        raise ValueError('actual emulator argv does not uniquely confirm -lowram')
    if argv.count('-debug-init') != 1:
        raise ValueError('actual emulator argv does not confirm startup diagnostics')


def observed_properties(raw):
    """Report actual properties, including absence; never infer low-RAM OS state from CLI."""
    selected = {}

    def selected_key(key):
        return key in ('ro.config.low_ram', 'ro.config.small_battery') or key.startswith(('dalvik.vm.heap', 'ro.lmk.', 'sys.lmk.'))

    for line in raw.splitlines():
        match = re.fullmatch(r'\[([^\[\]\r\n]+)\]: \[([^\r\n]*)\]', line)
        if not match:
            prefix = re.match(r'^\[([^\[\]\r\n]+)\]', line)
            if prefix and selected_key(prefix.group(1)):
                raise ValueError(f'malformed guest property {prefix.group(1)}')
            continue
        key, value = match.groups()
        if selected_key(key):
            if key in selected:
                raise ValueError(f'duplicate guest property {key}')
            selected[key] = value
    value = selected.get('ro.config.low_ram')
    return {'lowRamPropertyPresent': 'ro.config.low_ram' in selected,
            'lowRamPropertyRawValue': value, 'properties': selected}


def validate_postboot(directory, candidate, observed):
    proof = preflight_receipt(directory, candidate)
    # The external action has continued to launch even after a failed hook.
    # A valid-looking subset of captures cannot override that failure.
    preflight = json_object(directory, 'emulator-launch-preflight.json')
    if (preflight.get('status') != 'PASS' or preflight.get('phase') != 'preflight'
            or preflight.get('candidate') != candidate or preflight.get('profile') != PROFILE
            or preflight.get('errors') != [] or preflight.get('proof') != proof):
        raise ValueError('preflight did not complete successfully for this candidate and engine')
    if json_object(directory, 'emulator-binaries-postboot.json') != proof['binaries']:
        raise ValueError('SDK emulator binary identity changed between preflight and boot')
    # Preserve parsed actual RAM even if a later condition fails.
    observed['effectiveRamMiB'] = effective_ram(read(directory, 'emulator-hardware-qemu.ini'))
    process = json_object(directory, 'emulator-process.json')
    observed['process'] = process
    if (process.get('engineSha256') != proof['binaries']['engineSha256']
            or process.get('enginePath') != proof['binaries']['enginePath']):
        raise ValueError('running emulator process is not the preflight SDK engine')
    serial = read(directory, 'guest-serial.txt').strip()
    # The launcher execs the engine with the original Android flags. The
    # engine's printed translated QEMU options are NOT /proc argv evidence.
    # If a future build exposes only the translated form, fail closed until
    # an independently bound same-run launch receipt is available.
    verify_argv(process.get('argv'), serial)
    if observed['effectiveRamMiB'] != 2048:
        raise ValueError(f"effective emulator RAM is {observed['effectiveRamMiB']} MiB, not 2048")
    # R6 gate remains independent and unchanged. Do not substitute expected RAM.
    guest = json_object(directory, 'environment-result.json')
    if not isinstance(guest.get('observed'), dict):
        raise ValueError('missing R6 observed guest fields')
    observed['guestMemTotalKiB'] = guest['observed'].get('memTotalKiB')
    observed.update(observed_properties(read(directory, 'guest-getprop.txt')))
    if guest.get('candidate') != candidate or guest.get('status') != 'PASS':
        raise ValueError('unchanged R6 guest environment gate did not pass')
    actual_mem = parse_memtotal(read(directory, 'guest-meminfo.txt'))
    if observed['guestMemTotalKiB'] != actual_mem or not MIN_KIB <= actual_mem <= MAX_KIB:
        raise ValueError('raw guest MemTotal does not match a passing R6 environment receipt')
    return proof


def sdk_binaries():
    root = Path(os.environ['ANDROID_HOME']) / 'emulator'
    launcher = (root / 'emulator').resolve(strict=True)
    engine = (root / HEADLESS_ENGINE).resolve(strict=True)
    return {'launcherPath': str(launcher), 'launcherSha256': digest(launcher),
            'enginePath': str(engine), 'engineSha256': digest(engine)}


def running_engine(identity, proc_root=Path('/proc')):
    matches = []
    for proc in proc_root.iterdir():
        if not proc.name.isdecimal():
            continue
        try:
            if os.readlink(proc / 'exe') != identity['enginePath']:
                continue
        except OSError:
            continue
        # Once the executable is identified, missing argv/hash must not hide a
        # second matching process or turn a failed observation into a pass.
        raw = (proc / 'cmdline').read_bytes()
        argv = [a.decode('utf-8') for a in raw.rstrip(b'\0').split(b'\0')]
        matches.append({'pid': int(proc.name), 'enginePath': identity['enginePath'],
                        'engineSha256': digest(proc / 'exe'), 'argv': argv})
    if len(matches) != 1:
        raise ValueError(f'expected one running official SDK engine, found {len(matches)}')
    return matches[0]


def write_json(directory, name, data):
    (directory / name).write_text(json.dumps(data, indent=2, ensure_ascii=True) + '\n', encoding='utf-8')


def main():
    if len(sys.argv) != 4 or sys.argv[1] not in ('preflight', 'postboot'):
        sys.exit('usage: emulator_launch_evidence.py preflight|postboot ARTIFACT_DIR CANDIDATE_SHA')
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
        sys.exit('M7 requires GitHub-hosted synthetic CI')
    phase, directory, candidate = sys.argv[1], Path(sys.argv[2]), sys.argv[3]
    observed = {}
    report = {'candidate': candidate, 'profile': PROFILE, 'phase': phase, 'status': 'BLOCKED',
              'scope': 'supplemental hosted Linux KVM -lowram evidence; not M0, R5 or P7 equivalence',
              'observed': observed, 'errors': []}
    status_path = directory / 'emulator-launch-status.txt'
    status_path.write_text(f'BLOCKED_OR_INCOMPLETE: {phase} started\n', encoding='utf-8')
    try:
        if os.environ.get('GITHUB_SHA') != candidate:
            raise ValueError('workflow SHA mismatch')
        if phase == 'preflight':
            # The existing action invokes this after installing its SDK and creating the AVD.
            # These official commands do not launch a guest or alter configuration.
            capture(directory, 'emulator-git-head', ['git', 'rev-parse', 'HEAD'])
            launcher = str(Path(os.environ['ANDROID_HOME']) / 'emulator/emulator')
            # R7 plain -version selected the GUI engine (missing libpulse).
            # Use the same launcher's official no-window version-only query;
            # no AVD name or guest launch, and exit 127 remains a hard failure.
            capture(directory, 'emulator-version', [launcher, '-no-window', '-version'])
            for name, flag in (('emulator-help', '-help'), ('emulator-help-lowram', '-help-lowram'),
                               ('emulator-accel-check', '-accel-check')):
                capture(directory, name, [launcher, flag])
            write_json(directory, 'emulator-binaries-preflight.json', sdk_binaries())
            report['proof'] = preflight_receipt(directory, candidate)
        else:
            # Snapshot the generated effective hardware file (not the template config.ini).
            # Preserve available diagnostics even if an independent source is missing.
            try:
                source = Path(os.environ['ANDROID_AVD_HOME']) / 'test.avd/hardware-qemu.ini'
                (directory / 'emulator-hardware-qemu.ini').write_bytes(source.read_bytes())
            except (OSError, KeyError) as exc:
                report['errors'].append(f'effective hardware capture: {exc}')
            try:
                identity = sdk_binaries()
                write_json(directory, 'emulator-binaries-postboot.json', identity)
                write_json(directory, 'emulator-process.json', running_engine(identity))
            except (OSError, KeyError, ValueError) as exc:
                report['errors'].append(f'running engine capture: {exc}')
            # Record available guest details before enforcing the launch/guest gates.
            try:
                observed.update(observed_properties(read(directory, 'guest-getprop.txt')))
                guest = json_object(directory, 'environment-result.json')
                if not isinstance(guest.get('observed'), dict):
                    raise ValueError('missing R6 observed guest fields')
                observed['guestMemTotalKiB'] = guest['observed'].get('memTotalKiB')
            except (OSError, ValueError) as exc:
                report['errors'].append(f'guest property capture: {exc}')
            report['proof'] = validate_postboot(directory, candidate, observed)
        if not report['errors']:
            report['status'] = 'PASS'
    except (OSError, KeyError, TypeError, ValueError) as exc:
        report['errors'].append(str(exc))
    write_json(directory, f'emulator-launch-{phase}.json', report)
    label = 'PREFLIGHT_PASS_BOOT_NOT_VALIDATED' if phase == 'preflight' and report['status'] == 'PASS' else report['status']
    status_path.write_text(f"{label}: {phase}; see emulator-launch-{phase}.json and Quality launch log\n", encoding='utf-8')
    print(json.dumps(report, indent=2, ensure_ascii=True))
    return int(report['status'] != 'PASS')


if __name__ == '__main__':
    sys.exit(main())
