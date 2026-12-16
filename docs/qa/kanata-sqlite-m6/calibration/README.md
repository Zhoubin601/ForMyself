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
