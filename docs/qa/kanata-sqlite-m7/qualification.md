# Windows M7: correctness before the formal matrix

Use the existing dedicated Windows WHPX synthetic AVD and an isolated clean
candidate. Pass the dedicated launch log with `--emulator-log`; use a new
`--out` directory every time. These modes do not change production code.

- `--phase diagnose --diagnostic-mode <mode>`: run one 100,000-item case.
  Allowed modes: `group2_migrator`, `group2_two_worlds`, `group3_restore`.
  The Android harness logs coarse stage transitions and allows bounded extra
  time so assertions can finish. Check the raw log and JUnit result for
  correctness. An unfinished or failed assertion is not evidence of
  correctness. Do not use diagnostic timings as formal evidence.
- `--phase qualify`: after smoke, run 1,000, 10,000 and 100,000 once each.
  Resolve any failing tier before the next attempt. These are correctness
  runs and are not included in the formal ledger. Memory is still sampled
  and recorded; the formal per-process ceiling remains unchanged.
- `--phase full`: requires smoke and a fresh three-scale qualification on
  the same candidate and APKs before running the 15 formal tier rounds.
  Do not combine evidence across builds. A failed formal tier writes its
  ledger and stops further repeated tiers; a complete successful run proceeds
  to regressions and the formal aggregate. The full rotation measurement
  uses the recorded wall time including mounting and readback; the threshold
  remains 120 seconds.

The Windows run on the unmodified candidate remains historical evidence.
This change alone does not establish why the three timeouts occurred or
whether the candidate satisfies M7.
