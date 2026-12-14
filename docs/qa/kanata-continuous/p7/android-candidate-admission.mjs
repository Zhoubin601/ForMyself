const SHA256_LOWER_HEX_RE = /^[0-9a-f]{64}$/
const GIT_SHA1_LOWER_HEX_RE = /^[0-9a-f]{40}$/

const FIELD_SPECS = [
  {
    field: 'platform',
    type: 'string',
    expected: 'android',
    missingReason: 'MISSING_PLATFORM',
    typeReason: 'INVALID_PLATFORM_TYPE',
    valueReasons: {
      web: 'WEB_PLATFORM_NOT_ALLOWED',
    },
    mismatchReason: 'PLATFORM_NOT_ANDROID',
  },
  {
    field: 'packageName',
    type: 'string',
    expected: 'com.yubin.formyself.p7qa',
    missingReason: 'MISSING_PACKAGE_NAME',
    typeReason: 'INVALID_PACKAGE_NAME_TYPE',
    valueReasons: {
      'com.yubin.formyself': 'ORDINARY_PACKAGE_NOT_ALLOWED',
      'com.yubin.formyself.m2qa': 'M2QA_PACKAGE_NOT_P7QA',
    },
    mismatchReason: 'INVALID_PACKAGE_NAME',
  },
  {
    field: 'syntheticDataOnly',
    type: 'boolean',
    expected: true,
    missingReason: 'MISSING_SYNTHETIC_DATA_ONLY',
    typeReason: 'INVALID_SYNTHETIC_DATA_ONLY_TYPE',
    mismatchReason: 'SYNTHETIC_DATA_ONLY_REQUIRED',
  },
  {
    field: 'canonicalStorage',
    type: 'string',
    expected: 'sqlite',
    missingReason: 'MISSING_CANONICAL_STORAGE',
    typeReason: 'INVALID_CANONICAL_STORAGE_TYPE',
    valueReasons: {
      legacy: 'LEGACY_CANONICAL_STORAGE_NOT_ALLOWED',
    },
    mismatchReason: 'INVALID_CANONICAL_STORAGE',
  },
  {
    field: 'sqlitePluginActivated',
    type: 'boolean',
    expected: true,
    missingReason: 'MISSING_SQLITE_PLUGIN_ACTIVATED',
    typeReason: 'INVALID_SQLITE_PLUGIN_ACTIVATED_TYPE',
    mismatchReason: 'SQLITE_PLUGIN_NOT_ACTIVATED',
  },
  {
    field: 'productUiVerified',
    type: 'boolean',
    expected: true,
    missingReason: 'MISSING_PRODUCT_UI_VERIFIED',
    typeReason: 'INVALID_PRODUCT_UI_VERIFIED_TYPE',
    mismatchReason: 'PRODUCT_UI_NOT_VERIFIED',
  },
  {
    field: 'verifiedCapabilitySource',
    type: 'string',
    expected: 'native-runtime',
    missingReason: 'MISSING_VERIFIED_CAPABILITY_SOURCE',
    typeReason: 'INVALID_VERIFIED_CAPABILITY_SOURCE_TYPE',
    valueReasons: {
      'm7-synthetic-probe': 'M7_SYNTHETIC_PROBE_INSUFFICIENT',
      'build-flag': 'BUILD_FLAG_ONLY_INSUFFICIENT',
    },
    mismatchReason: 'CAPABILITY_SOURCE_NOT_NATIVE_RUNTIME',
  },
  {
    field: 'appApkSha256',
    type: 'string',
    pattern: SHA256_LOWER_HEX_RE,
    missingReason: 'MISSING_APP_APK_SHA256',
    typeReason: 'INVALID_APP_APK_SHA256_TYPE',
    mismatchReason: 'INVALID_APP_APK_SHA256',
  },
  {
    field: 'testApkSha256',
    type: 'string',
    pattern: SHA256_LOWER_HEX_RE,
    missingReason: 'MISSING_TEST_APK_SHA256',
    typeReason: 'INVALID_TEST_APK_SHA256_TYPE',
    mismatchReason: 'INVALID_TEST_APK_SHA256',
  },
  {
    field: 'candidateSha',
    type: 'string',
    pattern: GIT_SHA1_LOWER_HEX_RE,
    missingReason: 'MISSING_CANDIDATE_SHA',
    typeReason: 'INVALID_CANDIDATE_SHA_TYPE',
    mismatchReason: 'INVALID_CANDIDATE_SHA',
  },
  {
    field: 'legacyFallbackEnabled',
    type: 'boolean',
    expected: false,
    missingReason: 'MISSING_LEGACY_FALLBACK_ENABLED',
    typeReason: 'INVALID_LEGACY_FALLBACK_ENABLED_TYPE',
    mismatchReason: 'LEGACY_FALLBACK_ENABLED',
  },
]

function validateField(receipt, spec) {
  if (!Object.hasOwn(receipt, spec.field)) return spec.missingReason
  const value = receipt[spec.field]
  if (value === undefined || value === null) return spec.missingReason
  if (typeof value !== spec.type) return spec.typeReason
  if (spec.pattern) {
    return spec.pattern.test(value) ? null : spec.mismatchReason
  }
  if (value === spec.expected) return null
  if (spec.valueReasons && Object.hasOwn(spec.valueReasons, value)) {
    return spec.valueReasons[value]
  }
  return spec.mismatchReason
}

/**
 * Pure static admission check for a P7 Android QA candidate receipt.
 * Does not perform disk, network, or process operations, ignores deviceEvidenceStatus,
 * and never emits PASS.
 *
 * @param {unknown} receipt
 * @returns {{
 *   status: 'ready-for-device-test' | 'blocked',
 *   admitted: boolean,
 *   reasons: string[],
 *   deviceEvidenceEvaluated: false
 * }}
 */
export function assessP7AndroidCandidate(receipt) {
  if (!receipt || typeof receipt !== 'object' || Array.isArray(receipt)) {
    return {
      status: 'blocked',
      admitted: false,
      reasons: ['INVALID_RECEIPT'],
      deviceEvidenceEvaluated: false,
    }
  }

  const reasons = []
  for (const spec of FIELD_SPECS) {
    const reason = validateField(receipt, spec)
    if (reason) reasons.push(reason)
  }

  const admitted = reasons.length === 0
  return {
    status: admitted ? 'ready-for-device-test' : 'blocked',
    admitted,
    reasons,
    deviceEvidenceEvaluated: false,
  }
}
