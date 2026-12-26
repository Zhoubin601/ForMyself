import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from n03_import_trace import EXPECTED_PHASES, TIMING_PHASES, parse_trace


def line(kind, value, pid=1951, tid=1977):
    return f"12-26 08:00:01.007 {pid:5d} {tid:5d} I KanataM6N03: {kind}={value}"


def complete(pid=1951, tid=1977):
    rows = []
    for n, phase in enumerate(EXPECTED_PHASES):
        rows.append(line("N03_PHASE", phase, pid, tid))
        if phase in TIMING_PHASES:
            rows.append(line("N03_KDF_TIMING", f"{phase},{TIMING_PHASES[phase]},{n*10},{n*7}", pid, tid))
    return rows


class TraceTest(unittest.TestCase):
    def test_complete_exact_same_thread_no_payload(self):
        rows = complete()
        rows.insert(7, "12-26 08:00:01.007  1951  1977 I KanataM6N03: unknown=payload-secret")
        result = parse_trace("\n".join(rows))
        self.assertEqual(len(result), 1)
        self.assertTrue(result[0]["orderedReadbackObserved"])
        self.assertTrue(result[0]["kdfTimingComplete"])
        self.assertEqual(result[0]["lastObservedPhase"], "TARGET_READBACK_DONE")
        self.assertEqual([m["iterations"] for m in result[0]["kdfTiming"]], list(TIMING_PHASES.values()))
        serialized = json.dumps(result)
        self.assertNotIn("payload-secret", serialized)
        self.assertNotIn("1951", serialized)
        self.assertNotIn("1977", serialized)

    def test_partial_kdf_exposes_last_checkpoint_not_pass(self):
        rows = complete()
        last = next(i for i,x in enumerate(rows) if "N03_KDF_TIMING=IMPORT_KDF_Q2," in x)
        attempt = parse_trace("\n".join(rows[:last+1]))[0]
        self.assertFalse(attempt["orderedReadbackObserved"])
        self.assertFalse(attempt["kdfTimingComplete"])
        self.assertEqual(attempt["lastObservedPhase"], "IMPORT_KDF_Q2")
        self.assertEqual(attempt["kdfTiming"][-1]["iterations"], 262144)

    def test_never_stitches_process_or_thread(self):
        for pid,tid in [(1952,1977),(1951,1978)]:
            rows = complete()
            boundary = next(i for i,x in enumerate(rows) if "N03_PHASE=IMPORT_ENVELOPE_OPEN_BEGIN" in x)
            tail = complete(pid,tid)[boundary:]
            attempt = parse_trace("\n".join(rows[:boundary]+tail))[0]
            self.assertFalse(attempt["orderedReadbackObserved"])
            self.assertEqual(attempt["lastObservedPhase"], "IMPORT_WRAP_KEY_RETURNED")

    def test_duplicate_timing_missing_milestone_and_bad_numeric(self):
        rows = complete()
        index = next(i for i,x in enumerate(rows) if "N03_KDF_TIMING=IMPORT_KDF_Q2," in x)
        for replacement in [
            rows[:index]+rows[index+1:],
            rows[:index]+[rows[index],rows[index]]+rows[index+1:],
            rows[:index]+[line("N03_KDF_TIMING","IMPORT_KDF_Q2,1,100,50")]+rows[index+1:],
            rows[:index]+[line("N03_KDF_TIMING","IMPORT_KDF_Q2,262144,0,0")]+rows[index+1:],
        ]:
            attempt = parse_trace("\n".join(replacement))[0]
            self.assertFalse(attempt["kdfTimingComplete"])
        phase_idx=next(i for i,x in enumerate(rows) if "N03_PHASE=IMPORT_HEADER_ACCEPTED" in x)
        attempt=parse_trace("\n".join(rows[:phase_idx]+rows[phase_idx+1:]))[0]
        self.assertFalse(attempt["orderedReadbackObserved"])

    def test_restart_is_separate_attempt(self):
        rows=complete()
        result=parse_trace("\n".join(rows[:5]+complete()))
        self.assertEqual(len(result),2)
        self.assertFalse(result[0]["orderedReadbackObserved"])
        self.assertTrue(result[1]["orderedReadbackObserved"])

    def test_probe_and_importer_fixed_hook_contract(self):
        base = Path(__file__).parent
        importer = (base/"syntheticDebug/java/com/yubin/formyself/KanataM6SchemeCImporter.java").read_text()
        probe = (base/"androidTest/com/yubin/formyself/KanataM6N03BoundedMemoryTest.java").read_text()
        start = importer.index("if (hooks != null) hooks.afterHeaderAccepted();")
        end = importer.index("if (hooks != null) hooks.afterEnvelopeOpen();", start)
        section = importer[start:end]
        names = ["beforeEnvelopeKdf()", "pbkdf2HmacSha256ZeroAllocInto(", "afterEnvelopeKdf()",
                 "beforeWrapKeyDerivation()", "hkdfSha256(", "afterWrapKeyDerivation()", "beforeEnvelopeOpen()", "aesGcmDecrypt("]
        positions = [section.index(name) for name in names]
        self.assertEqual(positions, sorted(positions))
        self.assertIn("default boolean observeEnvelopeKdfProgress() { return false; }", importer)
        self.assertIn("hooks != null && hooks.observeEnvelopeKdfProgress()", section)
        self.assertIn("return true;", probe[probe.index("public boolean observeEnvelopeKdfProgress()"):probe.index("public void beforeEnvelopeKdf()")])
        for milestone,iteration in list(TIMING_PHASES.items())[1:5]:
            self.assertIn(f'case {iteration} -> kdfPhase("{milestone}", iteration)', probe)

    def test_require_complete_writes_partial_report_before_nonzero(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp=Path(tmp);log=tmp/"input";report=tmp/"report";ordered=tmp/"phases"
            log.write_text("\n".join(complete()[:5]))
            r=subprocess.run([sys.executable,str(Path(__file__).with_name("n03_import_trace.py")),str(log),str(report),
                              "--ordered-phases",str(ordered),"--require-complete"],capture_output=True,text=True)
            self.assertNotEqual(r.returncode,0)
            self.assertFalse(json.loads(report.read_text())["attempts"][0]["orderedReadbackObserved"])
            self.assertIn("IMPORT_HEADER_ACCEPTED",ordered.read_text())
            log.write_text("\n".join(complete()))
            r=subprocess.run([sys.executable,str(Path(__file__).with_name("n03_import_trace.py")),str(log),str(report),"--require-complete"],capture_output=True,text=True)
            self.assertEqual(r.returncode,0,r.stderr)


if __name__=="__main__":
    unittest.main()
