/**
 * QA receipt envelope (one device/run): sourceSha (40 hex), runId (opaque bounded
 * token), deviceKind (physical-reported/emulator/unknown), candidate (target
 * profile and proposed limits), n01/n03 (original probe JSON records), and
 * supplements (named outcome + SHA-256 of an independently retained artifact).
 * No artifact, device claim, measured budget, release tuple or approval is
 * authenticated here. Run with node validate-candidate.mjs < candidate.json.
 */
import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

const limits = [
  'iterations', 'frameBytes', 'maxDataFrames', 'maxPlaintextBytes',
  'maxPackageBytes', 'maxTextBytes', 'maxRowBytes', 'maxRows',
];
export const supplementNames = Object.freeze([
  'exactCandidateBoundaries', 'worstLegalBusinessRow', 'stagingBindAndReopen',
  'lowSpace', 'highWal', 'shortRead', 'candidateKdfAndCancel', 'processMemory',
]);
const impl = 'zero_alloc_java_sha256_midstate';
const positive = (x) => Number.isSafeInteger(x) && x > 0;
const nonnegative = (x) => Number.isSafeInteger(x) && x >= 0;
const token = (x, pattern) => typeof x === 'string' && pattern.test(x);
const hasOnly = (x, names) =>
  x && typeof x === 'object' && !Array.isArray(x) &&
  Object.keys(x).every((name) => names.includes(name));

export function validateCandidate(receipt) {
  const missing = new Set();
  const requireField = (ok, field) => { if (!ok) missing.add(field); };
  const r = receipt ?? {};
  requireField(hasOnly(r, ['sourceSha', 'runId', 'deviceKind', 'candidate', 'n01', 'n03', 'supplements']), 'receipt.shape');
  requireField(token(r.sourceSha, /^[a-f0-9]{40}$/), 'sourceSha');
  requireField(token(r.runId, /^[A-Za-z0-9_-]{1,80}$/), 'runId');
  requireField(r.deviceKind === 'physical-reported', 'deviceKind.representative-review-required');

  const c = r.candidate ?? {};
  requireField(hasOnly(c, ['profile', ...limits]) && c.profile === '0x0001', 'candidate.profile');
  for (const field of limits) requireField(positive(c[field]), 'candidate.' + field);
  requireField(c.maxTextBytes <= c.maxRowBytes && c.maxRowBytes <= c.maxPlaintextBytes &&
    c.maxPlaintextBytes < c.maxPackageBytes && c.frameBytes <= c.maxPlaintextBytes &&
    BigInt(positive(c.frameBytes) ? c.frameBytes : 0) * BigInt(positive(c.maxDataFrames) ? c.maxDataFrames : 0)
      >= BigInt(positive(c.maxPlaintextBytes) ? c.maxPlaintextBytes : 1),
  'candidate.limitRelationships');

  const n01 = r.n01 ?? {};
  const env = n01.ENV_AND_PROVIDERS ?? {};
  requireField(Number.isSafeInteger(env.sdkInt) && env.sdkInt >= 24 &&
    [env.abis, env.hardware, env.webViewVersion, env.macProvider, env.gcmProvider]
      .every((v) => typeof v === 'string' && v.length > 0 && v.toLowerCase() !== 'unknown'),
  'n01.ENV_AND_PROVIDERS');
  // A claim of physical hardware cannot override incompatible or emulator probe fields.
  // This is a consistency check, not device attestation or a performance approval.
  const primaryAbi = typeof env.abis === 'string'
    ? env.abis.trim().replace(/^\[/, '').split(/[\s,\]]/, 1)[0] : '';
  const emulatorHardware = typeof env.hardware !== 'string' ||
    /(?:^|[_-])(?:ranchu|goldfish|vbox86|generic|qemu|cuttlefish)(?:$|[_-])/i.test(env.hardware.trim());
  requireField(primaryAbi === 'arm64-v8a' && !emulatorHardware, 'n01.representative-arm64-consistency');
  const perf = n01.PERF_AND_CANCEL ?? {};
  const warm = typeof perf.pbkdf2_600k_warm_5runs_ms === 'string' &&
    /^\[\d+(?:, \d+){4}\]$/.test(perf.pbkdf2_600k_warm_5runs_ms) &&
    perf.pbkdf2_600k_warm_5runs_ms.slice(1, -1).split(", ").map(Number).every(nonnegative);
  // Existing N-01 labels cold/warm and cancellation only for 600k. Do not
  // substitute those observations for another proposal's per-iteration cost.
  requireField(c.iterations === 600000 && perf.impl === impl && warm &&
    nonnegative(perf.pbkdf2_600k_cold_ms) && nonnegative(perf.cancel_600k_latency_ms) &&
    [100000, 210000, 300000, 600000].every((n) =>
      nonnegative(perf['iter_' + n + '_ms']) && positive(perf['iter_' + n + '_rss_kib'])),
  'n01.PERF_AND_CANCEL');
  requireField(n01.F08_STD_VECTORS_AND_WIPE?.outputBufferWipedAfterCancel === true &&
    n01.F08_STD_VECTORS_AND_WIPE?.invalidArgRejectedWithoutPollutingCallerBuffer === true,
  'n01.F08_STD_VECTORS_AND_WIPE');

  const n03 = r.n03 ?? {};
  const long = n03.N03_LONG_FIELDS_AND_BOUNDED_MEMORY ?? {};
  requireField(long.targetExactRoundtripVerified === true &&
    [long.over2MiBTextRejectedBeforeAlloc, long.over4MiBRowRejectedBeforeAlloc]
      .every((value) => token(value, /^[A-Za-z0-9_-]{1,80}$/)) &&
    positive(long.schemeC_maxInFlightFrames) && long.schemeC_maxInFlightFrames <= 2 &&
    positive(long.schemeC_peakRssKiB) && positive(long.schemeC_peakJavaHeapBytes),
  'n03.N03_LONG_FIELDS_AND_BOUNDED_MEMORY');
  // The legacy probe's appPlusWebView fields read /proc/self. Treat these
  // only as probe observations, not proof of renderer or aggregate peak.
  const bridge = n03.N03_BRIDGE_AND_WEBVIEW ?? {};
  requireField(positive(bridge.observedMaxBridgeBytes) &&
    positive(bridge.appPlusWebViewVmRssKiB) && positive(bridge.appPlusWebViewVmHwmKiB),
  'n03.N03_BRIDGE_AND_WEBVIEW');

  // Old N-03 runs use synthetic 0xff01 and do not prove the proposed tuple.
  // Supplemental pointers are required, never interpreted as verified proof.
  const supplements = r.supplements ?? {};
  requireField(hasOnly(supplements, supplementNames), 'supplements.shape');
  for (const name of supplementNames) {
    const entry = supplements[name];
    requireField(hasOnly(entry, ['outcome', 'artifactSha256']) &&
      entry.outcome === 'observed' && token(entry.artifactSha256, /^[a-f0-9]{64}$/),
    'supplements.' + name);
  }
  return { candidateReceiptComplete: missing.size === 0, manualReviewRequired: true, missing: [...missing] };
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  try {
    const result = validateCandidate(JSON.parse(readFileSync(0, 'utf8')));
    console.log(JSON.stringify(result));
    process.exitCode = result.candidateReceiptComplete ? 0 : 1;
  } catch {
    console.error('Invalid calibration receipt JSON');
    process.exitCode = 2;
  }
}
