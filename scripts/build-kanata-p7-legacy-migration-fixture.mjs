import { mkdir, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { createHash } from 'node:crypto'
import { build } from 'esbuild'
import { verifyP7MigrationCatalog } from './verify-kanata-p7-migration-catalog.mjs'
import { buildP7MigrationCatalog } from './build-kanata-p7-migration-catalog.mjs'
import { m5Catalog } from '../docs/qa/kanata-sqlite-m5/catalog.mjs'
import { kanataMigrationMessageCommands } from '../src/features/chat/storage/sqlite/kanataDataMigrationRows.js'
import { validateKanataData } from '../src/features/chat/domain/kanataValidation.js'
import { kanataSqliteFixture } from '../tests/helpers/kanataSqliteFixture.js'
import { encryptedFixture } from '../docs/qa/kanata-sqlite-m5/fixture.mjs'
import { decryptPassphraseAes, encryptPassphraseAes } from '../src/shared/crypto/passphraseAes.js'
import { KANATA_DATA_PATH } from '../src/features/chat/storage/kanataRepository.js'

const output = process.argv[2]
if (!output) throw Error('P7_LEGACY_MIGRATION_FIXTURE_OUTPUT_REQUIRED')
const password = '字🙂-test-only'
const hash = bytes => createHash('sha256').update(bytes, 'utf8').digest('hex')
function migrationFixture(count) {
  const data = kanataSqliteFixture()
  if (count !== 105) {
    // The active 55-message rehearsal also proves positive knowledge reads,
    // not just empty or denied context branches. All records are synthetic.
    const conversation = data.conversations[0]
    const worldId = conversation.worldId
    const speaker = data.instances.find(row => row.worldId === worldId && conversation.participantIds.includes(row.id))
    const otherWorld = data.worlds.find(row => row.id !== worldId)
    const lore = { scope: 'world', keys: ['原生完整上下文专项来源'], priority: 20,
      activationRule: 'keyword', visibility: 'public', sourceTag: 'synthetic', revision: 1, enabled: true, knownBy: [] }
    data.lorebookEntries.push({ ...lore, id: 'p7-context-lore', worldId, ownerId: worldId, content: '原生验收许可设定' },
      { ...lore, id: 'p7-context-other-lore', worldId: otherWorld.id, ownerId: otherWorld.id, content: '原生验收禁止跨世界设定' })
    data.memories.push({ id: 'p7-context-memory', worldId, ownerType: 'character', ownerId: speaker.id,
      layer: 'L3', key: '原生完整上下文专项来源', content: '原生验收许可记忆', sourceRefs: [],
      status: 'active', revision: 1, visibility: 'private', knownBy: [speaker.id],
      conversationId: conversation.id, sourceEventIds: [], lifeSources: [{
        grantId: 'grant-one', revision: 2, moduleId: 'todo', instanceId: speaker.id, fingerprint: 'b'.repeat(64),
      }] })
    data.events.push({ id: 'p7-context-event', worldId, participantIds: [speaker.id], sourceRefs: [],
      causedByEventIds: [], status: 'committed', visibility: 'public', summary: '原生验收许可事件',
      effectiveAt: 1001, recordedAt: 1001, revision: 1, kind: 'note', causality: 'explicit', lifeSources: [] })
    return validateKanataData(data)
  }
  // Unlike the original sample, this exercises optional relationships,
  // memory provenance, event replacement and dependent social tasks.
  const memory = data.memories[0], event = data.events[0], worldId = memory.worldId
  const relation = data.relationships.find(row => row.worldId === worldId)
  relation.sourceEventIds.push(event.id)
  data.memories.push({ ...memory, id: 'migration-memory-linked', key: 'migration-linked',
    sharedFromId: memory.id, conflictWith: [memory.id] })
  data.events.push({ ...event, id: 'migration-event-replacement', replacesEventId: event.id,
    effectiveAt: event.effectiveAt + 1, recordedAt: event.recordedAt + 1 })
  const group = data.conversations.find(row => row.worldId === worldId && row.type === 'group')
  const participants = group.participantIds.filter(id => data.instances.some(row => row.id === id)).slice(0, 2)
  const common = { worldId, kind: 'world', sourceRefs: [], sourceRevision: 1, attempt: 1,
    notBefore: 1000, leaseUntil: 0, resultEventIds: [], resultMemoryIds: [] }
  data.tasks.push({ ...common, id: 'migration-window', idempotencyKey: 'migration-window', state: 'succeeded',
    simulationWindow: { start: 1000, end: 2000, skippedMs: 0, timeZone: 'Asia/Shanghai' } },
  { ...common, id: 'migration-social', idempotencyKey: 'migration-social', state: 'pending', conversationId: group.id,
    social: { windowTaskId: 'migration-window', date: '2026-12-24', participantIds: participants,
      location: 'synthetic test', effectiveAt: 2000 } })
  return validateKanataData(data)
}
async function writeFixture(count, suffix = '', options = {}) {
const { legacy } = await encryptedFixture(migrationFixture(count), count, password, options)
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
  if(suffix==='-52-large'){
    if(archivePages.length!==2||expectedArchives!==50||data.messages.length!==2
        ||archivePages.some(page=>Buffer.byteLength(page.wire)>2*1024*1024))
      throw Error('P7_LARGE_QUERY_FIXTURE_BOUND')
    const projectedRows=archivePages.flatMap(page=>JSON.parse(decryptPassphraseAes(page.wire,password)).messages)
      .map(row=>({id:row.id,content:row.content}))
    if(Buffer.byteLength(JSON.stringify({ok:true,value:projectedRows}))<=2*1024*1024)
      throw Error('P7_LARGE_QUERY_FIXTURE_NOT_OVERSIZED')
  }
  if(suffix==='-3-large-write'){
    if(archivePages.length!==1||expectedArchives!==1||data.messages.length!==2
        ||Buffer.byteLength(archivePages[0].wire)>2*1024*1024)throw Error('P7_LARGE_WRITE_FIXTURE_BOUND')
    const archived=JSON.parse(decryptPassphraseAes(archivePages[0].wire,password)).messages[0]
    const command=kanataMigrationMessageCommands(archived,true).find(c=>c.table==='messages')
    const request=JSON.stringify({op:'execute',id:hash(command.sql),args:command.values})
    if(Buffer.byteLength(request)<=2*1024*1024)throw Error('P7_LARGE_WRITE_FIXTURE_NOT_OVERSIZED')
  }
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
    rotationVaultRecords: encryptPassphraseAes(JSON.stringify([{id: 'rotation-fixture-only', appName: 'test', account: 'test-account-only', password: 'not-a-real-secret', category: 'test-only', favorite: false, extraFields: []}]), password),
    rotationVaultCategories: encryptPassphraseAes(JSON.stringify(['test-only', '未分类']), password),
    wrongDescriptor: encryptPassphraseAes(JSON.stringify(wrongDescriptor), password),
    duplicateDescriptor: encryptPassphraseAes(JSON.stringify(duplicateDescriptor), password),
  }) + '\n', 'utf8')
 } finally {
  await legacy.release()
}
}
await writeFixture(55)
await writeFixture(105, '-105')
await writeFixture(52, '-52-large', {pageSize:25,contentFor:()=> 'x'.repeat(44000)})
await writeFixture(3, '-3-large-write', {pageSize:1,contentFor:()=> 'synthetic-large-extension',extensionFor:()=> '\\"'.repeat(350000)})

// The signed fixture separately checks the same canonical application catalog.
const m5 = await m5Catalog()
const catalog = buildP7MigrationCatalog()
for (const [mode, statements] of [['query', m5.queries], ['write', m5.writes]]) {
  for (const sql of statements) {
    if (catalog.entries[hash(sql)]?.mode !== mode) throw Error('P7_MIGRATION_CATALOG_UNDECLARED_STATEMENT: ' + sql)
  }
}
await writeFile(join(output,'kanata-p7-legacy-migration-catalog.json'),JSON.stringify(catalog)+'\n')
const bundle = await build({ entryPoints: ['docs/qa/kanata-continuous/p7/ordinary-legacy-migration-device.mjs'],
  bundle: true, platform: 'browser', format: 'iife', write: false, target: 'chrome100' })
await writeFile(join(output, 'kanata-p7-legacy-migration-device.js'), bundle.outputFiles[0].contents)

await verifyP7MigrationCatalog(output)

const replyContext = await build({
  entryPoints: ['docs/qa/kanata-continuous/p7/ordinary-native-reply-context-device.mjs'],
  bundle: true, platform: 'browser', format: 'iife', write: false, target: 'chrome100',
})
await writeFile(join(output, 'kanata-p7-native-reply-context-device.js'), replyContext.outputFiles[0].contents)
