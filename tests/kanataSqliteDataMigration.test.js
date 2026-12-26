import assert from 'node:assert/strict'
import test from 'node:test'
import { DatabaseSync } from 'node:sqlite'
import { sha256Text } from '../src/shared/crypto/sha256Text.js'
import { createArchiveIndex, validateArchivePage } from '../src/features/chat/storage/messageArchiveCore.js'
import { validateKanataData } from '../src/features/chat/domain/kanataValidation.js'
import { migrateKanataSchema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { createKanataNativeMigrationSource } from '../src/features/chat/storage/sqlite/kanataNativeMigrationSource.js'
import { createKanataDataMigrator, createKanataSessionDataMigrator } from '../src/features/chat/storage/sqlite/kanataDataMigrator.js'
import { KANATA_MIGRATION_TABLES } from '../src/features/chat/storage/sqlite/kanataDataMigrationRows.js'
import { kanataSqliteFixture } from './helpers/kanataSqliteFixture.js'

function targetHarness(t, batchEnabled = false) {
  const db = new DatabaseSync(':memory:')
  db.exec('PRAGMA foreign_keys=ON; PRAGMA busy_timeout=50')
  const control = { failMessageAt: 0, messageInserts: 0, failFinalVerification: false, batchCalls: 0 }
  const operation = {
    async transaction(action) {
      db.exec('BEGIN IMMEDIATE')
      const tx = {
        query: async (sql, parameters = []) => {
          if (control.failFinalVerification && sql.includes('FROM data_migrations ORDER BY collection')) {
            control.failFinalVerification = false
            throw new Error('synthetic final verification interruption')
          }
          return db.prepare(sql).all(...parameters)
        },
        execute: async (sql, parameters = []) => {
          if (sql.startsWith('INSERT INTO messages(')) {
            control.messageInserts++
            if (control.failMessageAt && control.messageInserts === control.failMessageAt) {
              control.failMessageAt = 0
              throw new Error('synthetic batch interruption')
            }
          }
          return { affectedRows: Number(db.prepare(sql).run(...parameters).changes) }
        },
      }
      if (batchEnabled) tx.executeBatch = async commands => {
        control.batchCalls++
        for (const { sql, parameters } of commands) {
          if ((await tx.execute(sql, parameters)).affectedRows !== 1) throw new Error('unexpected affected rows')
        }
        return { applied: commands.length }
      }
      try {
        const result = await action(tx)
        db.exec('COMMIT')
        return result
      } catch (error) {
        db.exec('ROLLBACK')
        throw error
      }
    },
  }
  t.after(() => db.close())
  return { db, operation, control }
}

function syntheticSource(options = {}) {
  const base = kanataSqliteFixture()
  const worldId = base.worlds[0].id
  const conversationId = base.conversations[0].id
  const archiveMessages = [1, 2, 3].map(index => ({
    ...base.messages[0],
    id: 'archive-message-' + index,
    createdAt: 100 + index,
    revision: 1,
    content: '合成历史消息-' + index,
    turnId: 'archive-turn-' + index,
    batchId: 'archive-batch-' + index,
  }))
  const archiveCiphertext = 'synthetic-archive-ciphertext'
  const descriptor = {
    version: 1,
    key: sha256Text(archiveCiphertext),
    worldId,
    conversationId,
    bytes: archiveCiphertext.length,
    index: createArchiveIndex(archiveMessages),
    messages: archiveMessages.map(({ id, revision, createdAt }) => ({ id, revision, createdAt })),
  }
  const page = { type: 'kanata-message-page', version: 1, worldId, conversationId, messages: archiveMessages }
  base.version = 2
  base.messageArchives = [descriptor]
  base.worlds[0].m5SyntheticExtension = { nested: ['preserve-world-extension'] }
  base.messages[0].m5SyntheticExtension = 'preserve-active-message-extension'
  base.memories[0].m5SyntheticExtension = { preserve: true }
  const data = validateKanataData(base)
  const before = JSON.stringify(data)
  let primaryFingerprint = sha256Text('synthetic-primary-ciphertext')
  const calls = { read: 0, inspect: 0, archive: 0, password: [] }
  const source = {
    async read(password) {
      calls.read++
      calls.password.push(password)
      return {
        status: options.status ?? 'ready',
        data,
        fingerprint: primaryFingerprint,
        recovered: options.recovered ?? false,
        hasPendingSave: false,
        saveError: '',
      }
    },
    async inspectArchives(descriptors) {
      calls.inspect++
      assert.equal(descriptors.length, 1)
      assert.equal(descriptors[0].key, descriptor.key)
    },
    async readArchive(actual, password, assertCurrent) {
      calls.archive++
      assert.equal(sha256Text(archiveCiphertext), actual.key)
      assert.equal(archiveCiphertext.length, actual.bytes)
      assert.equal(actual.key, descriptor.key)
      assert.equal(password, 'synthetic-only-password')
      assertCurrent()
      return validateArchivePage(page, actual)
    },
  }
  return {
    data, descriptor, archiveMessages, before, calls, source,
    changeFingerprint(value) { primaryFingerprint = sha256Text(value) },
  }
}

async function migrateSchema(operation) {
  await migrateKanataSchema(operation)
}

const count = (db, table) => Number(db.prepare('SELECT count(*) AS count FROM ' + table).get().count)
const code = expected => error => error?.code === expected

test('M5-01 synthetic archive migration is read-only at source, batched, journaled, and fully verified', async t => {
  const target = targetHarness(t)
  await migrateSchema(target.operation)
  const fixture = syntheticSource()
  const migrator = createKanataDataMigrator({
    operation: target.operation, source: fixture.source, syntheticOnly: true, batchSize: 2,
  })

  const result = await migrator.migrate('synthetic-only-password')
  assert.equal(result.status, 'complete')
  assert.equal(result.verifiedTableCount, KANATA_MIGRATION_TABLES.length)
  assert.equal(result.counts.worlds, fixture.data.worlds.length)
  assert.equal(result.counts.messages, fixture.data.messages.length + fixture.archiveMessages.length)
  assert.equal(result.counts.archived_message_marks, fixture.archiveMessages.length)
  assert.equal(result.counts.message_life_sources, 1 + fixture.archiveMessages.length)
  assert.equal(count(target.db, 'data_migrations'), result.collections + 1)
  assert.equal(count(target.db, 'messages'), 5)
  assert.equal(count(target.db, 'archived_message_marks'), 3)
  assert.equal(count(target.db, 'message_life_sources'), 4)
  assert.deepEqual(target.db.prepare('PRAGMA foreign_key_check').all(), [])
  assert.equal(target.db.prepare('PRAGMA integrity_check').get().integrity_check, 'ok')

  const worldExtra = JSON.parse(target.db.prepare('SELECT extensions_json FROM worlds WHERE id=?').get(fixture.data.worlds[0].id).extensions_json)
  const messageExtra = JSON.parse(target.db.prepare("SELECT extensions_json FROM messages WHERE id='message-one'").get().extensions_json)
  const memoryExtra = JSON.parse(target.db.prepare("SELECT extensions_json FROM memories WHERE id='memory-one'").get().extensions_json)
  assert.deepEqual(worldExtra.m5SyntheticExtension, { nested: ['preserve-world-extension'] })
  assert.equal(messageExtra.m5SyntheticExtension, 'preserve-active-message-extension')
  assert.deepEqual(memoryExtra.m5SyntheticExtension, { preserve: true })
  assert.equal(target.db.prepare("SELECT count(*) AS count FROM archived_message_marks WHERE message_id LIKE 'archive-message-%'").get().count, 3)

  const journal = target.db.prepare('SELECT state FROM data_migrations').all()
  assert.ok(journal.every(row => row.state === 'complete'))
  const archiveJournal = target.db.prepare("SELECT extensions_json FROM data_migrations WHERE collection='messages.archive'").get()
  assert.deepEqual(JSON.parse(archiveJournal.extensions_json).targetTables,
    ['messages','message_life_sources','archived_message_marks','entity_ids'])
  const manifest = target.db.prepare("SELECT extensions_json FROM data_migrations WHERE collection='__manifest__'").get()
  assert.ok(JSON.parse(manifest.extensions_json).targetTables.includes('event_array_order'))
  assert.equal(JSON.stringify(fixture.data), fixture.before)
  assert.equal(fixture.calls.read, 1)
  assert.equal(fixture.calls.inspect, 1)
  assert.equal(fixture.calls.archive, 1, 'three archive rows are imported in two bounded batches from one decrypted page')
  assert.deepEqual(fixture.calls.password, ['synthetic-only-password'])

  const beforeCounts = KANATA_MIGRATION_TABLES.map(table => count(target.db, table))
  const again = await migrator.migrate('synthetic-only-password')
  assert.equal(again.status, 'already-complete')
  assert.deepEqual(KANATA_MIGRATION_TABLES.map(table => count(target.db, table)), beforeCounts)
  assert.equal(fixture.calls.archive, 1, 'completed archive pages are not decrypted again')
  assert.equal(JSON.stringify(fixture.data), fixture.before)
})

test('M5-02 failed native-style batch rolls back every row and resumes from the last committed cursor', async t => {
  const target = targetHarness(t, true)
  await migrateSchema(target.operation)
  const fixture = syntheticSource()
  const migrator = createKanataDataMigrator({
    operation: target.operation, source: fixture.source, syntheticOnly: true, batchSize: 2,
  })
  target.control.failMessageAt = 2
  await assert.rejects(migrator.migrate('synthetic-only-password'), error => error.message === 'synthetic batch interruption')
  assert.ok(target.control.batchCalls > 0)
  assert.equal(count(target.db, 'messages'), 0)
  assert.equal(count(target.db, 'archived_message_marks'), 0)
  assert.equal(count(target.db, 'message_life_sources'), 0)
  const failed = target.db.prepare("SELECT cursor_json,imported_count,state FROM data_migrations WHERE collection='messages.archive'").get()
  assert.equal(failed.state, 'failed')
  assert.equal(failed.imported_count, 0)
  assert.deepEqual(JSON.parse(failed.cursor_json), { archiveIndex: 0, messageOffset: 0 })

  fixture.changeFingerprint('changed-primary-ciphertext')
  await assert.rejects(migrator.migrate('synthetic-only-password'), code('KANATA_MIGRATION_SOURCE_CHANGED'))
  assert.equal(count(target.db, 'messages'), 0)

  fixture.changeFingerprint('synthetic-primary-ciphertext')
  const resumed = await migrator.migrate('synthetic-only-password')
  assert.equal(resumed.status, 'complete')
  assert.equal(count(target.db, 'messages'), 5)
  assert.equal(count(target.db, 'archived_message_marks'), 3)
  assert.ok(target.db.prepare('SELECT state FROM data_migrations').all().every(row => row.state === 'complete'))
  assert.equal(JSON.stringify(fixture.data), fixture.before)
})

test('M5 resumes incomplete final verification before reporting an already-complete import', async t => {
  const target = targetHarness(t)
  await migrateSchema(target.operation)
  const { source } = syntheticSource()
  const migrator = createKanataDataMigrator({ operation: target.operation, source, syntheticOnly: true, batchSize: 2 })
  target.control.failFinalVerification = true
  await assert.rejects(migrator.migrate('synthetic-only-password'), /synthetic final verification interruption/)
  assert.equal(count(target.db, 'messages'), 5)
  assert.equal(target.db.prepare("SELECT state FROM data_migrations WHERE collection='__manifest__'").get().state, 'failed')
  assert.equal((await migrator.migrate('synthetic-only-password')).status, 'complete')
  assert.equal((await migrator.migrate('synthetic-only-password')).status, 'already-complete')
  assert.equal(count(target.db, 'messages'), 5)
})

test('M5-03a pending or failed encrypted source snapshots are rejected before target journal creation', async t => {
  const target = targetHarness(t)
  await migrateSchema(target.operation)
  const fixture = syntheticSource()
  for (const flags of [{ hasPendingSave: true, saveError: '' }, { hasPendingSave: false, saveError: 'KANATA_SAVE_FAILED' }]) {
    const source = {
      async read() {
        return {
          status: 'ready', data: fixture.data, fingerprint: sha256Text('pending-source'),
          recovered: false, ...flags,
        }
      },
    }
    const migrator = createKanataDataMigrator({
      operation: target.operation, source, syntheticOnly: true,
    })
    await assert.rejects(migrator.migrate('synthetic-only-password'), code('KANATA_MIGRATION_SOURCE_PENDING_SAVE'))
    assert.equal(count(target.db, 'data_migrations'), 0)
  }
})

test('M5-03 recovered/missing sources and non-empty targets fail closed before import', async t => {
  const recoveredTarget = targetHarness(t)
  await migrateSchema(recoveredTarget.operation)
  const recovered = syntheticSource({ status: 'recovered', recovered: true })
  const recoveredMigrator = createKanataDataMigrator({
    operation: recoveredTarget.operation, source: recovered.source, syntheticOnly: true,
  })
  await assert.rejects(recoveredMigrator.migrate('synthetic-only-password'), code('KANATA_MIGRATION_SOURCE_RECOVERY_REQUIRED'))
  assert.equal(count(recoveredTarget.db, 'data_migrations'), 0)

  const missingTarget = targetHarness(t)
  await migrateSchema(missingTarget.operation)
  const missing = syntheticSource({ status: 'missing', recovered: false })
  const missingMigrator = createKanataDataMigrator({
    operation: missingTarget.operation, source: missing.source, syntheticOnly: true,
  })
  await assert.rejects(missingMigrator.migrate('synthetic-only-password'), code('KANATA_MIGRATION_SOURCE_MISSING'))
  assert.equal(count(missingTarget.db, 'data_migrations'), 0)

  const occupiedTarget = targetHarness(t)
  await migrateSchema(occupiedTarget.operation)
  await occupiedTarget.operation.transaction(tx => tx.execute(
    "INSERT INTO dataset_metadata(singleton,user_id,data_version,extensions_json) VALUES(1,'occupied-synthetic-user',1,'{}')",
  ))
  const emptySource = syntheticSource()
  const occupiedMigrator = createKanataDataMigrator({
    operation: occupiedTarget.operation, source: emptySource.source, syntheticOnly: true,
  })
  await assert.rejects(occupiedMigrator.migrate('synthetic-only-password'), code('KANATA_MIGRATION_TARGET_NOT_EMPTY'))
  assert.equal(count(occupiedTarget.db, 'data_migrations'), 0)
})

test('M5-03b wrong SQLite application identity is rejected before journal creation', async t => {
  const target = targetHarness(t)
  await migrateSchema(target.operation)
  await target.operation.transaction(tx => tx.execute('PRAGMA application_id=1'))
  const fixture = syntheticSource()
  const migrator = createKanataDataMigrator({ operation: target.operation, source: fixture.source, syntheticOnly: true })
  await assert.rejects(migrator.migrate('synthetic-only-password'), code('KANATA_MIGRATION_WRONG_DATABASE'))
  assert.equal(count(target.db, 'data_migrations'), 0)
})

test('M5-04 archive page verification failure stops before importing that page', async t => {
  const target = targetHarness(t)
  await migrateSchema(target.operation)
  const fixture = syntheticSource()
  fixture.source.readArchive = async () => {
    const tampered = [...fixture.archiveMessages]
    tampered[0] = { ...tampered[0], content: 'tampered-after-index' }
    return tampered
  }
  const migrator = createKanataDataMigrator({
    operation: target.operation, source: fixture.source, syntheticOnly: true, batchSize: 2,
  })
  await assert.rejects(migrator.migrate('synthetic-only-password'))
  assert.equal(count(target.db, 'messages'), 0)
  assert.equal(count(target.db, 'archived_message_marks'), 0)
  const failed = target.db.prepare("SELECT state,imported_count FROM data_migrations WHERE collection='messages.archive'").get()
  assert.equal(failed.state, 'failed')
  assert.equal(failed.imported_count, 0)
  assert.equal(JSON.stringify(fixture.data), fixture.before)
})

test('session migration reuses M5 journal without passing a password, and revocation cannot mutate the failed journal', async t => {
  const target = targetHarness(t, true)
  await migrateSchema(target.operation)
  const fixture = syntheticSource()
  let active = true
  let revokeOnArchive = true
  let pages = 0
  const current = () => {
    if (!active) throw Object.assign(new Error('revoked'), { code: 'KANATA_MIGRATION_SESSION_REVOKED' })
  }
  const source = {
    async read(...args) {
      assert.equal(args.length, 0)
      return fixture.source.read('synthetic-only-password')
    },
    async inspectArchives(...args) {
      assert.equal(args.length, 2)
      current()
      await fixture.source.inspectArchives(args[0])
    },
    async readArchive(...args) {
      assert.equal(args.length, 2)
      pages++
      if (revokeOnArchive) {
        active = false
        current()
      }
      return fixture.source.readArchive(args[0], 'synthetic-only-password', args[1])
    },
  }
  const options = { operation: target.operation, source, syntheticOnly: true, batchSize: 2, assertCurrent: current }
  assert.throws(() => createKanataSessionDataMigrator({ ...options, assertCurrent: undefined }), code('KANATA_MIGRATION_SESSION_REQUIRED'))
  assert.throws(() => createKanataSessionDataMigrator({ ...options, syntheticOnly: false }), code('KANATA_MIGRATION_SYNTHETIC_ONLY'))
  const importer = createKanataSessionDataMigrator(options)
  await assert.rejects(importer.migrate(), code('KANATA_MIGRATION_SESSION_REVOKED'))
  const row = target.db.prepare("SELECT state,imported_count,extensions_json FROM data_migrations WHERE collection='messages.archive'").get()
  assert.equal(row.state, 'pending')
  assert.equal(row.imported_count, 0)
  assert.equal(JSON.parse(row.extensions_json).lastFailureCode, undefined)
  assert.equal(count(target.db, 'messages'), 0)
  assert.equal(pages, 1)
  active = true
  revokeOnArchive = false
  const result = await importer.migrate()
  assert.equal(result.status, 'complete')
  assert.equal(count(target.db, 'messages'), 5)
  assert.equal(result.counts.archived_message_marks, 3)
  assert.equal((await importer.migrate()).status, 'already-complete')
  assert.equal(pages, 2)
  assert.equal(JSON.stringify(fixture.data), fixture.before)
})

test('native source session receipts feed the same M5 domain importer and final pinned verification', async t => {
  const target = targetHarness(t, true)
  await migrateSchema(target.operation)
  const fixture = syntheticSource()
  const primaryFingerprint = sha256Text('fixture-native-primary')
  let verifyCount = 0, failFinal = true, wrongPage = false
  const nativeSession = {
    async readHeader(...args) {
      assert.equal(args.length, 0)
      return { primaryFingerprint, dataset: fixture.data.userId, version: fixture.data.version,
        archiveCount: 1, json: JSON.stringify(fixture.data) }
    },
    async readArchive(...args) {
      assert.deepEqual(args, [fixture.descriptor.key])
      return { primaryFingerprint: wrongPage ? sha256Text('other-primary') : primaryFingerprint,
        key: args[0], json: JSON.stringify({ type: 'kanata-message-page', version: 1,
          worldId: fixture.descriptor.worldId, conversationId: fixture.descriptor.conversationId,
          messages: fixture.archiveMessages }) }
    },
    async verifyAll(...args) {
      assert.equal(args.length, 0)
      verifyCount++
      return { primaryFingerprint: failFinal && verifyCount === 3 ? sha256Text('changed-source') : primaryFingerprint, archiveCount: 1 }
    },
  }
  const current = () => {}
  const source = createKanataNativeMigrationSource({ nativeSession, syntheticOnly: true, assertCurrent: current })
  const migrator = createKanataSessionDataMigrator({ operation: target.operation, source,
    syntheticOnly: true, batchSize: 2, assertCurrent: current })
  await assert.rejects(migrator.migrate(), code('KANATA_MIGRATION_SOURCE_CHANGED'))
  assert.equal(count(target.db, 'messages'), 5)
  assert.equal(target.db.prepare("SELECT state FROM data_migrations WHERE collection='__manifest__'").get().state, 'failed')
  failFinal = false
  assert.equal((await migrator.migrate()).status, 'complete')
  assert.equal((await migrator.migrate()).status, 'already-complete')
  assert.equal(count(target.db, 'messages'), 5)
  assert.equal(count(target.db, 'archived_message_marks'), 3)
  assert.equal(JSON.stringify(fixture.data), fixture.before)
  wrongPage = true
  await assert.rejects(source.readArchive(fixture.descriptor, current), code('KANATA_MIGRATION_SOURCE_CHANGED'))
  await assert.rejects(source.readArchive({ ...fixture.descriptor, bytes: fixture.descriptor.bytes + 1 }, current), code('KANATA_MIGRATION_SOURCE_CHANGED'))
})

test('app-owned detached migration code uses only fixed catalog IDs and seals exact source once',async()=>{
  const {runKanataAppLegacyMigrationDriver}=await import('../src/features/chat/storage/sqlite/kanataAppLegacyMigrationDriver.js')
  const {buildP7MigrationCatalog}=await import('../scripts/build-kanata-p7-migration-catalog.mjs')
  const catalog=buildP7MigrationCatalog()
  for(const mode of ['success','large-query','large-write','source-revised','batch-refused']){
    const db=new DatabaseSync(':memory:');db.exec('PRAGMA foreign_keys=ON')
    try{
      let fixture=syntheticSource()
      let pages=[{descriptor:fixture.descriptor,rows:fixture.archiveMessages}]
      if(mode==='large-query'||mode==='large-write'){
        const {encryptPassphraseAes}=await import('../src/shared/crypto/passphraseAes.js')
        const data=kanataSqliteFixture(),worldId=data.worlds[0].id,conversationId=data.conversations[0].id
        data.version=2
        pages=[]
        for(let p=0;p<(mode==='large-query'?2:1);p++){
          const rows=Array.from({length:mode==='large-query'?25:1},(_,i)=>({
            ...data.messages[0],id:'large-archive-'+p+'-'+i,createdAt:100+p*25+i,revision:1,
            content:mode==='large-query'?'x'.repeat(44000):'synthetic-large-extension',
            ...(mode==='large-write'?{unknownExtension:'\\"'.repeat(350000)}:{}),turnId:'large-turn-'+p+'-'+i,batchId:'large-batch-'+p+'-'+i,
          }))
          const plaintext=JSON.stringify({type:'kanata-message-page',version:1,worldId,conversationId,messages:rows})
          const wire=encryptPassphraseAes(plaintext,'synthetic-only-password')
          assert.ok(Buffer.byteLength(wire)<2*1024*1024)
          const descriptor={version:1,key:sha256Text(wire),bytes:wire.length,worldId,conversationId,index:createArchiveIndex(rows),
            messages:rows.map(({id,revision,createdAt})=>({id,revision,createdAt}))}
          validateArchivePage(JSON.parse(plaintext),descriptor)
          pages.push({descriptor,rows})
        }
        data.messageArchives=pages.map(p=>p.descriptor)
        const validated=validateKanataData(data)
        fixture={data:validated,before:JSON.stringify(validated)}
      }
      const primaryFingerprint=sha256Text('app-native-source-'+mode)
      const original=fixture.before
      let verified=0,inserted=0,finished=0,failed=0,active=false,frame=null,queryRows=null,queryOffset=0,framedReads=0,framedWrites=0,argumentFrame=null
      const ticket='00000000-0000-4000-8000-000000000001',queryTicket='00000000-0000-4000-8000-000000000002',argumentTicket='00000000-0000-4000-8000-000000000003'
      const open=(json,meta)=>{assert.equal(frame,null);const bytes=Buffer.from(json);frame={bytes,offset:0};return {...meta,ticket,bytes:bytes.length,sha256:sha256Text(json)}}
      const operations=[]
      const invoke=input=>{
        const message=JSON.parse(input),{op}=message
        operations.push(op)
        const ok=value=>JSON.stringify({ok:true,value})
        switch(op){
          case 'current':return ok(null)
          case 'header-open':return ok(open(JSON.stringify(fixture.data),{primaryFingerprint,dataset:fixture.data.userId,version:fixture.data.version,archiveCount:pages.length}))
          case 'archive-open':{
            const page=pages.find(p=>p.descriptor.key===message.key);assert.ok(page)
            return ok(open(JSON.stringify({type:'kanata-message-page',version:1,worldId:page.descriptor.worldId,conversationId:page.descriptor.conversationId,messages:page.rows}),{primaryFingerprint,key:message.key}))
          }
          case 'source-chunk':{
            assert.equal(message.ticket,ticket);assert.equal(message.offset,frame.offset);assert.ok(message.length>0&&message.length<=65536)
            const result={ticket,offset:frame.offset,data:frame.bytes.subarray(frame.offset,frame.offset+message.length).toString('base64')}
            frame.offset+=message.length;return ok(result)
          }
          case 'source-finish':
            assert.equal(message.ticket,ticket);assert.equal(frame.offset,frame.bytes.length);queryOffset+=frame.queryCount??0;frame=null;return ok(null)
          case 'source-cancel':assert.equal(message.ticket,ticket);frame=null;return ok(null)
          case 'execute-open':{
            assert.equal(mode,'large-write');assert.equal(active,true);assert.equal(argumentFrame,null)
            const entry=catalog.entries[message.id];assert.equal(entry.mode,'write')
            assert.ok(message.bytes>2*1024*1024&&message.bytes<=4*1024*1024)
            argumentFrame={entry,bytes:Buffer.alloc(message.bytes),offset:0,sha256:message.sha256}
            framedWrites++;return ok({ticket:argumentTicket})
          }
          case 'execute-chunk':{
            assert.equal(message.ticket,argumentTicket);assert.equal(message.offset,argumentFrame.offset)
            const data=Buffer.from(message.data,'base64');assert.equal(data.length,message.length);assert.ok(data.length<=65536)
            data.copy(argumentFrame.bytes,argumentFrame.offset);argumentFrame.offset+=data.length
            return ok({ticket:argumentTicket,offset:argumentFrame.offset})
          }
          case 'execute-finish':{
            assert.equal(message.ticket,argumentTicket);assert.equal(argumentFrame.offset,argumentFrame.bytes.length)
            const json=argumentFrame.bytes.toString('utf8');assert.equal(sha256Text(json),argumentFrame.sha256)
            const args=JSON.parse(json),entry=argumentFrame.entry
            assert.equal(args.length,entry.arity);argumentFrame.bytes.fill(0);argumentFrame=null
            return ok({affectedRows:Number(db.prepare(entry.sql).run(...args).changes)})
          }
          case 'execute-cancel':argumentFrame?.bytes.fill(0);argumentFrame=null;return ok(null)
          case 'query-next':{
            assert.equal(message.ticket,queryTicket);assert.equal(message.offset,queryOffset)
            const rows=queryRows.slice(queryOffset,queryOffset+10)
            const receipt=open(JSON.stringify(rows),{queryTicket,offset:queryOffset,count:rows.length})
            frame.queryCount=rows.length;return ok(receipt)
          }
          case 'query-finish':
            assert.equal(message.ticket,queryTicket);assert.equal(queryOffset,queryRows.length)
            queryRows=null;queryOffset=0;return ok(null)
          case 'query-cancel':queryRows=null;queryOffset=0;frame=null;return ok(null)
          case 'verify-source':return ok({primaryFingerprint:mode==='source-revised'&&++verified>=3?sha256Text('revised'):primaryFingerprint,archiveCount:pages.length})
          case 'begin':assert.equal(active,false);db.exec('BEGIN IMMEDIATE');active=true;return ok(null)
          case 'commit':assert.equal(active,true);db.exec('COMMIT');active=false;return ok(null)
          case 'rollback':if(active){db.exec('ROLLBACK');active=false}return ok(null)
          case 'query':case 'execute':{
            assert.deepEqual(Object.keys(message).sort(),['args','id','op'])
            assert.equal(active,true)
            const entry=catalog.entries[message.id]
            assert.ok(entry);assert.equal(entry.arity,message.args.length)
            if(op==='query'){
              assert.equal(entry.mode,'query');const rows=db.prepare(entry.sql).all(...message.args)
              const encoded=ok(rows)
              if(Buffer.byteLength(encoded)<=2*1024*1024)return encoded
              assert.ok(['large-query','large-write'].includes(mode));assert.equal(queryRows,null);assert.equal(queryOffset,0)
              queryRows=rows;framedReads++;return ok({framed:true,ticket:queryTicket,count:rows.length})
            }
            if(entry.mode==='ddl'){db.exec(entry.sql);return ok({affectedRows:0})}
            assert.equal(entry.mode,'write')
            if(mode==='batch-refused'&&entry.sql.startsWith('INSERT INTO messages(')&&++inserted===2)return JSON.stringify({ok:false,code:'P7_SYNTHETIC_BATCH_REFUSED'})
            return ok({affectedRows:Number(db.prepare(entry.sql).run(...message.args).changes)})
          }
          case 'finish':
            finished++
            assert.deepEqual(Object.keys(message).sort(),['counts','op','sourceFingerprint','verifiedTableCount'])
            assert.equal(message.counts.messages,mode==='large-query'?52:mode==='large-write'?3:5);assert.equal(message.counts.archived_message_marks,mode==='large-query'?50:mode==='large-write'?1:3)
            assert.equal(message.verifiedTableCount,KANATA_MIGRATION_TABLES.length);assert.equal(active,false)
            return ok(null)
          case 'fail':failed++;assert.match(message.code,/^[A-Z0-9_]+$/);return ok(null)
          default:assert.fail('unexpected driver operation '+op)
        }
      }
      const run=runKanataAppLegacyMigrationDriver(invoke)
      if(mode==='success'||mode==='large-query'||mode==='large-write'){
        assert.equal((await run).status,'complete');assert.equal(finished,1);assert.equal(failed,0)
        assert.equal(count(db,'messages'),mode==='large-query'?52:mode==='large-write'?3:5);assert.equal(count(db,'archived_message_marks'),mode==='large-query'?50:mode==='large-write'?1:3)
        if(mode==='large-query'||mode==='large-write')assert.ok(framedReads>0)
        if(mode==='large-write')assert.ok(framedWrites>0)
      }else{
        await assert.rejects(run);assert.equal(finished,0);assert.equal(failed,1);assert.equal(active,false)
        if(mode==='batch-refused'){assert.equal(count(db,'messages'),0);assert.ok(operations.includes('rollback'))}
      }
      assert.equal(frame,null);assert.equal(queryRows,null);assert.equal(argumentFrame,null);assert.equal(JSON.stringify(fixture.data),original)
      assert.ok(!operations.some(op=>['arm-test-interruption','write-count','publish','password','path'].includes(op)))
    }finally{db.close()}
  }
})
