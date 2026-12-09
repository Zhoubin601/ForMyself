"""Host-only R7 parser/receipt fixtures, not an emulator or device measurement."""
import json
import sys
import tempfile
import unittest
from pathlib import Path

from emulator_launch_evidence import (BUILD, VERSION, PROFILE, expected_lines,
                                      effective_ram, observed_properties,
                                      preflight_receipt, validate_postboot, verify_argv, capture, output)

SHA = 'a' * 40


class EmulatorLaunchEvidenceTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.put('emulator-launch-expected.txt', '\n'.join(expected_lines(SHA)) + '\n')
        self.capture('emulator-git-head', SHA+'\n')
        self.capture('emulator-version', f'Android emulator version {VERSION} (build_id {BUILD}) (CL:N/A)\n')
        self.capture('emulator-help', ' options:\n -memory <size>    physical RAM size in MBs\n -lowram           device is a low ram device\n')
        self.capture('emulator-help-lowram', 'device is a low ram device\n', stderr=True)
        self.capture('emulator-accel-check', 'accel:\n0\nKVM (version 12) is installed and usable.\naccel\n')
        self.identity = {'launcherPath': '/sdk/emulator/emulator', 'launcherSha256': 'b'*64,
                         'enginePath': '/sdk/emulator/qemu/linux-x86_64/qemu-system-x86_64', 'engineSha256': 'c'*64}
        self.dump('emulator-binaries-preflight.json', self.identity)
        self.dump('emulator-binaries-postboot.json', self.identity)
        self.argv = [self.identity['enginePath'], '-port', '5554', '-avd', 'test', '-memory', '2048',
                     '-cores', '2', '-accel', 'on', '-lowram', '-debug-init']
        self.process = {'pid': 1234, 'enginePath': self.identity['enginePath'],
                        'engineSha256': self.identity['engineSha256'], 'argv': self.argv}
        self.dump('emulator-process.json', self.process)
        self.put('emulator-hardware-qemu.ini', 'hw.ramSize = 2048\nhw.cpu.ncore = 2\n')
        self.put('guest-serial.txt', 'emulator-5554\n')
        self.put('guest-meminfo.txt', 'MemTotal: 1980000 kB\n')
        self.put('guest-getprop.txt', '[ro.config.low_ram]: [false]\n[dalvik.vm.heapgrowthlimit]: [192m]\n')
        self.dump('environment-result.json', {'status': 'PASS', 'candidate': SHA,
                                             'observed': {'memTotalKiB': 1980000}})

    def put(self, name, value):
        (self.root/name).write_text(value, encoding='utf-8')

    def dump(self, name, value):
        self.put(name, json.dumps(value))

    def capture(self, name, value, rc=0, stderr=False):
        self.put(name+'.stdout.txt', '' if stderr else value)
        self.put(name+'.stderr.txt', value if stderr else '')
        self.put(name+'.exit.txt', str(rc)+'\n')

    def test_capture_failure_retains_actual_stdout_stderr_and_status(self):
        capture(self.root, 'synthetic-command', [sys.executable, '-c',
            'import sys; print("partial stdout"); print("error text", file=sys.stderr); sys.exit(7)'])
        self.assertEqual((self.root/'synthetic-command.stdout.txt').read_bytes(), b'partial stdout\n')
        self.assertEqual((self.root/'synthetic-command.stderr.txt').read_bytes(), b'error text\n')
        self.assertEqual((self.root/'synthetic-command.exit.txt').read_text(), '7\n')
        with self.assertRaisesRegex(ValueError, 'failed'):
            output(self.root, 'synthetic-command')

    def test_valid_preflight_and_postboot(self):
        self.assertEqual(preflight_receipt(self.root, SHA)['advertisedOption'], '-lowram')
        observed = {}
        proof = validate_postboot(self.root, SHA, observed)
        self.assertEqual(proof['profile'], PROFILE)
        self.assertEqual(observed['effectiveRamMiB'], 2048)
        self.assertEqual(observed['guestMemTotalKiB'], 1980000)
        self.assertEqual(observed['lowRamPropertyRawValue'], 'false')

    def test_version_drift_and_candidate(self):
        self.capture('emulator-version', 'Android emulator version 37.4.0.0 (build_id 17000000)\n')
        with self.assertRaisesRegex(ValueError, 'expected exactly official emulator'):
            preflight_receipt(self.root, SHA)
        with self.assertRaisesRegex(ValueError, 'candidate mismatch'):
            preflight_receipt(self.root, 'd'*40)

    def test_checkout_mismatch(self):
        self.capture('emulator-git-head', 'd'*40+'\n')
        with self.assertRaisesRegex(ValueError, 'checked-out candidate mismatch'):
            preflight_receipt(self.root, SHA)

    def test_missing_or_unsupported_help(self):
        for value in (' -memory physical RAM\n', 'Invalid command-line parameter: -lowram\n',
                      ' -lowram device is a low ram device\n -lowram device is a low ram device\n'):
            with self.subTest(value=value):
                self.capture('emulator-help', value)
                with self.assertRaisesRegex(ValueError, 'does not uniquely advertise'):
                    preflight_receipt(self.root, SHA)
        self.capture('emulator-help', ' -lowram device is a low ram device\n')
        self.capture('emulator-help-lowram', 'unknown low ram option', rc=0)
        with self.assertRaisesRegex(ValueError, 'does not confirm'):
            preflight_receipt(self.root, SHA)
        self.capture('emulator-help-lowram', 'device is a low ram device', rc=124)
        with self.assertRaisesRegex(ValueError, 'failed'):
            preflight_receipt(self.root, SHA)

    def test_acceleration_and_missing_output(self):
        self.capture('emulator-accel-check', 'HAXM is installed and usable.\n')
        with self.assertRaisesRegex(ValueError, 'usable KVM'):
            preflight_receipt(self.root, SHA)
        self.capture('emulator-accel-check', 'KVM is installed and usable.\n')
        (self.root/'emulator-help.exit.txt').unlink()
        with self.assertRaises(OSError):
            preflight_receipt(self.root, SHA)

    def test_effective_ram_parser(self):
        self.assertEqual(effective_ram('hw.ramSize=2048M\r\n'), 2048)
        for value in ('', 'hw.ramSize=2048\nhw.ramSize=2048', 'hw.ramSize=2G',
                      'hw.ramSize=02048', 'hw.ramSize=2048 MiB', 'hw.ramSize=2048 2560'):
            with self.subTest(value=value), self.assertRaises(ValueError):
                effective_ram(value)

    def test_r6_actual_clamp_is_rejected_even_with_valid_help(self):
        self.put('emulator-hardware-qemu.ini', 'hw.ramSize=2560\n')
        observed = {}
        with self.assertRaisesRegex(ValueError, '2560 MiB'):
            validate_postboot(self.root, SHA, observed)
        self.assertEqual(observed['effectiveRamMiB'], 2560)

    def test_guest_gate_not_replaced_by_effective_ram(self):
        self.dump('environment-result.json', {'status': 'FAILED_OR_INCOMPLETE', 'candidate': SHA,
                                             'observed': {'memTotalKiB': 2534552}})
        observed = {}
        with self.assertRaisesRegex(ValueError, 'unchanged R6'):
            validate_postboot(self.root, SHA, observed)
        self.assertEqual(observed['guestMemTotalKiB'], 2534552)

    def test_raw_guest_memtotal_cannot_be_replaced_by_pass_receipt(self):
        self.put('guest-meminfo.txt', 'MemTotal: 2534552 kB\n')
        with self.assertRaisesRegex(ValueError, 'raw guest MemTotal'):
            validate_postboot(self.root, SHA, {})

    def test_malformed_receipt(self):
        self.put('emulator-binaries-preflight.json', '[]')
        with self.assertRaisesRegex(ValueError, 'not a JSON object'):
            preflight_receipt(self.root, SHA)
        self.put('emulator-binaries-preflight.json', '{"enginePath":"/a","enginePath":"/b"}')
        with self.assertRaisesRegex(ValueError, 'duplicate'):
            preflight_receipt(self.root, SHA)

    def test_binary_drift_and_process_identity(self):
        self.dump('emulator-binaries-postboot.json', {**self.identity, 'engineSha256': 'd'*64})
        with self.assertRaisesRegex(ValueError, 'binary identity changed'):
            validate_postboot(self.root, SHA, {})
        self.dump('emulator-binaries-postboot.json', self.identity)
        self.dump('emulator-process.json', {**self.process, 'engineSha256': 'd'*64})
        with self.assertRaisesRegex(ValueError, 'not the preflight SDK engine'):
            validate_postboot(self.root, SHA, {})

    def test_actual_argv_not_expected_flags(self):
        verify_argv(self.argv, 'emulator-5554')
        for argv in (self.argv[:-2], self.argv + ['-lowram'], self.argv + ['-memory', '2048'],
                     [a if a != '2048' else '2560' for a in self.argv]):
            with self.subTest(argv=argv), self.assertRaises(ValueError):
                verify_argv(argv, 'emulator-5554')
        with self.assertRaises(ValueError):
            verify_argv(self.argv, 'emulator-5556')

    def test_guest_lowram_property_not_inferred(self):
        absent = observed_properties('[dalvik.vm.heapgrowthlimit]: [192m]\n')
        self.assertIsNone(absent['lowRamPropertyRawValue'])
        self.assertFalse(absent['lowRamPropertyPresent'])
        for value in ('', 'true', 'false', '1', '0'):
            row = observed_properties(f'[ro.config.low_ram]: [{value}]\n')
            self.assertTrue(row['lowRamPropertyPresent'])
            self.assertEqual(row['lowRamPropertyRawValue'], value)
        with self.assertRaisesRegex(ValueError, 'malformed guest property'):
            observed_properties('[ro.config.low_ram]: true\n')
        with self.assertRaisesRegex(ValueError, 'duplicate guest property'):
            observed_properties('[ro.config.low_ram]: [true]\n[ro.config.low_ram]: [false]\n')


if __name__ == '__main__':
    unittest.main()
