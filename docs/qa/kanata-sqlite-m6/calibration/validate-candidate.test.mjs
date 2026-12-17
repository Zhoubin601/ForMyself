import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdtempSync, rmSync, unlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { spawnSync } from 'node:child_process';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { supplementNames, validateCandidate } from './validate-candidate.mjs';
import { verifyCandidateArtifacts } from './verify-candidate-artifacts.mjs';

function fixture() {
  const run = {
    sourceSha: 'a'.repeat(40), runId: 'test-fixture-only', deviceKind: 'physical-reported',
    candidate: {
      profile: '0x0001', iterations: 600000, frameBytes: 1000, maxDataFrames: 10,
      maxPlaintextBytes: 10000, maxPackageBytes: 12000, maxTextBytes: 40,
      maxRowBytes: 85, maxRows: 512,
    },
    n01: {
      ENV_AND_PROVIDERS: { sdkInt: 34, abis: 'arm64-v8a', hardware: 'test-fixture',
        webViewVersion: '100', macProvider: 'test-mac', gcmProvider: 'test-gcm' },
      PERF_AND_CANCEL: { impl: 'zero_alloc_java_sha256_midstate', pbkdf2_600k_cold_ms: 500,
        pbkdf2_600k_warm_5runs_ms: '[450, 480, 495, 459, 460]', cancel_600k_latency_ms: 0 },
      F08_STD_VECTORS_AND_WIPE: { outputBufferWipedAfterCancel: true,
        invalidArgRejectedWithoutPollutingCallerBuffer: true },
    },
    n03: {
      N03_LONG_FIELDS_AND_BOUNDED_MEMORY: { targetExactRoundtripVerified: true,
        over2MiBTextRejectedBeforeAlloc: 'test-stage', over4MiBRowRejectedBeforeAlloc: 'test-stage',
        schemeC_peakRssKiB: 80, schemeC_peakJavaHeapBytes: 500, schemeC_maxInFlightFrames: 2 },
      N03_BRIDGE_AND_WEBVIEW: { observedMaxBridgeBytes: 32, appPlusWebViewVmRssKiB: 80,
        appPlusWebViewVmHwmKiB: 100 },
    },
    supplements: {},
  };
  for (const iterations of [100000, 210000, 300000, 600000]) {
    run.n01.PERF_AND_CANCEL['iter_' + iterations + '_ms'] = 400;
    run.n01.PERF_AND_CANCEL['iter_' + iterations + '_rss_kib'] = 80;
  }
  for (const name of ['exactCandidateBoundaries', 'worstLegalBusinessRow', 'stagingBindAndReopen',
    'lowSpace', 'highWal', 'shortRead', 'candidateKdfAndCancel', 'processMemory']) {
    run.supplements[name] = { outcome: 'observed', artifactSha256: 'b'.repeat(64) };
  }
  return run;
}

test('structurally complete fixture still requires manual provenance and approval review', () => {
  assert.deepEqual(validateCandidate(fixture()), {
    candidateReceiptComplete: true, manualReviewRequired: true, missing: [],
  });
});

test('cannot relabel synthetic profile, emulator, or unmeasured candidate iterations', () => {
  const r = fixture();
  r.candidate.profile = '0xff01';
  r.candidate.iterations = 300000;
  r.deviceKind = 'emulator';
  assert.deepEqual(validateCandidate(r).missing, [
    'deviceKind.representative-review-required', 'candidate.profile', 'n01.PERF_AND_CANCEL',
  ]);
});

test('historical probe dumps alone cannot complete N-03 for a candidate', () => {
  const r = fixture();
  delete r.n03.N03_BRIDGE_AND_WEBVIEW;
  r.n03.N03_LONG_FIELDS_AND_BOUNDED_MEMORY.targetExactRoundtripVerified = false;
  delete r.supplements.exactCandidateBoundaries;
  r.supplements.lowSpace.outcome = 'skipped';
  r.supplements.shortRead.artifactSha256 = 'not-a-digest';
  delete r.supplements.processMemory;
  assert.deepEqual(validateCandidate(r).missing, [
    'n03.N03_LONG_FIELDS_AND_BOUNDED_MEMORY', 'n03.N03_BRIDGE_AND_WEBVIEW',
    'supplements.exactCandidateBoundaries', 'supplements.lowSpace', 'supplements.shortRead', 'supplements.processMemory',
  ]);
});

test('unsafe integers, impossible limits, and injected approval are rejected', () => {
  const r = fixture();
  r.approved = true;
  r.candidate.maxPlaintextBytes = Number.MAX_SAFE_INTEGER + 1;
  r.candidate.maxPackageBytes = 20;
  assert.deepEqual(validateCandidate(r).missing, [
    'receipt.shape', 'candidate.maxPlaintextBytes', 'candidate.limitRelationships',
  ]);
});

test('CLI returns bounded status; malformed receipt never echoes submitted content', () => {
  const entry = fileURLToPath(new URL('./validate-candidate.mjs', import.meta.url));
  const invoke = (input) => spawnSync(process.execPath, [entry], { input, encoding: 'utf8' });
  assert.equal(invoke(JSON.stringify(fixture())).status, 0);
  const incomplete = invoke('{}');
  assert.equal(incomplete.status, 1);
  assert.equal(JSON.parse(incomplete.stdout).manualReviewRequired, true);
  const malformed = invoke('malformed-sensitive-placeholder');
  assert.equal(malformed.status, 2);
  assert.equal(malformed.stderr, 'Invalid calibration receipt JSON\n');
});


test('a physical claim does not override x86 ABI or known emulator hardware', () => {
  const r = fixture();
  r.n01.ENV_AND_PROVIDERS.abis = 'x86_64,x86,arm64-v8a';
  assert.deepEqual(validateCandidate(r).missing, ['n01.representative-arm64-consistency']);
  r.n01.ENV_AND_PROVIDERS.abis = '[arm64-v8a, armeabi-v7a]';
  r.n01.ENV_AND_PROVIDERS.hardware = 'ranchu';
  assert.deepEqual(validateCandidate(r).missing, ['n01.representative-arm64-consistency']);
  r.n01.ENV_AND_PROVIDERS.hardware = 'test-fixture';
  assert.equal(validateCandidate(r).candidateReceiptComplete, true);
  assert.equal(validateCandidate(r).manualReviewRequired, true);
});

test('retained artifact bytes must match all eight hashes and still require manual review', async (t) => {
  const directory = mkdtempSync(join(tmpdir(), 'p7-receipt-'));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  const receipt = fixture();
  for (const name of supplementNames) {
    const synthetic = 'synthetic evidence for ' + name;
    writeFileSync(join(directory, name + '.evidence'), synthetic);
    receipt.supplements[name].artifactSha256 = createHash('sha256').update(synthetic).digest('hex');
  }
  const exact = await verifyCandidateArtifacts(receipt, directory);
  assert.equal(exact.artifactHashesMatch, true);
  assert.equal(exact.manualReviewRequired, true);

  writeFileSync(join(directory, 'lowSpace.evidence'), 'different synthetic evidence');
  writeFileSync(join(directory, 'highWal.evidence'), '');
  unlinkSync(join(directory, 'shortRead.evidence'));
  const invalid = await verifyCandidateArtifacts(receipt, directory);
  assert.equal(invalid.candidateReceiptComplete, true);
  assert.equal(invalid.artifactHashesMatch, false);
  assert.deepEqual(invalid.artifacts.filter(({ state }) => state !== 'sha256-match'), [
    { name: 'lowSpace', state: 'sha256-mismatch' },
    { name: 'highWal', state: 'not-nonempty-file' },
    { name: 'shortRead', state: 'missing-or-unreadable' },
  ]);

  receipt.deviceKind = 'emulator';
  const emulator = await verifyCandidateArtifacts(receipt, directory);
  assert.equal(emulator.artifactHashesMatch, false);
  assert.deepEqual(emulator.artifacts, []);
});
