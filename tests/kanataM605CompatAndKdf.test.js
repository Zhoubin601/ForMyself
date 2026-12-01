import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { webcrypto } from 'node:crypto'
import test from 'node:test'

import {
  buildFullBackupSnapshot,
  normalizeFullBackupSnapshot,
} from '../src/services/fullBackup.js'
import {
  buildKanataFullBackupSnapshot,
  prepareKanataFullRestore,
  buildKanataChatBackupSnapshot,
  readKanataChatBackupSnapshot,
  validateKanataRestoreSnapshot,
} from '../src/features/chat/backup/kanataBackup.js'
import { createEmptyKanataData } from '../src/features/chat/domain/kanataCore.js'
import { instantiateWorldPreset } from '../src/features/chat/domain/presetCore.js'
import preset from '../src/features/chat/presets/abydos.v1.json' with { type: 'json' }
import {
  PORTABLE_PRODUCTION_PROFILE,
  PORTABLE_SYNTHETIC_PROFILE,
  PORTABLE_SYNTHETIC_ITERATIONS,
  PORTABLE_ERROR_CODES,
} from '../src/features/chat/backup/portable/constants.js'
import {
  decodePublicHeader,
  encodePublicHeader,
} from '../src/features/chat/backup/portable/containerCodec.js'
import {
  encodePasswordBytes,
  hexToBytes,
  bytesToHex,
  asciiBytes,
  concatBytes,
} from '../src/features/chat/backup/portable/bytes.js'
import {
  KANATA_SCHEMA_005_FINGERPRINT,
  PORTABLE_TABLES,
  PORTABLE_FOOTER_TABLES,
} from '../src/features/chat/backup/portable/catalog.js'
import {
  KANATA_SCHEMA_MIGRATIONS,
  KANATA_SCHEMA_VERSION,
  KANATA_SCHEMA_APPLICATION_ID,
} from '../src/features/chat/storage/sqlite/kanataSchema.js'

const ROOT = resolve(import.meta.dirname, '..')
const VECTORS_V1 = JSON.parse(readFileSync(resolve(ROOT, 'docs/qa/kanata-sqlite-m6/portable/vectors-v1.json'), 'utf8'))

const makeKanataData = () => instantiateWorldPreset(createEmptyKanataData('user-local'), preset, {
  initializationKey: 'm605-compat',
  now: 1700000000000,
  timeZone: 'Asia/Shanghai',
  idFactory: (kind, key) => `${kind}-${[...key].reduce((v, c) => ((v * 31 + c.charCodeAt(0)) >>> 0), 1).toString(16)}`,
})

async function webPbkdf2HmacSha256(passwordBytes, saltBytes, iterations, keyBits = 256) {
  const key = await webcrypto.subtle.importKey('raw', passwordBytes, 'PBKDF2', false, ['deriveBits'])
  const bits = await webcrypto.subtle.deriveBits(
    { name: 'PBKDF2', hash: 'SHA-256', salt: saltBytes, iterations },
    key,
    keyBits,
  )
  return new Uint8Array(bits)
}

test('M6-05 兼容矩阵：formyself-full-backup v1～v12 逐版本核心记录、默认值与旧聊天隔离', () => {
  for (let version = 1; version <= 12; version += 1) {
    const legacy = buildFullBackupSnapshot({
      savings: [{ id: `s-${version}`, name: `省钱v${version}`, records: [{ amount: version * 10 }] }],
      weight: [{ id: `w-${version}`, date: '2026-10-01', weight: 62.5 }],
      mood: [{ id: `m-${version}`, date: '2026-10-01', mood: 'good', note: `v${version}` }],
      passwords: [{ id: `p-${version}`, appName: `App${version}`, password: 'synthetic-only-password' }],
      schedules: { series: [{ id: `sc-${version}`, title: `日程v${version}`, startDate: '2026-10-02', startTime: '09:00' }], occurrences: [], categories: [] },
      chat: { messages: [{ id: `cm-${version}`, role: 'user', content: `old-chat-${version}`, createdAt: 1700000000000 }] },
    }, '2026-10-01T00:00:00.000Z')
    legacy.version = version
    if (version < 2) delete legacy.data.schedules
    if (version < 3) delete legacy.data.chat
    if (version < 12) delete legacy.settings.requireAppUnlock

    const normalized = normalizeFullBackupSnapshot(legacy)
    assert.equal(normalized.data.weight[0].id, `w-${version}`)
    assert.equal(normalized.data.passwords[0].id, `p-${version}`)
    if (version < 12) {
      assert.equal(normalized.settings.requireAppUnlock, true)
    }

    // Kanata full restore path requires explicit discard consent for v1-v12 and never revives old chat
    assert.throws(() => prepareKanataFullRestore(legacy), /LEGACY_CHAT_DISCARD_CONFIRMATION_REQUIRED/)
    const plan = prepareKanataFullRestore(legacy, { legacyChat: 'discard' })
    assert.equal(plan.mode, 'preserve')
    assert.equal(plan.kanata, null)
  }
})

test('M6-05 兼容矩阵：v13 完整备份、旧 kanata-chat-backup v1 与未知版本/scope/必需字段拒绝', () => {
  const kanata = makeKanataData()
  const v13 = buildKanataFullBackupSnapshot({
    savings: { data: [{ id: 's-13' }], metadata: { groups: [] } },
    weight: { data: [{ id: 'w-13', date: '2026-10-01', weight: 60 }] },
    mood: { data: [], metadata: {} },
    passwords: { data: [], metadata: { categories: [] } },
    schedules: { data: {} },
    chat: { data: kanata },
    settings: { data: {} },
  }, '2026-10-01T00:00:00.000Z')
  assert.equal(v13.version, 13)
  const plan = prepareKanataFullRestore(v13)
  assert.equal(plan.mode, 'replace')
  assert.deepEqual(plan.kanata, kanata)

  const singleV1 = buildKanataChatBackupSnapshot(kanata)
  assert.equal(singleV1.type, 'kanata-chat-backup')
  assert.equal(singleV1.version, 1)
  assert.deepEqual(readKanataChatBackupSnapshot(singleV1).data, kanata)

  // Unknown backup versions, unknown types, unknown taskPolicy, missing required datasets must fail closed
  assert.throws(() => prepareKanataFullRestore({ ...v13, version: 14 }), /UNSUPPORTED_FULL_BACKUP_VERSION/)
  assert.throws(() => prepareKanataFullRestore({ ...v13, type: 'unknown-backup-type' }), /INVALID_FULL_BACKUP_TYPE/)
  assert.throws(() => readKanataChatBackupSnapshot({ ...singleV1, type: 'formyself-chat-backup' }), /LEGACY_CHAT_BACKUP_UNSUPPORTED/)
  assert.throws(() => readKanataChatBackupSnapshot({ ...singleV1, version: 2 }), /UNSUPPORTED_KANATA_CHAT_BACKUP_VERSION|INVALID_/)
  assert.throws(() => readKanataChatBackupSnapshot({ ...singleV1, taskPolicy: 'unknown-scope-policy' }), /UNSUPPORTED_KANATA_TASK_POLICY/)
  assert.throws(() => validateKanataRestoreSnapshot({ ...plan, mode: 'merge' }), /INVALID_KANATA_RESTORE_MODE/)
  assert.throws(() => normalizeFullBackupSnapshot({ ...v13, version: 12, data: { ...v13.data, weight: undefined } }), /INVALID_FULL_BACKUP_WEIGHT/)
})

test('M6-05 KPB1 v1 协议冻结与未知格式/Profile/Scope 严格拒绝', () => {
  const salt = hexToBytes(VECTORS_V1.material.saltHex)
  const backupId = hexToBytes(VECTORS_V1.material.backupIdHex)
  const header = encodePublicHeader({ salt, backupId })
  const decoded = decodePublicHeader(header)
  assert.equal(decoded.format, 1)
  assert.equal(decoded.suite, 1)
  assert.equal(decoded.profile, PORTABLE_SYNTHETIC_PROFILE)
  assert.equal(decoded.iterations, PORTABLE_SYNTHETIC_ITERATIONS)
  assert.equal(decoded.scope, 1)

  // Unknown format version
  const badVersion = new Uint8Array(header)
  badVersion[9] = 2
  assert.throws(() => decodePublicHeader(badVersion), err => err?.code === PORTABLE_ERROR_CODES.UNSUPPORTED_FORMAT)

  // Unknown KDF profile (e.g. 0x0002)
  const badProfile = new Uint8Array(header)
  badProfile[12] = 0x00
  badProfile[13] = 0x02
  assert.throws(() => decodePublicHeader(badProfile), err => err?.code === PORTABLE_ERROR_CODES.UNSUPPORTED_FORMAT)

  // Unknown scope (e.g. 2)
  const badScope = new Uint8Array(header)
  badScope[52] = 2
  assert.throws(() => decodePublicHeader(badScope), err => err?.code === PORTABLE_ERROR_CODES.UNSUPPORTED_FORMAT)

  // Reserved non-zero bytes
  const badReserved = new Uint8Array(header)
  badReserved[63] = 1
  assert.throws(() => decodePublicHeader(badReserved), err => err?.code === PORTABLE_ERROR_CODES.UNSUPPORTED_FORMAT)
})

test('M6-05 KDF Profile 0x0001：Web 侧严格 UTF-8、1024 字节边界、孤立代理拒绝与固定 KAT 字节一致', async () => {
  assert.equal(PORTABLE_PRODUCTION_PROFILE, 0x0001)
  assert.equal(PORTABLE_SYNTHETIC_PROFILE, 0xff01)
  assert.notEqual(PORTABLE_PRODUCTION_PROFILE, PORTABLE_SYNTHETIC_PROFILE)

  // Official v1 KAT vector: exact byte-for-byte match with Python & Android Native!
  const katPwBytes = encodePasswordBytes(VECTORS_V1.password)
  const salt16 = hexToBytes(VECTORS_V1.material.saltHex)
  const backupId16 = hexToBytes(VECTORS_V1.material.backupIdHex)
  const domainSalt = concatBytes(asciiBytes('KPB1/KEK\0'), salt16, backupId16)
  const derived = await webPbkdf2HmacSha256(katPwBytes, domainSalt, 600_000, 256)
  assert.equal(bytesToHex(derived), VECTORS_V1.emptyPackage.baseKekHex)

  // Strict UTF-8 edge cases: ASCII, Chinese, Astral emoji, NFC vs NFD, leading BOM, embedded NUL
  const edgeSalt = asciiBytes('0123456789abcdef')
  const nfc = await webPbkdf2HmacSha256(encodePasswordBytes('\u00e9'), edgeSalt, 1000, 256)
  const nfd = await webPbkdf2HmacSha256(encodePasswordBytes('e\u0301'), edgeSalt, 1000, 256)
  assert.notEqual(bytesToHex(nfc), bytesToHex(nfd))

  const bom = await webPbkdf2HmacSha256(encodePasswordBytes('\ufeffsecret'), edgeSalt, 1000, 256)
  const noBom = await webPbkdf2HmacSha256(encodePasswordBytes('secret'), edgeSalt, 1000, 256)
  assert.notEqual(bytesToHex(bom), bytesToHex(noBom))

  const nulA = await webPbkdf2HmacSha256(encodePasswordBytes('a\u0000b'), edgeSalt, 1000, 256)
  const nulB = await webPbkdf2HmacSha256(encodePasswordBytes('a'), edgeSalt, 1000, 256)
  assert.notEqual(bytesToHex(nulA), bytesToHex(nulB))

  // Exact 1024-byte UTF-8 boundary passes; 1025-byte and lone surrogates reject
  assert.equal(encodePasswordBytes('A'.repeat(1024)).length, 1024)
  assert.equal(encodePasswordBytes('📦'.repeat(256)).length, 1024)
  for (const invalid of ['', 'A'.repeat(1025), '📦'.repeat(257), '\uD800', '\uDC00', 'abc\uD83D', '\uDCE6xyz']) {
    assert.throws(() => encodePasswordBytes(invalid), err => err?.code === PORTABLE_ERROR_CODES.INVALID_PASSWORD_INPUT)
  }
})

test('M6-05 冻结边界：Schema 001～005、53 表目录、生产隔离与 Android OS Backup 规则验证', () => {
  // Schema 001-005 frozen
  assert.equal(KANATA_SCHEMA_VERSION, 5)
  assert.equal(KANATA_SCHEMA_APPLICATION_ID, 0x4b4e5441)
  assert.deepEqual(KANATA_SCHEMA_MIGRATIONS.map(m => m.version), [1, 2, 3, 4, 5])
  assert.equal(PORTABLE_TABLES.length, 53)
  assert.equal(PORTABLE_FOOTER_TABLES.length, 50)
  assert.equal(KANATA_SCHEMA_005_FINGERPRINT, '8d4ede29039ca2958146250e618ee78e76163490e47eeaaab74b02dde852f39a')

  // Production isolation invariants
  const buildGradle = readFileSync(resolve(ROOT, 'android/app/build.gradle'), 'utf8')
  assert.match(buildGradle, /buildConfigField 'boolean', 'KANATA_M2_SYNTHETIC', 'false'/)
  assert.match(buildGradle, /variant\.enable = false/)

  const canonicalCandidate = readFileSync(resolve(ROOT, 'src/application/kanataSqliteCandidate.js'), 'utf8')
  assert.match(canonicalCandidate, /kanataCanonicalStorage\s*=\s*['"]legacy['"]/)

  const manifest = readFileSync(resolve(ROOT, 'android/app/src/main/AndroidManifest.xml'), 'utf8')
  assert.match(manifest, /android:fullBackupContent="@xml\/backup_rules"/)
  assert.match(manifest, /android:dataExtractionRules="@xml\/data_extraction_rules"/)

  const backupRules = readFileSync(resolve(ROOT, 'android/app/src/main/res/xml/backup_rules.xml'), 'utf8')
  const extractionRules = readFileSync(resolve(ROOT, 'android/app/src/main/res/xml/data_extraction_rules.xml'), 'utf8')
  for (const requiredPath of [
    'formyself',
    'kanata-tx-control-v1',
    'spool',
    'CapacitorStorage.xml',
    'NativeBiometricSharedPreferences.xml',
    'domain="sharedpref" path="."',
  ]) {
    assert.ok(backupRules.includes(requiredPath), `backup_rules.xml missing ${requiredPath}`)
    assert.ok(extractionRules.includes(requiredPath), `data_extraction_rules.xml missing ${requiredPath}`)
  }
  assert.ok(!backupRules.includes('NativeBiometricKey.xml'), 'backup_rules.xml must not reference nonexistent NativeBiometricKey.xml')
  assert.ok(!extractionRules.includes('NativeBiometricKey.xml'), 'data_extraction_rules.xml must not reference nonexistent NativeBiometricKey.xml')
  assert.ok(extractionRules.includes('<cloud-backup>') && extractionRules.includes('<device-transfer>'))
})
