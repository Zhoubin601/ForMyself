"""Synthetic host-only fixtures. No device or performance evidence is produced."""
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from validate_android_environment import EXPECTED, MAX_KIB, MIN_KIB, parse_memtotal, validate

SHA = 'a' * 40


class GuestEnvironmentTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.put('environment-expected.txt', '\n'.join([f'candidate={SHA}', *(f'{k}={v}' for k,v in EXPECTED.items())]) + '\n')
        self.put('guest-serial.txt', 'emulator-5554\n')
        self.put('guest-command-exits.txt', 'meminfo=0\ngetprop=0\nuname=0\ncpu-online=0\n')
        self.put('guest-meminfo.txt', 'MemTotal:        1935360 kB\nMemFree:          921600 kB\n')
        self.put('guest-getprop.txt', '[ro.build.version.sdk]: [34]\n[ro.product.cpu.abi]: [x86_64]\n'
                 '[ro.build.version.release]: [14]\n[ro.build.fingerprint]: [synthetic/api34/test]\n'
                 '[ro.product.name]: [synthetic_x86_64]\n')
        self.put('guest-uname.txt', 'Linux localhost 6.1.0 #1 SMP x86_64 Android\n')
        self.put('guest-cpu-online.txt', '0-1\n')

    def put(self, name, text):
        (self.root / name).write_bytes(text.encode('ascii'))

    def check(self, status):
        result = validate(self.root, SHA)
        self.assertEqual(result['status'], status, result['errors'])
        return result

    def test_valid_reserved_memory_and_identity(self):
        row = self.check('PASS')
        self.assertEqual(row['observed']['memTotalKiB'], 1935360)
        self.assertEqual(row['observed']['api'], '34')
        self.assertEqual(row['observed']['abi'], 'x86_64')
        self.assertEqual(row['expected']['ramMiB'], 2048)
        self.assertEqual(row['errors'], [])

    def test_bounds_and_crlf(self):
        for value, status in ((MIN_KIB, 'PASS'), (MAX_KIB, 'PASS'), (MIN_KIB-1, 'FAILED_OR_INCOMPLETE'),
                              (MAX_KIB+1, 'FAILED_OR_INCOMPLETE')):
            with self.subTest(value=value):
                self.put('guest-meminfo.txt', f'MemTotal:\t{value} kB\r\nMemFree: 500 kB\r\n')
                self.check(status)

    def test_three_gib_rejected_and_actual_retained(self):
        for value in (3145728, 2981888):
            with self.subTest(value=value):
                self.put('guest-meminfo.txt', f'MemTotal: {value} kB\n')
                result = self.check('FAILED_OR_INCOMPLETE')
                self.assertEqual(result['observed']['memTotalKiB'], value)
                self.assertTrue(any('outside' in e for e in result['errors']))

    def test_missing_empty_or_host_only_not_accepted(self):
        (self.root/'guest-meminfo.txt').unlink()
        self.put('environment.txt', 'MemTotal: 1935360 kB\n')
        self.assertIsNone(self.check('FAILED_OR_INCOMPLETE')['observed']['memTotalKiB'])
        self.put('guest-meminfo.txt', '')
        self.check('FAILED_OR_INCOMPLETE')
        self.put('guest-meminfo.txt', 'MemFree: 1935360 kB\n')
        self.check('FAILED_OR_INCOMPLETE')

    def test_malformed_or_ambiguous_memtotal(self):
        for raw in ('MemTotal: 1,935,360 kB', 'MemTotal: 1935360 KB', 'MemTotal: 1935360',
                    'MemTotal: 1935360.0 kB', 'MemTotal: -1935360 kB', 'MemTotal: 0 kB',
                    'MemTotal: 1935360 kB extra', 'MemTotal: 1935360 1935360 kB',
                    'MemTotal: 1935360 kB\nMemTotal: 1935360 kB',
                    'MemTotal: 1935360 kB\nMemTotal: invalid', 'MemTotal: 01935360 kB', 'MemTotal: 1935360 kB\vMemFree: 1 kB',
                    'MemTotal: 1935360 kB\rMemFree: 1 kB'):
            with self.subTest(raw=raw), self.assertRaises(ValueError):
                parse_memtotal(raw)

    def test_capture_failed_even_when_partial_output_looks_valid(self):
        self.put('guest-command-exits.txt', 'meminfo=124\ngetprop=0\nuname=0\ncpu-online=0\n')
        self.check('FAILED_OR_INCOMPLETE')
        (self.root/'guest-command-exits.txt').unlink()
        self.check('FAILED_OR_INCOMPLETE')

    def test_guest_identity_mismatch_or_missing(self):
        raw = (self.root/'guest-getprop.txt').read_text()
        for changed in (raw.replace('[34]', '[33]'), raw.replace('[x86_64]', '[arm64-v8a]'),
                        raw + '[ro.build.version.sdk]: [34]\n', raw.replace('[synthetic/api34/test]', '[]')):
            with self.subTest(changed=changed):
                self.put('guest-getprop.txt', changed)
                self.check('FAILED_OR_INCOMPLETE')
        self.put('guest-getprop.txt', raw)
        self.put('guest-cpu-online.txt', '0-3\n')
        self.check('FAILED_OR_INCOMPLETE')
        self.put('guest-cpu-online.txt', '0-1\n')
        (self.root/'guest-uname.txt').unlink()
        self.check('FAILED_OR_INCOMPLETE')

    def test_expected_config_or_candidate_mismatch(self):
        self.assertEqual(validate(self.root, 'b'*40)['status'], 'FAILED_OR_INCOMPLETE')
        raw = (self.root/'environment-expected.txt').read_text()
        self.put('environment-expected.txt', raw.replace('ramMiB=2048', 'ramMiB=3072'))
        self.check('FAILED_OR_INCOMPLETE')

    def test_cli_exit_and_failure_report(self):
        command = [sys.executable, str(Path(__file__).with_name('validate_android_environment.py')), str(self.root), SHA]
        good = subprocess.run(command, capture_output=True, text=True, check=False)
        self.assertEqual(good.returncode, 0, good.stderr)
        self.assertEqual(json.loads(good.stdout)['status'], 'PASS')
        self.put('guest-meminfo.txt', 'MemTotal: 2981888 kB\n')
        bad = subprocess.run(command, capture_output=True, text=True, check=False)
        self.assertEqual(bad.returncode, 1, bad.stderr)
        report = json.loads((self.root/'environment-result.json').read_text())
        self.assertEqual(report, json.loads(bad.stdout))
        self.assertEqual(report['status'], 'FAILED_OR_INCOMPLETE')
        self.assertEqual(report['observed']['memTotalKiB'], 2981888)


if __name__ == '__main__':
    unittest.main()
