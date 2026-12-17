# KPB1 N-01/N-03 candidate receipt (QA only)

Use the existing isolated, synthetic `KanataM6N01CryptoProbeTest` and
`KanataM6N03BoundedMemoryTest` raw JSON records. The validator checks receipt
shape and required observations. It never runs the probes, approves a device,
authenticates an artifact hash or enables profile `0x0001`.

    node docs/qa/kanata-sqlite-m6/calibration/validate-candidate.mjs < candidate.json
    node --test docs/qa/kanata-sqlite-m6/calibration/validate-candidate.test.mjs

Use one source SHA, device and run per receipt; the test file illustrates
the shape with fabricated values, not a recommended tuple. Preserve raw
probe records unchanged. The N-01 cold/warm/cancel keys cover 600k only. N-03
legacy observations use a synthetic profile. Its historically named
`appPlusWebViewVm*` fields are process-local readings, not renderer or
aggregate process peaks.

The supplement pointers must refer to independently retained synthetic
evidence: candidate boundary and +1 outcomes, worst legal encoded business
row, staging bind/reopen/readback, low space, high WAL, bounded short reads,
the exact candidate Android KDF implementation and cancellation, and
process memory with App and renderer independently identified. No plaintext
or device serials belong in the receipt. Compare hashes with the actual
artifacts, verify that they all correspond to this device/run/source/tuple,
and review the measurements and functional outcomes against the release
contract. A zero exit status means only that shape and required fields are
present. It is not a benchmark pass, tuple approval or release decision.

The receipt consistency check expects ARM64 as the primary ABI for this candidate
lane and refuses known emulator hardware labels even if `deviceKind` claims
physical hardware. Matching fields do not establish device provenance, the
representative resource class, an approved profile or an accepted support matrix.

## Check the retained files before review

Keep a separate, read-only directory for this run's **synthetic** artifacts.
Name the eight files `exactCandidateBoundaries.evidence`,
`worstLegalBusinessRow.evidence`, `stagingBindAndReopen.evidence`,
`lowSpace.evidence`, `highWal.evidence`, `shortRead.evidence`,
`candidateKdfAndCancel.evidence`, and `processMemory.evidence`. The extension
does not change the raw bytes; do not rewrite the files during review.
Do not include user data, passwords, or device serials.

    node docs/qa/kanata-sqlite-m6/calibration/verify-candidate-artifacts.mjs ./artifacts < candidate.json

This checks the receipt shape and the SHA-256 of each retained supplemental file.
A missing, empty, or different file fails the check. It does not check provenance
or whether the observations meet release criteria. Retain the unedited N-01 and
N-03 logs too; a reviewer must compare them to the receipt and confirm they and
all eight files are from the same candidate and representative device. No output
from these scripts permits enabling profile `0x0001`.
