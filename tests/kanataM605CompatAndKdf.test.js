import assert from 'node:assert/strict'
import { existsSync, readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { createHash, webcrypto } from 'node:crypto'
import test from 'node:test'

import {
  normalizeFullBackupSnapshot,
} from '../src/services/fullBackup.js'
import {
  prepareKanataFullRestore,
  readKanataChatBackupSnapshot,
  validateKanataRestoreSnapshot,
} from '../src/features/chat/backup/kanataBackup.js'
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
const FIXTURE_MANIFEST = JSON.parse(readFileSync(resolve(ROOT, 'docs/qa/kanata-sqlite-m6/fixtures/manifest.json'), 'utf8'))

const sha256Text = text => createHash('sha256').update(text, 'utf8').digest('hex')

async function webPbkdf2HmacSha256(passwordBytes, saltBytes, iterations, keyBits = 256) {
  const key = await webcrypto.subtle.importKey('raw', passwordBytes, 'PBKDF2', false, ['deriveBits'])
  const bits = await webcrypto.subtle.deriveBits(
    { name: 'PBKDF2', hash: 'SHA-256', salt: saltBytes, iterations },
    key,
    keyBits,
  )
  return new Uint8Array(bits)
}

test('M6-05 历史 Fixture 仓单完整性校验（SHA-256、Git 溯源与 v4 缺失诚实披露）', () => {
  assert.equal(FIXTURE_MANIFEST.schemaVersion, 1)
  assert.equal(FIXTURE_MANIFEST.fixtures.length, 13)

  const v4Missing = FIXTURE_MANIFEST.missingVersions.find(item => item.version === 4)
  assert.ok(v4Missing, 'manifest must disclose that FULL_BACKUP_VERSION = 4 never existed in Git history')
  assert.equal(v4Missing.status, 'NOT_PRESENT_IN_GIT_HISTORY')
  assert.equal(existsSync(resolve(ROOT, 'docs/qa/kanata-sqlite-m6/fixtures/full-backup/v04.json')), false)

  const seenVersions = []
  for (const entry of FIXTURE_MANIFEST.fixtures) {
    const absPath = resolve(ROOT, entry.path)
    assert.equal(existsSync(absPath), true, `Missing committed historical fixture: ${entry.path}`)
    const rawText = readFileSync(absPath, 'utf8')
    assert.equal(Buffer.byteLength(rawText, 'utf8'), entry.bytes, `Byte size mismatch for ${entry.path}`)
    assert.equal(sha256Text(rawText), entry.sha256, `SHA-256 mismatch for ${entry.path}`)
    assert.match(entry.sourceCommit, /^[0-9a-f]{40}$/)
    assert.equal(rawText.includes('U2FsdGVkX1'), false, `Private ciphertext forbidden in ${entry.path}`)

    const parsed = JSON.parse(rawText)
    assert.equal(parsed.type, entry.type)
    assert.equal(parsed.version, entry.version)
    if (entry.type === 'formyself-full-backup') seenVersions.push(entry.version)
  }
  assert.deepEqual(seenVersions, [1, 2, 3, 5, 6, 7, 8, 9, 10, 11, 12, 13])
})

test('M6-05 兼容矩阵：Git 历史序列化的 formyself-full-backup v1～v3 & v5～v12 真实 Fixture 兼容与旧聊天隔离', () => {
  const historicalFullEntries = FIXTURE_MANIFEST.fixtures.filter(
    entry => entry.type === 'formyself-full-backup' && entry.version >= 1 && entry.version <= 12,
  )
  assert.equal(historicalFullEntries.length, 11)

  for (const entry of historicalFullEntries) {
    const rawText = readFileSync(resolve(ROOT, entry.path), 'utf8')
    const raw = JSON.parse(rawText)
    const v = entry.version

    // Verify authentic historical schema absence BEFORE normalization
    if (v === 1) {
      assert.equal(Object.hasOwn(raw.data, 'schedules'), false)
      assert.equal(Object.hasOwn(raw.data, 'chat'), false)
      assert.equal(Object.hasOwn(raw.metadata, 'vault'), false)
    }
    if (v <= 2) {
      assert.equal(Object.hasOwn(raw.data, 'chat'), false)
    }
    if (v <= 9) {
      assert.equal(Object.hasOwn(raw.data, 'todos'), false)
    }
    if (v <= 11) {
      assert.equal(Object.hasOwn(raw.settings, 'security'), false)
      assert.equal(Object.hasOwn(raw.settings, 'requireAppUnlock'), false)
    }

    const normalized = normalizeFullBackupSnapshot(raw)
    assert.equal(normalized.data.savings[0].id, `sav-hist-v${v}-1`)
    assert.equal(normalized.data.weight[0].id, `wt-hist-v${v}-1`)
    assert.equal(normalized.data.mood[0].id, `md-hist-v${v}-1`)
    assert.equal(normalized.data.passwords[0].id, `pv-hist-v${v}-1`)
    assert.ok(Array.isArray(normalized.data.schedules.series))
    assert.equal(normalized.settings.requireAppUnlock, true)

    if (v >= 2) {
      assert.equal(normalized.data.schedules.series[0].id, `sch-hist-v${v}-1`)
      assert.ok(normalized.metadata.vault.categories.includes('工作'))
    } else {
      assert.equal(normalized.data.schedules.series.length, 0)
    }
    if (v >= 3) {
      assert.equal(normalized.data.chat.messages[0].id, `msg-h-${v}-1`)
    }
    if (v >= 5) {
      assert.equal(normalized.data.chat.openLoops[0].id, `loop-h-${v}-1`)
    }
    if (v >= 10) {
      assert.equal(normalized.data.todos.tasks[0].id, `td-hist-v${v}-1`)
    }

    // Legacy v1-v12 restores MUST require explicit legacyChat discard consent and NEVER revive legacy chat into Kanata
    assert.throws(() => prepareKanataFullRestore(raw), /LEGACY_CHAT_DISCARD_CONFIRMATION_REQUIRED/)
    const plan = prepareKanataFullRestore(raw, { legacyChat: 'discard' })
    assert.equal(plan.mode, 'preserve')
    assert.equal(plan.kanata, null)
    assert.equal(plan.backup.data.weight[0].id, `wt-hist-v${v}-1`)
    assert.equal(plan.backup.data.passwords[0].id, `pv-hist-v${v}-1`)
  }
})

test('M6-05 兼容矩阵：external version=4 read-compat-only 与损坏/缺省字段严格拒绝', () => {
  const v3Raw = JSON.parse(readFileSync(resolve(ROOT, 'docs/qa/kanata-sqlite-m6/fixtures/full-backup/v03.json'), 'utf8'))
  const externalV4Compat = { ...structuredClone(v3Raw), version: 4 }
  const normV4 = normalizeFullBackupSnapshot(externalV4Compat)
  assert.equal(normV4.data.weight[0].id, 'wt-hist-v3-1')
  assert.equal(normV4.settings.requireAppUnlock, true)
  assert.throws(() => prepareKanataFullRestore(externalV4Compat), /LEGACY_CHAT_DISCARD_CONFIRMATION_REQUIRED/)
  assert.equal(prepareKanataFullRestore(externalV4Compat, { legacyChat: 'discard' }).mode, 'preserve')

  // Corrupted or missing required datasets must fail closed
  const v12Raw = JSON.parse(readFileSync(resolve(ROOT, 'docs/qa/kanata-sqlite-m6/fixtures/full-backup/v12.json'), 'utf8'))
  assert.throws(() => normalizeFullBackupSnapshot(null), /INVALID_FULL_BACKUP/)
  assert.throws(() => normalizeFullBackupSnapshot({ ...v12Raw, data: null }), /INVALID_FULL_BACKUP_DATA/)
  assert.throws(() => normalizeFullBackupSnapshot({ ...v12Raw, settings: null }), /INVALID_FULL_BACKUP_SETTINGS/)
  assert.throws(() => normalizeFullBackupSnapshot({ ...v12Raw, data: { ...v12Raw.data, savings: 'bad' } }), /INVALID_FULL_BACKUP_SAVINGS/)
  assert.throws(() => normalizeFullBackupSnapshot({ ...v12Raw, data: { ...v12Raw.data, weight: undefined } }), /INVALID_FULL_BACKUP_WEIGHT/)
  assert.throws(() => normalizeFullBackupSnapshot({ ...v12Raw, data: { ...v12Raw.data, passwords: undefined } }), /INVALID_FULL_BACKUP_PASSWORDS/)
  assert.throws(() => normalizeFullBackupSnapshot({ ...v12Raw, version: 0 }), /UNSUPPORTED_FULL_BACKUP_VERSION/)
})

test('M6-05 兼容矩阵：真实 Fixture v13 完整备份、kanata-chat-backup v1 与未知版本/scope/必需字段拒绝', () => {
  const v13 = JSON.parse(readFileSync(resolve(ROOT, 'docs/qa/kanata-sqlite-m6/fixtures/full-backup/v13.json'), 'utf8'))
  assert.equal(v13.version, 13)
  assert.equal(v13.taskPolicy, 'pause-sending-v1')
  const plan = prepareKanataFullRestore(v13)
  assert.equal(plan.mode, 'replace')
  assert.ok(plan.kanata)
  assert.equal(plan.kanata.userId, 'user-synth-v13')
  assert.equal(plan.kanata.worlds.length, 1)
  assert.equal(plan.backup.data.todos.tasks[0].id, 'td-hist-v12-1')

  const singleV1 = JSON.parse(readFileSync(resolve(ROOT, 'docs/qa/kanata-sqlite-m6/fixtures/kanata-chat-backup/v01.json'), 'utf8'))
  assert.equal(singleV1.type, 'kanata-chat-backup')
  assert.equal(singleV1.version, 1)
  assert.equal(singleV1.taskPolicy, 'pause-sending-v1')
  const readChat = readKanataChatBackupSnapshot(singleV1)
  assert.equal(readChat.data.userId, 'user-synth-chat-v1')
  assert.equal(readChat.data.worlds.length, 1)

  // Unknown backup versions, unknown types, unknown taskPolicy/scope, missing required datasets must fail closed
  assert.throws(() => prepareKanataFullRestore({ ...v13, version: 14 }), /UNSUPPORTED_FULL_BACKUP_VERSION/)
  assert.throws(() => prepareKanataFullRestore({ ...v13, type: 'unknown-backup-type' }), /INVALID_FULL_BACKUP_TYPE/)
  assert.throws(() => prepareKanataFullRestore({ ...v13, taskPolicy: 'unknown-scope-policy' }), /UNSUPPORTED_KANATA_TASK_POLICY/)
  assert.throws(() => prepareKanataFullRestore({ ...v13, data: { ...v13.data, chat: null } }), /INVALID_/)
  assert.throws(() => readKanataChatBackupSnapshot({ ...singleV1, type: 'formyself-chat-backup' }), /LEGACY_CHAT_BACKUP_UNSUPPORTED/)
  assert.throws(() => readKanataChatBackupSnapshot({ ...singleV1, version: 2 }), /UNSUPPORTED_KANATA_CHAT_BACKUP_VERSION|INVALID_/)
  assert.throws(() => readKanataChatBackupSnapshot({ ...singleV1, taskPolicy: 'unknown-scope-policy' }), /UNSUPPORTED_KANATA_TASK_POLICY/)
  assert.throws(() => readKanataChatBackupSnapshot({ ...singleV1, data: null }), /INVALID_/)
  assert.throws(() => validateKanataRestoreSnapshot({ ...plan, mode: 'merge' }), /INVALID_KANATA_RESTORE_MODE/)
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
