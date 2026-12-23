import { mkdir, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { createHash } from 'node:crypto'
import { build } from 'esbuild'
import { m5Catalog } from '../docs/qa/kanata-sqlite-m5/catalog.mjs'
import { KANATA_SCHEMA_SQL as schema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { KANATA_SCHEMA_MIGRATIONS } from '../src/features/chat/storage/sqlite/kanataSchema.js'
import { nativeQuery } from '../docs/qa/kanata-sqlite-m5/fixture.mjs'
import { kanataSqliteFixture } from '../tests/helpers/kanataSqliteFixture.js'
import { encryptedFixture } from '../docs/qa/kanata-sqlite-m5/fixture.mjs'
import { decryptPassphraseAes, encryptPassphraseAes } from '../src/shared/crypto/passphraseAes.js'
import { KANATA_DATA_PATH } from '../src/features/chat/storage/kanataRepository.js'

const output = process.argv[2]
if (!output) throw Error('P7_LEGACY_MIGRATION_FIXTURE_OUTPUT_REQUIRED')
const password = '字🙂-test-only'
const hash = bytes => createHash('sha256').update(bytes, 'utf8').digest('hex')
async function writeFixture(count, suffix = '') {
const { legacy } = await encryptedFixture(kanataSqliteFixture(), count, password)
try {
  const primary = legacy.files.get(KANATA_DATA_PATH)
  const data = JSON.parse(decryptPassphraseAes(primary, password))
  const archivePages = data.messageArchives.map(descriptor => {
    const wire = legacy.files.get('formyself/kanata-pages-v1/' + descriptor.key + '.enc')
    if (hash(wire) !== descriptor.key || wire.length !== descriptor.bytes) throw Error('P7_FIXTURE_ARCHIVE_MISMATCH')
    return { key: descriptor.key, wire, plaintextHash: hash(decryptPassphraseAes(wire, password)) }
  })
  const headerHash = hash(decryptPassphraseAes(primary, password))
  const expectedArchives = data.messageArchives.reduce((total, page) => total + page.messages.length, 0)
  const wrongDescriptor = structuredClone(data)
  wrongDescriptor.messageArchives[0].messages[0].revision++
  const duplicateDescriptor = structuredClone(data)
  duplicateDescriptor.messageArchives.push(duplicateDescriptor.messageArchives[0])
  await mkdir(output, { recursive: true })
  const conversation = data.conversations[0]
  const identity = data.identities.find(row => row.worldId === conversation.worldId)
  if (!identity || !conversation.id || !conversation.revision) throw Error('P7_MIGRATED_CHAT_FIXTURE_SCOPE')
  if (!suffix) await writeFile(join(output, 'kanata-p7-migrated-chat-fixture.json'), JSON.stringify({
    worldId: conversation.worldId, conversationId: conversation.id, conversationRevision: conversation.revision,
    senderId: identity.id, senderName: identity.displayName,
  }) + '\n', 'utf8')
  await writeFile(join(output, 'kanata-p7-legacy-migration-v1' + suffix + '.json'), JSON.stringify({
    format: 'kanata-p7-legacy-migration-v1',
    primary,
    primaryHash: hash(primary),
    headerHash,
    dataset: data.userId,
    version: data.version,
    active: data.messages.length,
    archived: expectedArchives,
    archivePages,
    rotationVaultRecords: encryptPassphraseAes(JSON.stringify([{id: 'rotation-fixture-only', title: 'test', password: 'not-a-real-secret'}]), password),
    rotationVaultCategories: encryptPassphraseAes(JSON.stringify(['test-only']), password),
    wrongDescriptor: encryptPassphraseAes(JSON.stringify(wrongDescriptor), password),
    duplicateDescriptor: encryptPassphraseAes(JSON.stringify(duplicateDescriptor), password),
  }) + '\n', 'utf8')
 } finally {
  await legacy.release()
}
}
await writeFixture(55)
await writeFixture(105, '-105')

// Fixed migration command IDs are packaged only in the signed ordinary test APK.
// Derive the catalog from the existing M5 importer and schema, not from page SQL.
const m5 = await m5Catalog()
const entries = {}
const add = (mode, statements) => {
  for (const sql of statements) {
    const id = hash(sql)
    const tokens = sql.match(/'(?:''|[^'])*'|"(?:""|[^"])*"|\?/g) ?? []
    const entry = { mode, sql, arity: tokens.filter(token => token === '?').length }
    if (entries[id] && JSON.stringify(entries[id]) !== JSON.stringify(entry)) throw Error('P7_MIGRATION_CATALOG_CONFLICT')
    entries[id] = entry
  }
}
add('query', [...m5.queries, ...[
  schema.version, schema.foreignKeys, schema.applicationId, schema.objects, schema.journal, schema.times, schema.foreignKeyCheck,
].map(nativeQuery)])
add('write', [...m5.writes, schema.insertJournal, schema.insertTime])
add('ddl', [schema.setApplicationId, ...KANATA_SCHEMA_MIGRATIONS.flatMap(m => [...m.statements, schema.setVersion(m.version)])])
await writeFile(join(output, 'kanata-p7-legacy-migration-catalog.json'), JSON.stringify({ format: 'p7-legacy-migration-catalog-v1', entries, expectedCounts: m5.counts }) + '\n')
const bundle = await build({ entryPoints: ['docs/qa/kanata-continuous/p7/ordinary-legacy-migration-device.mjs'],
  bundle: true, platform: 'browser', format: 'iife', write: false, target: 'chrome100' })
await writeFile(join(output, 'kanata-p7-legacy-migration-device.js'), bundle.outputFiles[0].contents)
