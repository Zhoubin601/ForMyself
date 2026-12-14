import assert from 'node:assert/strict'
import test from 'node:test'
import { assessP7AndroidCandidate } from '../docs/qa/kanata-continuous/p7/android-candidate-admission.mjs'

const VALID_APP_APK_SHA256 = 'a'.repeat(64)
const VALID_TEST_APK_SHA256 = 'b'.repeat(64)
const VALID_CANDIDATE_SHA = 'c'.repeat(40)

// Synthetic virtual receipt used solely to unit-test the static admission checker.
// It is not device evidence and does not indicate P7 readiness.
function makeVirtualReceipt(overrides = {}) {
  return {
    platform: 'android',
    packageName: 'com.yubin.formyself.p7qa',
    syntheticDataOnly: true,
    canonicalStorage: 'sqlite',
    sqlitePluginActivated: true,
    productUiVerified: true,
    verifiedCapabilitySource: 'native-runtime',
    appApkSha256: VALID_APP_APK_SHA256,
    testApkSha256: VALID_TEST_APK_SHA256,
    candidateSha: VALID_CANDIDATE_SHA,
    legacyFallbackEnabled: false,
    ...overrides,
  }
}

function assertOutputNeverContainsPass(result) {
  assert.doesNotMatch(JSON.stringify(result), /PASS/i)
}

test('P7 Android candidate admission admits a valid virtual receipt as ready-for-device-test without PASS', () => {
  const receipt = makeVirtualReceipt()
  const snapshot = JSON.stringify(receipt)

  const result = assessP7AndroidCandidate(receipt)

  assert.deepEqual(result, {
    status: 'ready-for-device-test',
    admitted: true,
    reasons: [],
    deviceEvidenceEvaluated: false,
  })
  assert.equal(JSON.stringify(receipt), snapshot)
  assertOutputNeverContainsPass(result)

  const nullProtoReceipt = Object.assign(Object.create(null), receipt)
  assert.deepEqual(assessP7AndroidCandidate(nullProtoReceipt), result)
})

test('deviceEvidenceStatus does not participate in static judgment and PASS never leaks to output', () => {
  for (const deviceEvidenceStatus of [undefined, null, 'not-run', 'pending', 'FAIL', 'PASS']) {
    const validResult = assessP7AndroidCandidate(makeVirtualReceipt({ deviceEvidenceStatus }))
    assert.equal(validResult.status, 'ready-for-device-test')
    assert.equal(validResult.admitted, true)
    assert.deepEqual(validResult.reasons, [])
    assert.equal(validResult.deviceEvidenceEvaluated, false)
    assertOutputNeverContainsPass(validResult)

    const blockedResult = assessP7AndroidCandidate(
      makeVirtualReceipt({ legacyFallbackEnabled: true, deviceEvidenceStatus }),
    )
    assert.equal(blockedResult.status, 'blocked')
    assert.equal(blockedResult.admitted, false)
    assert.deepEqual(blockedResult.reasons, ['LEGACY_FALLBACK_ENABLED'])
    assertOutputNeverContainsPass(blockedResult)
  }
})

test('rejects non-object, array, null, and undefined receipts', () => {
  for (const invalid of [undefined, null, 'android', 123, true, []]) {
    const result = assessP7AndroidCandidate(invalid)
    assert.equal(result.status, 'blocked')
    assert.equal(result.admitted, false)
    assert.deepEqual(result.reasons, ['INVALID_RECEIPT'])
    assertOutputNeverContainsPass(result)
  }
})

test('rejects missing or nullish required fields and inherited prototype properties', () => {
  const requiredFields = [
    ['platform', 'MISSING_PLATFORM'],
    ['packageName', 'MISSING_PACKAGE_NAME'],
    ['syntheticDataOnly', 'MISSING_SYNTHETIC_DATA_ONLY'],
    ['canonicalStorage', 'MISSING_CANONICAL_STORAGE'],
    ['sqlitePluginActivated', 'MISSING_SQLITE_PLUGIN_ACTIVATED'],
    ['productUiVerified', 'MISSING_PRODUCT_UI_VERIFIED'],
    ['verifiedCapabilitySource', 'MISSING_VERIFIED_CAPABILITY_SOURCE'],
    ['appApkSha256', 'MISSING_APP_APK_SHA256'],
    ['testApkSha256', 'MISSING_TEST_APK_SHA256'],
    ['candidateSha', 'MISSING_CANDIDATE_SHA'],
    ['legacyFallbackEnabled', 'MISSING_LEGACY_FALLBACK_ENABLED'],
  ]

  for (const [field, expectedReason] of requiredFields) {
    const omitted = makeVirtualReceipt()
    delete omitted[field]
    for (const candidate of [
      omitted,
      makeVirtualReceipt({ [field]: undefined }),
      makeVirtualReceipt({ [field]: null }),
    ]) {
      const result = assessP7AndroidCandidate(candidate)
      assert.equal(result.status, 'blocked')
      assert.equal(result.admitted, false)
      assert.deepEqual(result.reasons, [expectedReason])
      assertOutputNeverContainsPass(result)
    }
  }

  const inheritedOnly = Object.create(makeVirtualReceipt())
  const inheritedResult = assessP7AndroidCandidate(inheritedOnly)
  assert.equal(inheritedResult.status, 'blocked')
  assert.equal(inheritedResult.admitted, false)
  assert.equal(inheritedResult.reasons.length, requiredFields.length)
  assertOutputNeverContainsPass(inheritedResult)
})

test('rejects truthy/falsy coercions and wrong primitive types', () => {
  const typeFakeCases = [
    ['platform', 123, 'INVALID_PLATFORM_TYPE'],
    ['platform', true, 'INVALID_PLATFORM_TYPE'],
    ['packageName', 42, 'INVALID_PACKAGE_NAME_TYPE'],
    ['syntheticDataOnly', 'true', 'INVALID_SYNTHETIC_DATA_ONLY_TYPE'],
    ['syntheticDataOnly', 1, 'INVALID_SYNTHETIC_DATA_ONLY_TYPE'],
    ['syntheticDataOnly', false, 'SYNTHETIC_DATA_ONLY_REQUIRED'],
    ['canonicalStorage', ['sqlite'], 'INVALID_CANONICAL_STORAGE_TYPE'],
    ['sqlitePluginActivated', 'true', 'INVALID_SQLITE_PLUGIN_ACTIVATED_TYPE'],
    ['sqlitePluginActivated', 1, 'INVALID_SQLITE_PLUGIN_ACTIVATED_TYPE'],
    ['sqlitePluginActivated', false, 'SQLITE_PLUGIN_NOT_ACTIVATED'],
    ['productUiVerified', 'true', 'INVALID_PRODUCT_UI_VERIFIED_TYPE'],
    ['productUiVerified', 1, 'INVALID_PRODUCT_UI_VERIFIED_TYPE'],
    ['productUiVerified', false, 'PRODUCT_UI_NOT_VERIFIED'],
    ['verifiedCapabilitySource', true, 'INVALID_VERIFIED_CAPABILITY_SOURCE_TYPE'],
    ['appApkSha256', 123456, 'INVALID_APP_APK_SHA256_TYPE'],
    ['testApkSha256', {}, 'INVALID_TEST_APK_SHA256_TYPE'],
    ['candidateSha', 999, 'INVALID_CANDIDATE_SHA_TYPE'],
    ['legacyFallbackEnabled', 0, 'INVALID_LEGACY_FALLBACK_ENABLED_TYPE'],
    ['legacyFallbackEnabled', '', 'INVALID_LEGACY_FALLBACK_ENABLED_TYPE'],
    ['legacyFallbackEnabled', 'false', 'INVALID_LEGACY_FALLBACK_ENABLED_TYPE'],
    ['legacyFallbackEnabled', true, 'LEGACY_FALLBACK_ENABLED'],
  ]

  for (const [field, value, expectedReason] of typeFakeCases) {
    const result = assessP7AndroidCandidate(makeVirtualReceipt({ [field]: value }))
    assert.equal(result.status, 'blocked')
    assert.equal(result.admitted, false)
    assert.deepEqual(result.reasons, [expectedReason])
    assertOutputNeverContainsPass(result)
  }
})

test('rejects legacy mode, ordinary package, m2qa package, web platform, M7 probe, and build-flag self-attestation', () => {
  const domainRejections = [
    [{ canonicalStorage: 'legacy' }, 'LEGACY_CANONICAL_STORAGE_NOT_ALLOWED'],
    [{ legacyFallbackEnabled: true }, 'LEGACY_FALLBACK_ENABLED'],
    [{ packageName: 'com.yubin.formyself' }, 'ORDINARY_PACKAGE_NOT_ALLOWED'],
    [{ packageName: 'com.yubin.formyself.m2qa' }, 'M2QA_PACKAGE_NOT_P7QA'],
    [{ packageName: 'com.yubin.formyself.p7qa.test' }, 'INVALID_PACKAGE_NAME'],
    [{ platform: 'web' }, 'WEB_PLATFORM_NOT_ALLOWED'],
    [{ platform: 'Android' }, 'PLATFORM_NOT_ANDROID'],
    [{ verifiedCapabilitySource: 'm7-synthetic-probe' }, 'M7_SYNTHETIC_PROBE_INSUFFICIENT'],
    [{ verifiedCapabilitySource: 'synthetic-probe' }, 'CAPABILITY_SOURCE_NOT_NATIVE_RUNTIME'],
    [{ verifiedCapabilitySource: 'build-flag' }, 'BUILD_FLAG_ONLY_INSUFFICIENT'],
    [{ verifiedCapabilitySource: 'KANATA_M2_SYNTHETIC' }, 'CAPABILITY_SOURCE_NOT_NATIVE_RUNTIME'],
  ]

  for (const [overrides, expectedReason] of domainRejections) {
    const result = assessP7AndroidCandidate(makeVirtualReceipt(overrides))
    assert.equal(result.status, 'blocked')
    assert.equal(result.admitted, false)
    assert.deepEqual(result.reasons, [expectedReason])
    assertOutputNeverContainsPass(result)
  }
})

test('rejects invalid appApkSha256, testApkSha256, and candidateSha formats', () => {
  const invalidSha256Values = [
    '',
    'a'.repeat(63),
    'a'.repeat(65),
    'a'.repeat(40),
    'A'.repeat(64),
    'g'.repeat(64),
    '0x' + 'a'.repeat(62),
    ' ' + 'a'.repeat(63),
  ]

  for (const badHash of invalidSha256Values) {
    const appResult = assessP7AndroidCandidate(makeVirtualReceipt({ appApkSha256: badHash }))
    assert.equal(appResult.status, 'blocked')
    assert.deepEqual(appResult.reasons, ['INVALID_APP_APK_SHA256'])
    assertOutputNeverContainsPass(appResult)

    const testResult = assessP7AndroidCandidate(makeVirtualReceipt({ testApkSha256: badHash }))
    assert.equal(testResult.status, 'blocked')
    assert.deepEqual(testResult.reasons, ['INVALID_TEST_APK_SHA256'])
    assertOutputNeverContainsPass(testResult)
  }

  const invalidCandidateShaValues = [
    '',
    'c'.repeat(7),
    'c'.repeat(39),
    'c'.repeat(41),
    'c'.repeat(64),
    'C'.repeat(40),
    'z'.repeat(40),
    '0x' + 'c'.repeat(38),
    ' ' + 'c'.repeat(39),
  ]

  for (const badCandidate of invalidCandidateShaValues) {
    const result = assessP7AndroidCandidate(makeVirtualReceipt({ candidateSha: badCandidate }))
    assert.equal(result.status, 'blocked')
    assert.deepEqual(result.reasons, ['INVALID_CANDIDATE_SHA'])
    assertOutputNeverContainsPass(result)
  }
})

test('collects multiple blocking reasons deterministically when multiple checks fail', () => {
  const result = assessP7AndroidCandidate(
    makeVirtualReceipt({
      platform: 'web',
      packageName: 'com.yubin.formyself',
      canonicalStorage: 'legacy',
      verifiedCapabilitySource: 'build-flag',
      candidateSha: 'short',
      legacyFallbackEnabled: true,
    }),
  )

  assert.equal(result.status, 'blocked')
  assert.equal(result.admitted, false)
  assert.deepEqual(result.reasons, [
    'WEB_PLATFORM_NOT_ALLOWED',
    'ORDINARY_PACKAGE_NOT_ALLOWED',
    'LEGACY_CANONICAL_STORAGE_NOT_ALLOWED',
    'BUILD_FLAG_ONLY_INSUFFICIENT',
    'INVALID_CANDIDATE_SHA',
    'LEGACY_FALLBACK_ENABLED',
  ])
  assertOutputNeverContainsPass(result)
})
