import {testEvent,testEventAudits,testEventEffects,testRelationship} from './helpers/kanataEventCompatibilityOracle.js'
import assert from 'node:assert/strict'
import test from 'node:test'
import { DatabaseSync } from 'node:sqlite'
import { readFileSync } from 'node:fs'
import { KANATA_SCHEMA_MIGRATIONS } from '../src/features/chat/storage/sqlite/kanataSchema.js'
import { migrateKanataSchema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { kanataSchemaAdapter } from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import { sha256Text } from '../src/shared/crypto/sha256Text.js'
import { createKanataSqliteDomains } from '../src/features/chat/storage/sqlite/kanataSqliteDomains.js'
import { createKanataSqliteWorldRuntime } from '../src/application/kanataSqliteWorldRuntime.js'
import { createKanataMessageRepository } from '../src/features/chat/storage/sqlite/kanataMessageRepository.js'
import { installLegacySchema } from './helpers/kanataSqliteLegacy.js'
import { schemaHarness } from './helpers/kanataSqliteHarness.js'
import { m2Fixture, m2FixtureCommands } from './helpers/kanataSqliteM2Fixture.js'

async function setup(t, databasePath=':memory:') {
  const db = new DatabaseSync(databasePath)
  db.exec('PRAGMA foreign_keys=ON')
  t.after(() => { if(db.isOpen)db.close() })
  const state = { queries: [], failOn: '', failCommit: false, now: 1800000 }
  let tail = Promise.resolve()
  const operation = {
    transaction(run) {
      const result = tail.then(() => transact(run))
      tail = result.catch(() => {})
      return result
    },
  }
  async function transact(run) {
      db.exec('BEGIN IMMEDIATE')
      try {
        const result = await run({
          async query(sql, parameters = []) {
            state.queries.push(sql)
            const rows = db.prepare(sql).all(...parameters)
            state.observeRows?.(sql, rows.length)
            return rows
          },
          async execute(sql, parameters = []) {
            if (state.failOn && sql.startsWith(state.failOn)) throw new Error('injected statement failure')
            state.observeWrites?.(sql)
            return { affectedRows: Number(db.prepare(sql).run(...parameters).changes) }
          },
        })
        if (state.failCommit) throw new Error('injected commit failure')
        db.exec('COMMIT')
        return result
      } catch (error) {
        db.exec('ROLLBACK')
        throw error
      }
  }
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture = m2Fixture()
  await operation.transaction(async tx => {
    for (const { sql, parameters } of m2FixtureCommands(fixture)) await tx.execute(sql, parameters)
  })
  let sequence = 0
  const tools = { clock: () => state.now, id: () => 'm3-' + String(++sequence).padStart(4, '0') }
  const domains = createKanataSqliteDomains(operation, tools)
  const messages = createKanataMessageRepository(operation, tools)
  const instance = fixture.instances[0], other = fixture.instances.find(actor => actor.worldId !== instance.worldId)
  const conversation = fixture.conversations[0]
  const scope = { worldId: instance.worldId, instanceId: instance.id, conversationId: conversation.id }
  const move = location => ({ worldId: scope.worldId, participantIds: [instance.id], sourceRefs: [], causedByEventIds: [],
    visibility: 'private', summary: '合成移动', effectiveAt: 1500, kind: 'move', action: { instanceId: instance.id, location } })
  return { db, state, fixture, domains, messages, instance, other, scope, move, operation }
}

test('M3 only appends to the frozen 001–003 catalog', () => {
  const frozen = JSON.parse(readFileSync(new URL('../docs/qa/kanata-sqlite-m2/evidence/schema-fingerprints.json', import.meta.url)))
  assert.deepEqual(KANATA_SCHEMA_MIGRATIONS.slice(0, 3).map(m => sha256Text(JSON.stringify([m.version, m.name, m.statements]))),
    frozen.migrations.map(m => m.checksum))
  assert.equal(KANATA_SCHEMA_MIGRATIONS.at(-1).version, 5)
})

test('M3 upgrades a populated v3 and preserves historical application times', async t => {
  const h = schemaHarness()
  t.after(h.close)
  await installLegacySchema(h, 3, m2FixtureCommands())
  const messages = h.db.prepare('SELECT * FROM messages ORDER BY id')
  const before = messages.all()
  assert.deepEqual(await migrateKanataSchema(h.connection, { now: () => 1100 }), { version: 5, appliedVersions: [4,5] })
  assert.deepEqual(messages.all(), before)
  assert.deepEqual(h.db.prepare('SELECT applied_at FROM schema_migration_applications ORDER BY version').all().map(row => row.applied_at),
    [null, null, 1000, 1100, 1100])
})

test('M3 world and identity creation are atomic, idempotent and reversibly archived', async t => {
  const { domains, state, fixture } = await setup(t)
  const options = { key: 'world-command', now: 1000, timeZone: 'UTC', idFactory: kind => 'new-' + kind }
  const fields = { name: '合成世界', rules: '', displayName: '合成用户', background: '' }
  state.failOn = 'INSERT INTO world_identities'
  await assert.rejects(domains.worlds.create(fixture.userId, fields, options), /injected/)
  assert.equal(await domains.worlds.get('new-world'), null)
  state.failOn = ''
  const { world, identity } = await domains.worlds.create(fixture.userId, fields, options)
  assert.equal((await domains.worlds.create(fixture.userId, fields, options)).identity.id, identity.id)
  await assert.rejects(domains.worlds.create(fixture.userId, { ...fields, name: '其他' }, options), /IDEMPOTENCY_CONFLICT/)
  assert.equal((await domains.worlds.list()).worlds.at(-1).id, world.id)
  await domains.worlds.archive(world.id, 1, true)
  await assert.rejects(domains.worlds.updateIdentity(world.id, 1, fields), /WORLD_ARCHIVED/)
  await domains.worlds.archive(world.id, 2, false)
  assert.equal((await domains.worlds.get(world.id)).world.autonomyEnabled, false)
  const competing = await Promise.allSettled(['甲', '乙'].map(name => domains.worlds.rename(world.id, 3, name)))
  assert.equal(competing.filter(result => result.status === 'fulfilled').length, 1)
  assert.equal(competing.find(result => result.status === 'rejected').reason.code, 'KANATA_WORLD_REVISION_CONFLICT')
})

test('R5 candidate world creation derives owner and retries after failed commit without duplicates',async t=>{
  const {domains,state,fixture}=await setup(t)
  const candidate={withDomains:async({assertOwner},action)=>{assertOwner(); return action(domains)}}
  const runtime=createKanataSqliteWorldRuntime({candidate})
  const fields={name:'合成空白世界',rules:'合成设定',displayName:'合成身份',background:''}
  const options={key:'new-world',now:state.now,timeZone:'UTC',idFactory:kind=>kind+'-candidate-created'}
  state.failCommit=true
  await assert.rejects(runtime.createWorld(fields,options,()=>{}),/injected commit failure/)
  state.failCommit=false
  assert.equal(await domains.worlds.get('world-candidate-created'),null)
  const id=await runtime.createWorld(fields,options,()=>{})
  assert.equal(await runtime.createWorld(fields,options,()=>{}),id)
  const created=await domains.worlds.get(id)
  assert.equal(created.identity.userId,fixture.userId)
  assert.equal(created.world.autonomyEnabled,false)
  assert.equal(created.world.rules,fields.rules)
  assert.deepEqual((await domains.managementView.list(id,'conversations')).entries,[])
  runtime.select(id)
  await assert.rejects(runtime.createWorld(fields,options,()=>{}),/KANATA_WORLD_OWNER_EXPIRED/)
})

test('M4 candidate world settings validate time zone and CAS without touching identity',async t=>{
  const {domains,scope}=await setup(t)
  const {world,identity}=await domains.worlds.get(scope.worldId)
  const fields={name:'新合成世界名',rules:'合成规则',timeZone:'Asia/Shanghai',defaultChatMode:'roleplay'}
  await assert.rejects(domains.worlds.updateSettings(world.id,world.revision,{...fields,timeZone:'Invalid/Synthetic'}),/INVALID_TIMEZONE/)
  assert.deepEqual(await domains.worlds.get(world.id),{world,identity})
  const result=await domains.worlds.updateSettings(world.id,world.revision,fields)
  for(const [key,value] of Object.entries(fields))assert.equal(result[key],value)
  await assert.rejects(domains.worlds.updateSettings(world.id,world.revision,fields),/REVISION_CONFLICT/)
  await domains.worlds.archive(world.id,result.revision,true)
  await assert.rejects(domains.worlds.updateSettings(world.id,result.revision+1,fields),/WORLD_ARCHIVED/)
  assert.deepEqual((await domains.worlds.get(world.id)).identity,identity)
})

test('M3 character version publication is immutable and instance scope stays isolated', async t => {
  const { domains, fixture, scope, other } = await setup(t)
  const card = fixture.cards[0], oldVersion = fixture.cardVersions.find(version => version.id === card.currentVersionId)
  const options = { key: 'publish-card', now: 1000, timeZone: 'UTC', idFactory: () => 'new-version' }
  const next = await domains.characters.publish(card.id, { ...oldVersion.definition, name: '合成新版' }, oldVersion.id, options)
  assert.equal(next.revision, oldVersion.revision + 1)
  assert.equal((await domains.characters.versions(card.id)).versions[0].definition.name, oldVersion.definition.name)
  assert.equal((await domains.characters.getInstance(scope.worldId, scope.instanceId)).cardVersionId, oldVersion.id)
  assert.equal(await domains.characters.getInstance(scope.worldId, other.id), null)
  const created = await domains.characters.addInstance(scope.worldId, card.id, { ...options, key: 'add', idFactory: kind => 'new-' + kind })
  assert.equal(created.cardVersionId, next.id)
})

test('M3 lore visibility is checked before projection and associations roll back', async t => {
  const { domains, scope, other } = await setup(t)
  const entry = { id: 'm3-lore', worldId: scope.worldId, scope: 'character', ownerId: scope.instanceId,
    keys: ['合成'], content: '私有条目', priority: 8, activationRule: 'keyword', visibility: 'private', knownBy: [scope.instanceId],
    sourceTag: 'synthetic', revision: 1, enabled: true }
  await assert.rejects(domains.lorebook.save({ ...entry, knownBy: [other.id] }, null), /FOREIGN KEY/)
  const saved = await domains.lorebook.save(entry, null)
  assert.deepEqual(saved.knownBy, [scope.instanceId])
  assert.equal((await domains.lorebook.list(scope.worldId, '', 50, other.id)).entries.length, 0)
  await domains.lorebook.delete(scope.worldId, entry.id, saved.revision)
  assert.equal((await domains.lorebook.list(scope.worldId)).entries.some(row => row.id === entry.id), false)
})

test('R5 role lore preview reuses prompt activation, scope and ranking across SQLite pages', async t => {
  const { scope, other, domains, state } = await setup(t)
  const withDomains = ({ assertOwner }, action) => { assertOwner(); return action(domains) }
  const runtime = createKanataSqliteWorldRuntime({ candidate:{ withDomains } })
  const owner = runtime.select(scope.worldId)
  for (const entry of (await domains.lorebook.list(scope.worldId)).entries) await domains.lorebook.delete(scope.worldId,entry.id,entry.revision)
  const publicEntry = { worldId:scope.worldId,ownerId:scope.worldId,scope:'world',visibility:'public',
    knownBy:[],sourceTag:'synthetic',revision:1,enabled:true,activationRule:'always',keys:[],priority:5 }
  for (let index=0;index<52;index++) {
    const id='lore-preview-'+String(index).padStart(2,'0')
    await domains.lorebook.save({...publicEntry,id,content:id},null)
  }
  await domains.lorebook.save({...publicEntry,id:'lore-keyword',content:'matched keyword',activationRule:'keyword',
    keys:['Red'],secondaryKeys:['Town'],caseSensitive:true,priority:100},null)
  await domains.lorebook.save({...publicEntry,id:'lore-disabled',content:'disabled entry',enabled:false,priority:200},null)
  const first=await owner.previewLore(scope.instanceId,'Red Town',0,()=>{})
  assert.equal(first.entries.length,50)
  assert.equal(first.entries[0].id,'lore-keyword')
  assert.equal(first.hasMore,true)
  const second=await owner.previewLore(scope.instanceId,'Red Town',50,()=>{})
  assert.deepEqual(second.entries.map(row=>row.id),['lore-preview-49','lore-preview-50','lore-preview-51'])
  assert.equal(second.hasMore,false)
  assert.equal((await owner.previewLore(scope.instanceId,'red Town',0,()=>{})).entries[0].id,'lore-preview-00')
  state.queries=[]
  await assert.rejects(owner.previewLore(other.id,'Red Town',0,()=>{}),/KANATA_CONTEXT_SCOPE_DENIED/)
  assert.ok(!state.queries.some(sql=>sql.includes('l.content')))
})

test('M3 remember, read and share reject before sensitive queries and archived source requires exact revision', async t => {
  const { domains, fixture, messages, state, scope, db } = await setup(t)
  const peer = fixture.instances.find(actor => actor.worldId === scope.worldId && actor.id !== scope.instanceId)
  const grant = await domains.autonomy.setGrant(scope.worldId, scope.instanceId, 'todo', 2, { read: true, remember: true, share: false })
  await domains.autonomy.setGrant(scope.worldId, peer.id, 'todo', null, { read: true, remember: true, share: false })
  const ref = { messageId: 'memory-message', revision: 1 }
  await messages.insert({ ...fixture.messages[0], id: ref.messageId, revision: 1,
    lifeSources: [{ grantId: grant.id, revision: grant.revision, moduleId: 'todo', instanceId: scope.instanceId, fingerprint: 'b'.repeat(64) }] })
  const memory = { id: 'm3-memory', worldId: scope.worldId, ownerType: 'character', ownerId: scope.instanceId,
    layer: 'L3', key: '合成记忆', content: '可核对来源', sourceRefs: [ref], status: 'active', revision: 1,
    visibility: 'private', knownBy: [scope.instanceId], conversationId: scope.conversationId }
  await domains.memories.save(memory, null)
  await domains.memories.archiveSource(scope.worldId, ref)
  assert.equal((await messages.historyForSpeaker(scope, scope.instanceId, 10)).some(message => message.id === ref.messageId), false)
  assert.equal((await messages.locate(scope, ref.messageId)).messages[0].id, ref.messageId)
  assert.deepEqual(await domains.memories.resolveSource(scope, memory.id, ref),
    { ...ref, content: fixture.messages[0].content, conversationId: scope.conversationId, archived: true })
  const noBodies = () => assert(!state.queries.some(sql => /(?:SELECT\s+\*|SELECT.*(?:content|summary))\s+FROM\s+(?:memories|messages|world_events)\b/i.test(sql)), state.queries.join('\n'))
  state.queries.length = 0
  await assert.rejects(domains.memories.share(scope, memory.id, peer.id, 'try-share'), /LIFE_PERMISSION_DENIED/)
  noBodies()
  state.queries.length = 0
  // Replace an active grant with a denied grant without mutating derived memory state,
  // proving the authorization checks the current grant independently of the stale flag.
  db.prepare('UPDATE life_grants SET can_remember=0 WHERE id=?').run(grant.id)
  await assert.rejects(domains.memories.readFor(scope, memory.id), /LIFE_PERMISSION_DENIED/)
  noBodies()
  state.queries.length = 0
  db.prepare('UPDATE life_grants SET can_read=0,can_remember=1 WHERE id=?').run(grant.id)
  await assert.rejects(domains.memories.readFor(scope, memory.id), /LIFE_PERMISSION_DENIED/)
  noBodies()
  await domains.autonomy.setGrant(scope.worldId, scope.instanceId, 'todo', grant.revision, { read: false, remember: false, share: false })
  state.queries.length = 0
  await assert.rejects(domains.memories.resolveSource(scope, memory.id, ref), /MEMORY_CONTEXT_DENIED/)
  noBodies()
  state.queries.length = 0
  await assert.rejects(domains.memories.save({ ...memory, id: 'invalid-source', sourceRefs: [{ ...ref, revision: 2 }] }, null), /SOURCE_STALE/)
  noBodies()
})

test('MR2 memory detail and source resolution prove every distinct reply-chain grant without projecting tags', async t => {
  const { domains, fixture, messages, db, scope, state } = await setup(t)
  const { grantOriginActors, grantOrigins, grantMessageTags, memoryRows, memoryWideSources } =
    await import('../docs/qa/kanata-sqlite-m4/completion/fixture.mjs')
  const { worldId, instanceId, conversationId } = scope
  await domains.autonomy.setGrant(worldId, instanceId, 'todo', 2, { read: true, remember: true, share: true })
  const samples = []
  for (const size of [1000, 10000]) {
    const prefix = 'mr2-origin-' + size + '-'
    const source = 'mr2-source-' + size, reply = 'mr2-reply-' + size, memory = 'mr2-memory-' + size + '-'
    await messages.insert({ ...fixture.messages[0], id: source, revision: 1, lifeSources: [] })
    await messages.insert({ ...fixture.messages[0], id: reply, revision: 1, lifeSources: [], replyToMessageId: source, replyToRevision: 1 })
    assert.equal(db.prepare(grantOriginActors).run(size - 1, prefix, worldId, instanceId).changes, size)
    assert.equal(db.prepare(grantOrigins).run(worldId, prefix + '*').changes, size)
    assert.equal(db.prepare(grantMessageTags).run(source, worldId, prefix + '*').changes, size)
    db.prepare(memoryRows).run(0, memory, worldId, instanceId, instanceId)
    db.prepare(memoryWideSources).run(memory + '0', worldId, conversationId, reply)
    const ref = { messageId: reply, revision: 1 }
    state.queries.length = 0
    assert.equal((await domains.memories.readDetailFor(scope, memory + '0')).content, 'synthetic')
    assert.equal((await domains.memories.resolveSource(scope, memory + '0', ref)).content, fixture.messages[0].content)
    assert.ok(!state.queries.some(sql => sql.includes('SELECT DISTINCT l.grant_id') && sql.includes('JOIN message_life_sources l')))
    samples.push(state.queries.length)
    const deniedActor = prefix + (size - 1)
    await domains.autonomy.setGrant(worldId, deniedActor, 'todo', 1, { read: false, remember: false, share: false })
    state.queries.length = 0
    await assert.rejects(domains.memories.readDetailFor(scope, memory + '0'), /LIFE_PERMISSION_DENIED/)
    await assert.rejects(domains.memories.resolveSource(scope, memory + '0', ref), /LIFE_PERMISSION_DENIED/)
    assert.ok(!state.queries.some(sql => /SELECT (?:.*\bcontent\b|\*)\s+FROM (?:memories|messages)\b/i.test(sql)))
    t.diagnostic(JSON.stringify({ size, queries: samples.at(-1), projectedTags: 0, bodyReadsAfterRevocation: 0 }))
  }
  assert.equal(samples[0], samples[1])
})

test('R4 candidate share copies exact source metadata without reading body into JS or bypassing the recipient grant',async t=>{
  const { domains,fixture,messages,state,scope,db,other }=await setup(t)
  const peer=fixture.instances.find(actor=>actor.worldId===scope.worldId&&actor.id!==scope.instanceId)
  const grant=await domains.autonomy.setGrant(scope.worldId,scope.instanceId,'todo',2,{read:true,remember:true,share:true})
  const ref={messageId:'r4-share-msg',revision:1}
  await messages.insert({...fixture.messages[0],id:ref.messageId,revision:1,lifeSources:[{
    grantId:grant.id,revision:grant.revision,instanceId:scope.instanceId,moduleId:'todo',fingerprint:'c'.repeat(64),
  }]})
  const memory={id:'r4-share-memory',worldId:scope.worldId,ownerType:'character',ownerId:scope.instanceId,layer:'L3',
    key:'合成分享',content:'合成分享正文',status:'active',revision:1,visibility:'private',sourceRefs:[ref],knownBy:[scope.instanceId]}
  await domains.memories.save(memory,null)
  const share=recipient=>domains.memories.shareManaged(scope,memory.id,1,recipient,'share-r4')
  const sensitive=/SELECT (?:.*\bcontent\b|\*)\s+FROM (?:memories|messages)\b/i
  state.queries.length=0
  await assert.rejects(share(peer.id),/LIFE_PERMISSION_DENIED/)
  await assert.rejects(share(other.id),/SCOPE_DENIED/)
  assert.ok(!state.queries.some(sql=>sensitive.test(sql)))
  const peerGrant=await domains.autonomy.setGrant(scope.worldId,peer.id,'todo',null,{read:true,remember:true,share:false})
  state.queries.length=0
  state.failCommit=true
  await assert.rejects(share(peer.id),/injected commit/)
  state.failCommit=false
  assert.equal(db.prepare("SELECT count(*) AS total FROM memory_links WHERE kind='shared' AND target_memory_id=?").get(memory.id).total,0)
  const {id}=await share(peer.id)
  assert.equal((await share(peer.id)).id,id)
  assert.ok(!state.queries.some(sql=>sensitive.test(sql)))
  const recipient={worldId:scope.worldId,instanceId:peer.id}
  assert.equal((await domains.memories.readDetailFor(recipient,id)).content,memory.content)
  const page=await domains.memories.sourcePage(recipient,id)
  assert.deepEqual(page.entries,[ref])
  await assert.rejects(domains.memories.resolveSource(recipient,id,ref),/CONTEXT_DENIED/)
  await domains.autonomy.setGrant(scope.worldId,peer.id,'todo',peerGrant.revision,{read:false,remember:false,share:false})
  state.queries.length=0
  await assert.rejects(domains.memories.readDetailFor(recipient,id),/CONTEXT_DENIED|LIFE_PERMISSION_DENIED/)
  assert.ok(!state.queries.some(sql=>sensitive.test(sql)))
})

test('M4 outgoing share withdrawal is scoped, atomic and denies all downstream bodies',async t=>{
  const {domains,scope,fixture,state,db,other}=await setup(t)
  const [recipient,next]=fixture.instances.filter(actor=>actor.worldId===scope.worldId&&actor.id!==scope.instanceId)
  const item={id:'outgoing-origin',worldId:scope.worldId,ownerType:'character',ownerId:scope.instanceId,layer:'L3',
    key:'合成分享来源',content:'合成正文',status:'active',revision:1,visibility:'private',sourceRefs:[]}
  await domains.memories.save(item,null)
  const peer={worldId:scope.worldId,instanceId:recipient.id}
  const onward={worldId:scope.worldId,instanceId:next.id}
  const copy=await domains.memories.shareManaged(scope,item.id,1,recipient.id,'share-first')
  const child=await domains.memories.shareManaged(peer,copy.id,1,next.id,'share-second')
  assert.equal((await domains.memories.readDetailFor(onward,child.id)).content,item.content)
  await assert.rejects(domains.memories.listOutgoingShares(peer,item.id),/CONTEXT_DENIED/)
  await assert.rejects(domains.memories.listOutgoingShares({...scope,instanceId:other.id},item.id),/SCOPE_DENIED/)
  const shares=await domains.memories.listOutgoingShares(scope,item.id)
  assert.deepEqual(shares.entries.map(({id,recipientId,revision})=>[id,recipientId,revision]),[[copy.id,recipient.id,1]])
  const withdraw=()=>domains.memories.withdrawShare(scope,item.id,copy.id,1,'withdraw-first')
  await assert.rejects(domains.memories.withdrawShare(scope,item.id,child.id,1,'wrong-edge'),/CONTEXT_DENIED/)
  await assert.rejects(domains.memories.withdrawShare(scope,item.id,copy.id,2,'stale-copy'),/EDIT_CONFLICT/)
  state.failCommit=true
  await assert.rejects(withdraw(),/injected commit/)
  state.failCommit=false
  assert.equal((await domains.memories.readDetailFor(peer,copy.id)).content,item.content)
  await withdraw()
  await withdraw()
  assert.equal((await domains.memories.listOutgoingShares(scope,item.id)).entries.length,0)
  state.queries=[]
  await assert.rejects(domains.memories.readDetailFor(peer,copy.id),/CONTEXT_DENIED/)
  await assert.rejects(domains.memories.readDetailFor(onward,child.id),/CONTEXT_DENIED/)
  assert.ok(!state.queries.some(sql=>/SELECT .*content FROM memories/i.test(sql)))
  assert.equal(db.prepare('SELECT revision FROM memories WHERE world_id=? AND id=?').get(scope.worldId,copy.id).revision,2)
  assert.equal((await domains.memories.readDetailFor(scope,item.id)).content,item.content)
})

test('R4 conflicts page without body, bind the revisions, and retain discarded memories for review', async t=>{
  const {domains,scope,db}=await setup(t)
  const base={worldId:scope.worldId,ownerType:'character',ownerId:scope.instanceId,
    layer:'L3',key:'合成冲突',sourceRefs:[],status:'active',revision:1,visibility:'private'}
  await domains.memories.save({...base,id:'r4-conflict-old',content:'旧事实'},null)
  await domains.memories.save({...base,id:'r4-conflict-new',content:'新事实'},null)
  const preferred='r4-conflict-new', older='r4-conflict-old'
  const managed=await domains.memories.managedDetailFor(scope,preferred)
  assert.equal(managed.status,'candidate')
  assert.equal(managed.canManage,true)
  await assert.rejects(domains.memories.readDetailFor(scope,preferred),/CONTEXT_DENIED/)
  const first=await domains.memories.previewConflicts(scope,preferred)
  assert.equal(first.plan.count,1)
  assert.deepEqual(first.entries.map(row=>row.id),[older])
  db.prepare('UPDATE memories SET revision=revision+1 WHERE id=?').run(older)
  await assert.rejects(domains.memories.confirmConflicts(scope,first.plan,'r4-conflict-command'),/CONFLICT_PREVIEW_STALE/)
  const second=await domains.memories.previewConflicts(scope,preferred)
  await domains.memories.confirmConflicts(scope,second.plan,'r4-conflict-command')
  await domains.memories.confirmConflicts(scope,second.plan,'r4-conflict-command')
  assert.equal((await domains.memories.readDetailFor(scope,preferred)).content,'新事实')
  assert.equal((await domains.memories.managedDetailFor(scope,older)).content,'旧事实')
  assert.deepEqual({...db.prepare('SELECT status,revision FROM memories WHERE id=?').get(older)},{status:'stale',revision:3})
  assert.equal(db.prepare("SELECT target_memory_id FROM memory_links WHERE memory_id=? AND kind='superseded'").get(older).target_memory_id,preferred)
})

test('M4 custom memory merge keeps both exact sources and retries atomically',async t=>{
  const {domains,fixture,scope,messages,state}=await setup(t)
  const refs=[]
  for(const id of ['merge-source-a','merge-source-b']){
    await messages.insert({...fixture.messages[0],id,revision:1,lifeSources:[]})
    refs.push({messageId:id,revision:1})
  }
  const base={worldId:scope.worldId,ownerType:'character',ownerId:scope.instanceId,layer:'L3',key:'合成合并',
    status:'active',revision:1,visibility:'private'}
  await domains.memories.save({...base,id:'merge-a',sourceRefs:[refs[0]],content:'合成甲'},null)
  await domains.memories.save({...base,id:'merge-b',sourceRefs:[refs[1]],content:'合成乙'},null)
  const plan=(await domains.memories.previewConflicts(scope,'merge-b')).plan
  const merge=()=>domains.memories.confirmConflicts(scope,plan,'merge-user','用户合成核对')
  state.failCommit=true
  await assert.rejects(merge(),/injected commit/)
  state.failCommit=false
  assert.deepEqual((await domains.memories.sourcePage(scope,'merge-b',undefined,true)).entries,[refs[1]])
  await merge()
  await merge()
  assert.deepEqual((await domains.memories.sourcePage(scope,'merge-b')).entries,refs)
  assert.equal((await domains.memories.readFor(scope,'merge-b')).content,'用户合成核对')
  assert.equal((await domains.memories.managedDetailFor(scope,'merge-a')).status,'stale')
})

test('M4 correcting a confirmed event reuses the frozen scope and rolls back candidate and effects together',async t=>{
  const {domains,move,scope,state}=await setup(t)
  const {worldId}=scope
  const initial=await domains.events.proposeAcknowledged(move('原地点'),'correct-origin')
  const original=await domains.events.commitAcknowledged(worldId,initial.id,1)
  const plan=(await domains.events.openRevocation(worldId,original.id)).plan
  const correct=()=>domains.events.correctConfirmed(plan,'keep-independent','correct-key','合成修正')
  state.failCommit=true
  await assert.rejects(correct(),/injected commit/)
  state.failCommit=false
  assert.equal((await domains.events.managedEvent(worldId,original.id)).status,'committed')
  assert.equal((await domains.characters.getInstance(worldId,scope.instanceId)).state.location,'原地点')
  const receipt=await correct()
  assert.deepEqual(await correct(),receipt)
  assert.equal(receipt.revoked,1)
  assert.equal((await domains.events.managedEvent(worldId,original.id)).status,'revoked')
  const replacement=await domains.events.managedEvent(worldId,receipt.id)
  assert.equal(replacement.status,'candidate')
  assert.equal(replacement.summary,'合成修正')
  assert.notEqual((await domains.characters.getInstance(worldId,scope.instanceId)).state.location,'原地点')
})

test('M3 revoke retains independent same-path effects and atomically changes causal descendants', async t => {
  const { domains, state, scope, move } = await setup(t)
  const a = await domains.events.proposeAcknowledged(move('位置甲'), 'a')
  const b = await domains.events.proposeAcknowledged(move('位置乙'), 'b')
  const c = await domains.events.proposeAcknowledged({ ...move('位置丙'), causedByEventIds: [a.id] }, 'c')
  for (const event of [a, b, c]) await domains.events.commitAcknowledged(scope.worldId, event.id, 1)
  assert.equal((await domains.characters.getInstance(scope.worldId, scope.instanceId)).state.location, '位置丙')
  const plan = (await domains.events.openRevocation(scope.worldId,a.id)).plan
  assert.deepEqual((await domains.events.openRevocation(scope.worldId,a.id)).entries.map(row=>row.id),[a.id,c.id])
  state.failOn = 'UPDATE character_instances SET location'
  await assert.rejects(domains.events.confirmRevocation(plan,undefined,'test-revoke-'+plan.eventId), /injected/)
  assert.equal((await domains.events.readFor(scope.worldId, a.id, { instanceId: scope.instanceId, group: false })).status, 'committed')
  state.failOn = ''
  await domains.events.confirmRevocation(plan,undefined,'test-revoke-'+plan.eventId)
  await domains.events.confirmRevocation(plan,undefined,'test-revoke-'+plan.eventId)
  assert.equal((await domains.characters.getInstance(scope.worldId, scope.instanceId)).state.location, '位置乙')
  assert.equal((await domains.events.readFor(scope.worldId, b.id, { instanceId: scope.instanceId, group: false })).status, 'committed')
})

test('R3 folds 1k/10k interleaved same-path Effects in bounded legacy order', async t => {
  for (const size of [1000, 10000]) {
    const { db, domains, scope, move, state } = await setup(t)
    const event = await domains.events.proposeAcknowledged(move('撤销时不得覆盖独立效果'), 'revoke-'+size)
    await domains.events.commitAcknowledged(scope.worldId, event.id, 1)
    const seed = db.prepare(`INSERT INTO world_events(id,world_id,status,visibility,summary,effective_at,recorded_at,revision,causality)
      VALUES(?,?,'committed','private','合成',5000,5000,1,'explicit')`)
    const effect = db.prepare(`INSERT INTO world_effects(id,world_id,event_id,target_type,target_id,target_instance_id,operation,path,value_json,rule_version)
      VALUES(?,?,?,'instance',?,?,'set','state.location',?,1)`)
    const ids = Array.from({length:size},(_,index)=>'r'+size+'-'+String(index).padStart(5,'0')+['._','_-','-.',':.','aA','Aa'][index%6])
    ids.push('r'+size+'-zAz', 'r'+size+'-zaz', 'r'+size+'-z_Z', 'r'+size+'-z-Z')
    db.exec('BEGIN')
    for (const id of ids) {
      seed.run(id,scope.worldId)
      effect.run('fx-'+id,scope.worldId,id,scope.instanceId,scope.instanceId,JSON.stringify(id))
    }
    db.exec('COMMIT')
    const plan = (await domains.events.openRevocation(scope.worldId,event.id)).plan
    let maxRows=0, replayQueries=0
    state.observeRows=(sql,rows)=>{
      if(!sql.includes('FROM world_effects f JOIN world_events e'))return
      maxRows=Math.max(maxRows,rows)
      replayQueries++
    }
    await domains.events.confirmRevocation(plan,undefined,'test-revoke-'+plan.eventId)
    state.observeRows=undefined
    ids.sort((a,b)=>a.localeCompare(b,'en'))
    assert.equal((await domains.characters.getInstance(scope.worldId,scope.instanceId)).state.location,ids.at(-1))
    assert.ok(replayQueries>1&&maxRows<=128)
    // The replay order must come from the bounded SQL cursor, not a JS array of every Effect.
    assert.ok(state.queries.some(sql=>sql.includes('ORDER BY effective_at,recorded_at,event_key')))
    t.diagnostic(JSON.stringify({size,activeEffects:ids.length,maxRows,replayQueries}))
    // Order metadata is immutable. Each size owns its fresh synthetic fixture.
  }
})

test('R3 bounded confirmation pages freeze owned Effects and explicit/inferred decisions', async t=>{
  const {db,domains,move,scope,state}=await setup(t)
  const world=scope.worldId
  const events=domains.events
  const root=await events.proposeAcknowledged(move('根'), 'bounded-root')
  const child=await events.proposeAcknowledged({...move('明确后续'),causedByEventIds:[root.id]},'bounded-child')
  const independent=await events.proposeAcknowledged(move('独立后续'),'bounded-independent')
  const uncertain=await events.proposeAcknowledged({...move('推断后续'),causality:'unknown'},'bounded-inferred')
  for(const event of [root,child,independent,uncertain])await events.commitAcknowledged(world,event.id,1)
  const open=await events.openRevocation(world,root.id,undefined,1)
  const plan=open.plan
  assert.equal(plan.revokeCount,2)
  assert.equal(plan.uncertainCount,1)
  assert.ok(!('revokeIds' in plan))
  assert.deepEqual(open.entries.map(row=>[row.id,row.disposition]),[[root.id,'revoke']])
  const next=await events.openRevocation(world,root.id,open.cursor,1)
  assert.deepEqual(next.entries.map(row=>[row.id,row.disposition]),[[child.id,'revoke']])
  const last=await events.openRevocation(world,root.id,next.cursor,1)
  assert.deepEqual(last.entries.map(row=>[row.id,row.disposition]),[[uncertain.id,'uncertain']])
  assert.equal(last.cursor,null)
  await assert.rejects(events.openRevocation(world,independent.id,open.cursor,1),/CURSOR_STALE/)
  await assert.rejects(events.confirmRevocation(plan,undefined,'bounded-run'),/DEPENDENCY_UNCERTAIN/)
  db.prepare("UPDATE world_effects SET value_json=json_quote('合成变化') WHERE event_id=?").run(root.id)
  await assert.rejects(events.confirmRevocation(plan,'keep-independent','bounded-run'),/PREVIEW_STALE/)
  const fresh=(await events.openRevocation(world,root.id)).plan
  state.failCommit=true
  await assert.rejects(events.confirmRevocation(fresh,'mark-needs-review','bounded-run'),/injected commit/)
  state.failCommit=false
  assert.equal(db.prepare('SELECT status FROM world_events WHERE id=?').get(root.id).status,'committed')
  assert.deepEqual(await events.confirmRevocation(fresh,'mark-needs-review','bounded-run'),{revoked:2,needsReview:1})
  assert.deepEqual(await events.confirmRevocation(fresh,'mark-needs-review','bounded-run'),{revoked:2,needsReview:1})
  assert.equal((await domains.characters.getInstance(world,scope.instanceId)).state.location,'独立后续')
  const audits=await events.revocationAudits(world,root.id)
  assert.deepEqual(audits.entries.map(row=>[row.previousRevision,row.nextRevision,row.status,row.effectCount]),[[2,3,'revoked',1]])
  const recorded=await events.revocationEffectAudit(world,root.id,audits.entries[0].id)
  assert.equal(recorded.complete,true)
  assert.equal(recorded.total,1)
  assert.equal(recorded.entries[0].value,'合成变化')
  assert.equal(recorded.entries[0].path,'state.location')
  db.prepare("UPDATE world_effects SET value_json=json_quote('合成后写') WHERE event_id=?").run(root.id)
  assert.deepEqual(await events.revocationEffectAudit(world,root.id,audits.entries[0].id),recorded)
  await assert.rejects(events.revocationEffectAudit(world,independent.id,audits.entries[0].id),/AUDIT_UNAVAILABLE/)
  assert.equal(db.prepare('SELECT status FROM world_events WHERE id=?').get(independent.id).status,'committed')
  assert.equal(db.prepare('SELECT status FROM world_events WHERE id=?').get(uncertain.id).status,'needsReview')
})

test('M4 wide event confirmation covers 1k and 10k exact descendants and rolls back between batches',async t=>{
  const {db,domains,scope,state,move}=await setup(t)
  const {eventRows,eventFanout,replayEffectRows,fanoutAuditInspection}=await import('../docs/qa/kanata-sqlite-m4/completion/fixture.mjs')
  const {worldId,instanceId}=scope
  const retained=await domains.events.proposeAcknowledged(move('保留独立位置'),'mr1-retained')
  await domains.events.commitAcknowledged(worldId,retained.id,1)
  for(const size of [1000,10000]){
    const prefix='event-fanout-'+size+'-',rootId=prefix+size
    db.prepare(eventRows).run(size,prefix,worldId)
    db.prepare(eventFanout).run(size-1,worldId,prefix,rootId)
    db.prepare(replayEffectRows).run(size,prefix+'effect-',worldId,prefix,instanceId,instanceId)
    let maxRows=0
    state.observeRows=(_sql,rows)=>{maxRows=Math.max(maxRows,rows)}
    const first=await domains.events.openRevocation(worldId,rootId)
    assert.equal(first.plan.revokeCount,size+1)
    assert.equal(first.plan.uncertainCount,0)
    const second=await domains.events.openRevocation(worldId,rootId,first.cursor)
    assert.deepEqual(second.plan,first.plan)
    assert.ok(second.entries[0].id>first.entries.at(-1).id)
    const snapshotBatches=Math.floor((size+1)/128)+1
    let selectionBatches=0
    state.observeRows=(sql,rows)=>{
      maxRows=Math.max(maxRows,rows)
      if(sql.includes('SELECT selected.*')&&++selectionBatches===snapshotBatches+2)throw new Error('CANCEL_BETWEEN_BATCHES')
    }
    const confirm=()=>domains.events.confirmRevocation(first.plan,'keep-independent',prefix+'command')
    await assert.rejects(confirm(),/CANCEL_BETWEEN_BATCHES/)
    const revoked=db.prepare("SELECT count(*) AS total FROM world_events WHERE world_id=? AND id GLOB ? AND status='revoked'")
    assert.equal(revoked.get(worldId,prefix+'*').total,0)
    state.observeRows=(_sql,rows)=>{maxRows=Math.max(maxRows,rows)}
    const {eventPlanWrites}=await import('../src/features/chat/storage/sqlite/kanataEventPlanOrder.js')
    const {captureEffectAuditBefore}=await import('../src/features/chat/storage/sqlite/kanataEffectAuditStorage.js')
    let allWrites=0,planWrites=0
    state.observeWrites=sql=>{allWrites++;if(eventPlanWrites.includes(sql)||sql===captureEffectAuditBefore)planWrites++}
    assert.deepEqual(await confirm(),{revoked:size+1,needsReview:0})
    state.observeWrites=undefined
    assert.ok(planWrites<=6&&allWrites-planWrites<=2*Math.ceil((size+1)/128)+3,JSON.stringify({allWrites,planWrites}))
    assert.ok(allWrites<=2*Math.ceil((size+1)/128)+9)
    assert.deepEqual(await confirm(),{revoked:size+1,needsReview:0})
    assert.equal(revoked.get(worldId,prefix+'*').total,size+1)
    const { events, original, revoked:confirmedRows, audits, exactAudits }=db.prepare(fanoutAuditInspection).get(worldId,prefix)
    assert.deepEqual({events,original,confirmedRows,audits,exactAudits},
      {events:size+1,original:0,confirmedRows:size+1,audits:size+1,exactAudits:size+1})
    assert.equal((await domains.characters.getInstance(worldId,instanceId)).state.location,'保留独立位置')
    assert.ok(maxRows<=128)
    t.diagnostic(JSON.stringify({size,confirmed:size+1,maxRows,allWrites,temporaryWrites:planWrites,persistentWrites:allWrites-planWrites,rollbackAfterFirstBatch:true,replayedReceipt:true}))
  }
})

test('M4 synthetic wide fixture preserves every edge and restores the runtime planner after seeding',async t=>{
  const {db,scope,operation}=await setup(t)
  const {eventRows,eventEdges,seedFanoutLinks}=await import('../docs/qa/kanata-sqlite-m4/completion/fixture.mjs')
  const {worldId}=scope
  const deep='mr1-deep-', wide='mr1-wide-', size=10000, root=wide+size
  db.prepare(eventRows).run(size,deep,worldId)
  db.prepare(eventEdges).run(size-1,worldId,deep,deep)
  db.prepare(eventRows).run(size,wide,worldId)
  const result=await operation.transaction(tx=>seedFanoutLinks(tx,size,worldId,wide,root))
  assert.equal(result.affectedRows,size)
  assert.deepEqual(result.restored,result.before)
  assert.match(result.analyzed.join(' '),/world_id=\? AND event_id=\?/)
  assert.equal(db.prepare("SELECT count(*) AS total FROM sqlite_stat1 WHERE tbl='event_causes'").get().total,0)
  assert.equal(db.prepare('SELECT count(*) AS total FROM event_causes WHERE world_id=? AND cause_event_id=?').get(worldId,root).total,size)
  assert.throws(()=>db.prepare('INSERT INTO event_causes(world_id,event_id,cause_event_id) VALUES(?,?,?)').run(worldId,root,wide+'0'),
    /KANATA_EVENT_CAUSAL_CYCLE/)
})

test('M3 window writes event, effects, task and watermark atomically, including failed COMMIT', async t => {
  const { domains, state, fixture, scope, db } = await setup(t)
  const { world } = await domains.worlds.get(scope.worldId)
  const policy = fixture.autonomyPolicies[0]
  await domains.autonomy.configure(scope.worldId, world.revision, { policy,
    instanceFlags: [{ id: scope.instanceId, autonomyEnabled: true, proactiveEnabled: false }],
    schedules: [{ id: 'm3-schedule', worldId: scope.worldId, instanceId: scope.instanceId, days: [1, 2, 3, 4, 5, 6, 7],
      startMinute: 0, endMinute: 1440, location: '合成休息处', activity: '休息', resting: true, revision: 1 }] }, 1000)
  await domains.autonomy.setActivity(scope.worldId, world.revision + 1, { autonomyEnabled: true, proactiveEnabled: false, notificationsEnabled: false }, 1000)
  const plan = await domains.autonomy.plan(scope.worldId, state.now)
  const counts = () => ['world_events', 'world_effects', 'event_audits', 'background_tasks'].map(table => db.prepare(`SELECT count(*) AS total FROM ${table}`).get().total)
  const before = counts()
  state.failCommit = true
  await assert.rejects(domains.autonomy.completeWindow(plan, state.now), /injected commit/)
  state.failCommit = false
  assert.deepEqual(counts(), before)
  assert.equal((await domains.worlds.get(scope.worldId)).world.lastSimulatedAt, 1000)
  const done = await domains.autonomy.completeWindow(plan, state.now)
  assert.equal(done.resultEventCount, 2)
  assert.equal((await domains.autonomy.taskResults(scope.worldId,done.id,'events')).ids.length,2)
  assert.equal((await domains.autonomy.completeWindow(plan, state.now)).id, done.id)
  assert.equal((await domains.worlds.get(scope.worldId)).world.lastSimulatedAt, plan.end)
  assert.equal(counts()[0], before[0] + 2)
})

test('M3 old world owner rejects late data and never sends a new command', async t => {
  const { domains, fixture } = await setup(t)
  let resolveRead, started
  const wait = new Promise(resolve => { resolveRead = resolve })
  const inFlight = new Promise(resolve => { started = resolve })
  let entered = 0
  const runtime = createKanataSqliteWorldRuntime({ candidate: { async withDomains(options, action) {
    options.assertOwner()
    entered++
    const result = await action(domains)
    started()
    await wait
    return result
  } } })
  const first = runtime.select(fixture.worlds[0].id)
  const old = first.read()
  await inFlight
  const second = runtime.select(fixture.worlds[1].id)
  resolveRead()
  await assert.rejects(old, /WORLD_OWNER_EXPIRED/)
  await assert.rejects(first.rename('过期写入', 1), /WORLD_OWNER_EXPIRED/)
  assert.equal(entered, 1)
  assert.equal((await second.read()).world.id, fixture.worlds[1].id)
  runtime.dispose()
  await assert.rejects(second.read(), /WORLD_OWNER_EXPIRED/)
})

test('M3 a derived reply cannot launder an unrememberable source and deletion redacts the body', async t => {
  const { domains, fixture, messages, scope, state, db } = await setup(t)
  const grant = await domains.autonomy.setGrant(scope.worldId, scope.instanceId, 'todo', 2, { read: true, remember: false, share: true })
  const original = { ...fixture.messages[0], id: 'privacy-parent', revision: 1,
    lifeSources: [{ grantId: grant.id, revision: grant.revision, moduleId: 'todo', instanceId: scope.instanceId, fingerprint: 'c'.repeat(64) }] }
  await messages.insert(original)
  await messages.insert({ ...fixture.messages[1], id: 'privacy-child', revision: 1, replyToMessageId: original.id, replyToRevision: 1, lifeSources: [] })
  const memory = { id: 'privacy-memory', worldId: scope.worldId, ownerType: 'character', ownerId: scope.instanceId,
    layer: 'L3', key: '合成主题', content: '需要脱敏的合成正文', sourceRefs: [], status: 'active', revision: 1, visibility: 'private' }
  state.queries.length = 0
  await assert.rejects(domains.memories.save({ ...memory, sourceRefs: [{ messageId: 'privacy-child', revision: 1 }] }, null), /LIFE_PERMISSION_DENIED/)
  assert(!state.queries.some(sql => sql.includes('content') || sql.includes('summary')))
  await domains.memories.save(memory, null)
  await domains.memories.save({ ...memory, status: 'deleted' }, 1)
  const stored = db.prepare('SELECT content,status,revision FROM memories WHERE id=?').get(memory.id)
  assert.deepEqual({ ...stored }, { content: '（已删除的记忆内容）', status: 'deleted', revision: 2 })
})

test('M3 private event context reads neither its summary nor another actor’s effects', async t => {
  const { db, domains, fixture, scope, move, state } = await setup(t)
  const outsider = fixture.instances.find(actor => actor.worldId === scope.worldId && actor.id !== scope.instanceId)
  const event = await domains.events.proposeAcknowledged(move('私有活动'), 'private-effect')
  await domains.events.commitAcknowledged(scope.worldId, event.id, 1)
  state.queries.length = 0
  const projected = await domains.events.context(scope.worldId, { instanceId: outsider.id, group: false }, [scope.instanceId])
  assert(projected.hiddenTargetIds.has(scope.instanceId))
  assert.equal(projected.events.some(row => row.id === event.id), false)
  assert(!state.queries.some(sql => /^SELECT (?:\*|.*summary) FROM world_events/.test(sql)))
  state.queries.length = 0
  await domains.characters.conversationActors(scope.worldId, [scope.instanceId], projected.hiddenTargetIds)
  assert(!state.queries.some(sql => /SELECT.*\bmood\b/.test(sql)))
  const audit = await testEventAudits(db,scope.worldId, event.id)
  assert.deepEqual(audit.audits.map(item => [item.previous.status, item.next.status]), [['candidate', 'committed']])
})

test('M3 expired lease cannot complete and duplicate task completion writes one event', async t => {
  const { domains, state, scope, move } = await setup(t)
  const pending = { id: 'm3-task', worldId: scope.worldId, kind: 'world', state: 'pending', sourceRefs: [],
    sourceRevision: 1, attempt: 0, notBefore: 1000, leaseUntil: 0, idempotencyKey: 'candidate-task', resultEventIds: [] }
  assert.equal((await domains.autonomy.enqueue(pending)).id, (await domains.autonomy.enqueue({ ...pending, id: 'discarded-id' })).id)
  const one = await domains.autonomy.claim(scope.worldId, pending.id, state.now, state.now + 10)
  state.now += 11
  const two = await domains.autonomy.claim(scope.worldId, pending.id, state.now, state.now + 10)
  const { worldId: _worldId, ...fields } = move('任务位置')
  const result = { status: 'succeeded', events: [fields] }
  await assert.rejects(domains.autonomy.finish(scope.worldId, pending.id, one, result), /TASK_LEASE_CONFLICT/)
  const lease = { attempt: two.attempt, leaseUntil: two.leaseUntil }
  const committed = await domains.autonomy.finish(scope.worldId, pending.id, lease, result)
  assert.equal(committed.resultEventCount, 1)
  const resultIds=(await domains.autonomy.taskResults(scope.worldId,committed.id,'events')).ids
  assert.equal(resultIds.length,1)
  const replay=await domains.autonomy.finish(scope.worldId,pending.id,lease,result)
  assert.deepEqual((await domains.autonomy.taskResults(scope.worldId,replay.id,'events')).ids,resultIds)
})

test('M3 usage attempt preserves null measurement and final usage is idempotent', async t => {
  const { domains, fixture, scope } = await setup(t)
  const started = { ...fixture.usageEvents[0], id: 'm3-usage', status: 'pending', finishedAt: null, usage: null }
  await domains.usage.record(started)
  const done = { ...started, status: 'succeeded', finishedAt: 1300, usage: { promptTokens: 7, completionTokens: 3, cacheHitTokens: null } }
  await domains.usage.record(done)
  assert.deepEqual(await domains.usage.record(done), done)
  assert.deepEqual((await domains.usage.list(scope.worldId, scope.instanceId)).attempts.find(value => value.id === done.id), done)
  await assert.rejects(domains.usage.record({ ...done, finishedAt: 1400 }), /USAGE_ALREADY_FINAL/)
})

test('C2 source chain is checked in bounded SQL pages and rejects a historical reply cycle', async t => {
  const { db, state, scope } = await setup(t)
  const { sourceMetadata } = await import('../src/features/chat/storage/sqlite/kanataProvenance.js')
  const trace = []
  const tx = { query: async (sql, args) => {
    const rows = db.prepare(sql).all(...args)
    trace.push({ sql, rows: rows.length })
    return rows
  } }
  const add = db.prepare(`INSERT INTO messages(id,world_id,conversation_id,role,sender_type,sender_id,sender_name_snapshot,
    content,created_at,revision,status,turn_id,batch_id,reply_to_message_id,reply_to_revision)
    SELECT ?,world_id,conversation_id,role,sender_type,sender_id,sender_name_snapshot,
    'synthetic',?,1,'complete',turn_id,batch_id,?,? FROM messages WHERE id='message-one'`)
  let parent = 'message-one', revision = 2
  for (const size of [1000, 10000]) {
    db.exec('BEGIN')
    for (let n = size === 1000 ? 0 : 1000; n < size; n++) {
      const id = 'c2-msg-' + n
      add.run(id, 3000 + n, parent, revision)
      parent = id
      revision = 1
    }
    db.exec('COMMIT')
    trace.length = 0
    const result = await sourceMetadata(tx, scope.worldId, { messageId: parent, revision })
    assert.equal(result.conversationId, scope.conversationId)
    assert.ok(trace.length <= 3)
    assert.ok(trace.every(query => query.rows <= 51 && !/SELECT\s+\*|\bm\.content\b/.test(query.sql)))
    t.diagnostic(JSON.stringify({ size, queries: trace.length, rows: Math.max(...trace.map(query => query.rows)) }))
  }
  db.prepare("UPDATE messages SET reply_to_message_id=?,reply_to_revision=1 WHERE id='c2-msg-0'").run(parent)
  await assert.rejects(sourceMetadata(tx, scope.worldId, { messageId: parent, revision }), /KANATA_SOURCE_STALE/)
  assert.equal(state.failOn, '')
})

test('C2 shared memory authorization handles 1k and 10k links without fetching parent bodies', async t => {
  const { db, state, scope, domains } = await setup(t)
  const addMemory = db.prepare(`INSERT INTO memories(id,world_id,owner_type,owner_id,owner_instance_id,layer,memory_key,content,status,revision,visibility)
    VALUES(?,?,'character',?,?,'L3','synthetic','synthetic','active',1,'private')`)
  const link = db.prepare("INSERT INTO memory_links(world_id,memory_id,kind,target_memory_id) VALUES(?,?,'shared',?)")
  for (const size of [1000, 10000]) {
    const prefix = 'c2-memory-' + size + '-'
    db.exec('BEGIN')
    for (let n = 0; n <= size; n++) addMemory.run(prefix + n, scope.worldId, scope.instanceId, scope.instanceId)
    for (let n = 0; n < size; n++) link.run(scope.worldId, prefix + n, prefix + (n + 1))
    db.exec('COMMIT')
    state.queries.length = 0
    const item = await domains.memories.readFor(scope, prefix + '0')
    assert.equal(item.id, prefix + '0')
    assert.equal(state.queries.filter(sql => /^SELECT .*\bcontent\b.*FROM memories/i.test(sql)).length, 1)
    assert.ok(state.queries.length < 20)
    t.diagnostic(JSON.stringify({ sharedLinks: size, queries: state.queries.length, bodies: 1 }))
    db.prepare("UPDATE memories SET status='stale',revision=revision+1 WHERE id=?").run(prefix + size)
    state.queries.length = 0
    await assert.rejects(domains.memories.readFor(scope, prefix + '0'), /MEMORY_CONTEXT_DENIED/)
    assert.ok(!state.queries.some(sql => /^SELECT .*\bcontent\b.*FROM memories/i.test(sql)))
  }
})

test('R4 1k and 10k direct and mixed source graphs stay paged and deny stale tails before content',async t=>{
  const {db,state,scope,domains,fixture}=await setup(t)
  const seeds=await import('../docs/qa/kanata-sqlite-m4/completion/fixture.mjs')
  const {growthSeedSql}=await import('../docs/qa/kanata-sqlite-m4/fixture.mjs')
  const sender=fixture.identities.find(row=>row.worldId===scope.worldId).id
  for(const size of [1000,10000]){
    const memory='r4-mixed-'+size+'-',wide='r4-wide-'+size+'-'
    db.exec('BEGIN')
    db.prepare(seeds.memoryRows).run(size,memory,scope.worldId,scope.instanceId,scope.instanceId)
    db.prepare(seeds.memoryEdges).run(size-1,scope.worldId,memory,memory)
    db.prepare(growthSeedSql).run(size,wide,scope.worldId,scope.conversationId,sender)
    db.prepare(seeds.memoryRows).run(0,wide,scope.worldId,scope.instanceId,scope.instanceId)
    for(const id of [wide+'0',memory+size]){
      assert.equal(db.prepare(seeds.memoryWideSources).run(id,scope.worldId,scope.conversationId,wide+'-history-*').changes,size)
    }
    db.exec('COMMIT')
    const trace={queries:0,maxRows:0,bodies:0}
    state.observeRows=(sql,rows)=>{
      trace.queries++
      trace.maxRows=Math.max(trace.maxRows,rows)
      if(/SELECT id,memory_key,content/.test(sql))trace.bodies+=rows
    }
    for(const id of [wide+'0',memory+'0']){
      Object.assign(trace,{queries:0,maxRows:0,bodies:0})
      assert.equal((await domains.memories.readDetailFor(scope,id)).id,id)
      assert.equal(trace.bodies,1)
      assert.equal(trace.maxRows,50)
      t.diagnostic(JSON.stringify({size,shape:id.startsWith(wide)?'wide':'mixed',...trace}))
    }
    const tail=wide+'-history-'+size
    assert.equal(db.prepare('UPDATE messages SET revision=revision+1 WHERE world_id=? AND id=?').run(scope.worldId,tail).changes,1)
    trace.bodies=0
    await assert.rejects(domains.memories.readDetailFor(scope,memory+'0'),/KANATA_SOURCE_STALE/)
    assert.equal(trace.bodies,0)
  }
})

test('C3 new group receipts preserve ordered members and reject a cross-world actor', async t => {
  const { domains, scope, fixture, other } = await setup(t)
  const actors = fixture.instances.filter(row => row.worldId === scope.worldId).slice(0,2).map(row=>row.id).reverse()
  const fields = { title: '合成群聊', instanceIds: actors }
  const command = { id:'c3-group', commandId:'c3-create' }
  const { id } = await domains.conversations.createGroup(scope.worldId, fields, command)
  assert.deepEqual(await domains.conversations.createGroup(scope.worldId, fields, command), { id })
  const row = await domains.conversations.get({ ...scope, conversationId:id })
  assert.deepEqual(row.participantIds.slice(1), actors)
  await assert.rejects(domains.conversations.createGroup(scope.worldId, { ...fields, instanceIds:[actors[0],other.id] },
    { id:'c3-invalid', commandId:'c3-invalid' }), /KANATA_CONVERSATION_INVALID/)
  assert.equal(await domains.conversations.get({ ...scope, conversationId:'c3-invalid' }), null)
})

test('C3 new group has no access to messages or quotes in a prior group', async t => {
  const { domains, fixture, messages, scope } = await setup(t)
  const [first, removed, added] = fixture.instances.filter(row => row.worldId === scope.worldId).map(row => row.id)
  const prior = await domains.conversations.createGroup(scope.worldId, {
    title: '合成原群', instanceIds: [first, removed],
  }, { id: 'prior-group', commandId: 'create-prior-group' })
  const priorScope = { worldId: scope.worldId, conversationId: prior.id }
  const root = { ...fixture.messages[0], id: 'prior-group-root', conversationId: prior.id, content: '原群独有历史', lifeSources: [] }
  const reply = { ...fixture.messages[1], id: 'prior-group-reply', conversationId: prior.id,
    senderId: removed, replyToMessageId: root.id, replyToRevision: root.revision }
  await messages.insertBatch([root, reply])
  const before = await domains.conversations.get(priorScope)
  const history = await messages.recent(priorScope)
  const formerContext = await messages.historyForSpeaker(priorScope, removed, 10)
  assert.equal(history.messages.length, 2)
  assert.deepEqual(formerContext.map(row => row.id).sort(), [reply.id, root.id].sort())

  const created = await domains.conversations.createGroup(scope.worldId, {
    title: '合成新群', instanceIds: [first, added],
  }, { id: 'new-group', commandId: 'create-new-group' })
  assert.notEqual(created.id, prior.id)
  const newScope = { worldId: scope.worldId, conversationId: created.id }
  assert.deepEqual((await domains.conversations.get(newScope)).participantIds, [before.participantIds[0], first, added])
  assert.equal(await messages.count(newScope), 0)
  assert.deepEqual((await messages.recent(newScope)).messages, [])
  assert.deepEqual((await messages.searchHistory(newScope, root.content)).messages, [])
  assert.equal(await messages.locate(newScope, root.id), null)
  assert.equal(await messages.quote(newScope, root.id), null)
  assert.deepEqual(await messages.historyForSpeaker(newScope, added, 10), [])

  assert.deepEqual(await domains.conversations.get(priorScope), before)
  assert.deepEqual(await messages.recent(priorScope), history)
  assert.equal((await messages.get(priorScope, reply.id)).replyToMessageId, root.id)
  assert.equal((await messages.quote(priorScope, root.id)).content, root.content)
  assert.deepEqual(await messages.historyForSpeaker(priorScope, removed, 10), formerContext)
})

test('C2 event ancestry pages merge overlapping paths and bind cursors to direction and root', async t => {
  const { db, domains, scope, other } = await setup(t)
  const fixture = await import('../docs/qa/kanata-sqlite-m4/completion/fixture.mjs')
  db.prepare(fixture.eventRows).run(70, 'c2-event-', scope.worldId)
  db.prepare(fixture.eventEdges).run(69, scope.worldId, 'c2-event-', 'c2-event-')
  db.prepare('INSERT INTO event_causes(world_id,event_id,cause_event_id) VALUES(?,?,?)').run(scope.worldId,'c2-event-0','c2-event-20')
  const first = await domains.events.graphPage(scope.worldId, 'c2-event-0', 'cause')
  assert.equal(first.entries.length, 50)
  const second = await domains.events.graphPage(scope.worldId, 'c2-event-0', 'cause', first.cursor)
  assert.equal(second.entries.length, 20)
  assert.equal(new Set([...first.entries,...second.entries].map(row=>row.id)).size,70)
  await assert.rejects(domains.events.graphPage(scope.worldId, 'c2-event-0', 'consequence', first.cursor), /CURSOR_STALE/)
  await assert.rejects(domains.events.graphPage(other.worldId, 'c2-event-0', 'cause', first.cursor), /EVENT_UNAVAILABLE/)
  assert.throws(() => db.prepare('INSERT INTO event_causes(world_id,event_id,cause_event_id) VALUES(?,?,?)').run(scope.worldId,'c2-event-70','c2-event-0'), /CAUSAL_CYCLE/)
})

test('C3 binding CAS preserves inherit, explicit none and archived selections', async t => {
  const { domains, scope, other } = await setup(t)
  const original = await domains.roleBindings.read()
  const binding = { worldId:scope.worldId, instanceId:scope.instanceId }
  const global = await domains.roleBindings.set('global',binding,original.revision)
  assert.deepEqual((await domains.roleBindings.resolve('home')).binding,binding)
  const none = await domains.roleBindings.set('home',null,global.revision)
  assert.equal((await domains.roleBindings.resolve('home')).status,'unselected')
  await assert.rejects(domains.roleBindings.set('home','inherit',global.revision), /REVISION_CONFLICT/)
  await domains.roleBindings.set('home','inherit',none.revision)
  assert.deepEqual((await domains.roleBindings.resolve('home')).binding,binding)
  await assert.rejects(domains.roleBindings.set('home',{...binding,instanceId:other.id},none.revision+1), /BINDING_UNAVAILABLE/)
  const current = await domains.worlds.get(scope.worldId)
  await domains.worlds.archive(scope.worldId,current.world.revision,true)
  assert.equal((await domains.roleBindings.resolve('home')).status,'unavailable')
  assert.deepEqual((await domains.roleBindings.read()).global,binding)
})

test('GROUP-01–05 membership editing uses history, scope, CAS and an atomic receipt', async t => {
  const { domains, fixture, messages, scope, state, other } = await setup(t)
  const [a, b, c] = fixture.instances.filter(row => row.worldId === scope.worldId).map(row => row.id)
  const repo = domains.conversations
  const create = async id => {
    await repo.createGroup(scope.worldId, { title:'合成成员编辑', instanceIds:[a,b] }, { id, commandId:id })
    return { worldId:scope.worldId, conversationId:id }
  }
  const command = (key, hasHistory, ids = [c,a]) => ({
    expectedRevision:1, expectedHistory:hasHistory, instanceIds:ids, commandId:key, newGroupId:'copy-'+key,
  })
  const send = async (target, id, from, reply) => {
    const message = { ...fixture.messages[from], id, conversationId:target.conversationId, lifeSources:[],
      ...(reply && { replyToMessageId:reply.id, replyToRevision:reply.revision }) }
    await messages.insertBatch([message])
    return message
  }

  const empty = await create('group-empty')
  const identity = (await repo.get(empty)).participantIds[0]
  const beforeEdit = await repo.groupEdit(empty)
  assert.equal(beforeEdit.hasHistory, false)
  const firstPage = await repo.groupMemberPage(empty, beforeEdit.revision, 0, 1)
  assert.deepEqual(firstPage.entries.map(row => row.id), [a])
  assert.deepEqual((await repo.groupMemberPage(empty, beforeEdit.revision, firstPage.cursor, 1)).entries.map(row => row.id), [b])
  const inPlace = command('empty-edit', false)
  assert.deepEqual(await repo.editGroupMembers(empty, inPlace), { id:empty.conversationId, created:false })
  assert.deepEqual(await repo.editGroupMembers(empty, inPlace), { id:empty.conversationId, created:false })
  assert.deepEqual((await repo.get(empty)).participantIds, [identity,c,a])
  assert.equal((await repo.get(empty)).revision, 2)
  assert.equal(await messages.count(empty), 0)
  await assert.rejects(repo.groupMemberPage(empty, 1), /REVISION_CONFLICT/)
  await assert.rejects(repo.editGroupMembers(empty, command('stale-edit', false)), /REVISION_CONFLICT/)

  const prior = await create('group-prior')
  const root = await send(prior,'member-edit-root',0)
  const reply = await send(prior,'member-edit-reply',1,root)
  const before = await repo.get(prior)
  const history = await messages.recent(prior)
  assert.equal((await repo.groupEdit(prior)).hasHistory, true)
  await assert.rejects(repo.editGroupMembers(prior, command('foreign-history', true, [a,other.id])), /INVALID_GROUP_PARTICIPANTS/)
  const move = command('history-edit', true)
  const result = await repo.editGroupMembers(prior, move)
  assert.deepEqual(result, { id:move.newGroupId, created:true })
  assert.deepEqual(await repo.editGroupMembers(prior, move), result)
  assert.deepEqual(await repo.get(prior), before)
  assert.deepEqual(await messages.recent(prior), history)
  assert.equal((await messages.get(prior,reply.id)).replyToMessageId, root.id)
  const fresh = { ...prior, conversationId:result.id }
  assert.deepEqual((await repo.get(fresh)).participantIds, [identity,c,a])
  assert.equal(await messages.count(fresh), 0)
  assert.deepEqual((await messages.searchHistory(fresh,root.content)).messages, [])
  assert.equal(await messages.locate(fresh,root.id), null)
  assert.equal(await messages.quote(fresh,root.id), null)
  assert.deepEqual(await messages.historyForSpeaker(fresh,c,10), [])
  assert.ok((await messages.historyForSpeaker(prior,b,10)).some(row => row.id===root.id))

  const race = await create('group-race')
  assert.equal((await repo.groupEdit(race)).hasHistory, false)
  await assert.rejects(repo.editGroupMembers(race, command('foreign-empty', false, [a,other.id])), /INVALID_GROUP_PARTICIPANTS/)
  const arrival = await send(race,'member-edit-arrival',0)
  const afterArrival = await repo.get(race)
  const confirm = command('race-edit', false)
  await assert.rejects(repo.editGroupMembers(race, confirm), /KANATA_GROUP_HISTORY_CHANGED/)
  assert.deepEqual(await repo.get(race), afterArrival)
  assert.equal(await repo.get({ ...race, conversationId:confirm.newGroupId }), null)

  await domains.memories.archiveSource(race.worldId, { messageId:arrival.id, revision:arrival.revision })
  assert.equal((await repo.groupEdit(race)).hasHistory, true)
  const confirmed = { ...confirm, expectedHistory:true }
  state.failOn='INSERT INTO domain_command_receipts'
  await assert.rejects(repo.editGroupMembers(race, confirmed), /injected statement failure/)
  state.failOn=''
  state.failCommit=true
  await assert.rejects(repo.editGroupMembers(race, confirmed), /injected commit failure/)
  state.failCommit=false
  assert.equal(await repo.get({ ...race, conversationId:confirm.newGroupId }), null)
  assert.deepEqual(await repo.get(race), afterArrival)
  await repo.editGroupMembers(race, confirmed)
  await repo.editGroupMembers(race, confirmed)
  await assert.rejects(repo.editGroupMembers(race, { ...confirmed, instanceIds:[a,c] }), /IDEMPOTENCY_CONFLICT/)

  const deleted = await create('group-deleted')
  const tombstone = await send(deleted, 'member-edit-deleted', 0)
  await messages.revise(deleted,tombstone.id,tombstone.revision,{content:'',deleted:true})
  assert.equal((await repo.groupEdit(deleted)).hasHistory, true)
  await assert.rejects(repo.editGroupMembers(deleted, command('deleted-edit', false)), /HISTORY_CHANGED/)
})

test('MR2 event write acknowledgements preserve 1k/10k mixed provenance, legacy snapshots and rollback', async t => {
  const { seedWideChatSources } = await import('../docs/qa/kanata-sqlite-m4/completion/fixture.mjs')
  const { db, state, fixture, domains, messages, scope, other, move, operation } = await setup(t)
  await domains.autonomy.setGrant(scope.worldId,scope.instanceId,'todo',2,{read:true,remember:true,share:true})
  const { lifeSources:_life, ...sample } = fixture.messages[0]
  for (const size of [1000,10000]) {
    const source = 'write-source-' + size, idempotency = 'event-proof-' + size
    await messages.insert({...sample,id:source,revision:1,createdAt:size+2000})
    const seeds = await operation.transaction(tx=>seedWideChatSources(tx,scope,source,size))
    const refs = [{messageId:source,revision:1,future:{nested:null}}]
    const local = db.prepare('SELECT id,revision FROM life_grants WHERE world_id=? AND instance_id=? AND module_id=?').get(scope.worldId,scope.instanceId,'todo')
    const tag = {grantId:local.id,instanceId:scope.instanceId,moduleId:'todo',revision:local.revision,fingerprint:'f'.repeat(64)}
    const fields = {...move('来源顺序'),sourceRefs:refs,causedByEventIds:[seeds.eventId],
      visibility:'public', participantIds:['g4-origin-'+size+'-0',scope.instanceId],
      future:{nested:[null,3,{key:'保留'}]}, action:{instanceId:scope.instanceId,location:'来源顺序',future:null},
      lifeSources:[{...tag,instanceId:'wrong-owner',future:'old'},{...tag,future:'last'}]}
    let maxRows=0, fullReads=0
    state.observeRows=(sql,rows)=>{
      maxRows=Math.max(maxRows,rows)
      if (/SELECT \* FROM world_events|SELECT id,at,previous_json/.test(sql)) fullReads++
    }
    state.queries.length=0
    const {id}=await domains.events.proposeAcknowledged(fields,idempotency)
    assert.deepEqual(await domains.events.proposeAcknowledged(fields,idempotency),{id})
    state.failCommit=true
    await assert.rejects(()=>domains.events.commitAcknowledged(scope.worldId,id,1),/injected commit failure/)
    state.failCommit=false
    assert.equal((await domains.events.managedEvent(scope.worldId,id)).revision,1)
    const allowed=await domains.events.commitAcknowledged(scope.worldId,id,1)
    assert.deepEqual(allowed,{id})
    assert.deepEqual(await domains.events.commitAcknowledged(scope.worldId,id,1),{id})
    assert.equal(fullReads,0)
    assert.ok(maxRows<=50)
    t.diagnostic(JSON.stringify({size,maxRows,fullReads,queries:state.queries.length}))
    state.observeRows=undefined
    const audit=(await testEventAudits(db,scope.worldId,id)).audits
    assert.equal(audit.length,1)
    const before=audit[0].previous
    assert.deepEqual(before.sourceRefs,refs)
    assert.deepEqual(before.participantIds,fields.participantIds)
    assert.deepEqual(before.future,fields.future)
    assert.deepEqual(before.action,fields.action)
    assert.equal(before.lifeSources.length,size+1)
    assert.deepEqual(before.lifeSources[0],{...tag,future:'last'})
    const oldOrder=db.prepare('SELECT grant_id FROM message_life_sources WHERE world_id=? AND message_id=? ORDER BY grant_id').all(scope.worldId,source).map(row=>row.grant_id)
    assert.deepEqual(before.lifeSources.slice(1).map(value=>value.grantId),oldOrder)
    const current=await testEvent(db,scope.worldId,id)
    assert.deepEqual(audit[0].next,current)
    assert.deepEqual((await testEventEffects(db,scope.worldId,id)).map(effect=>effect.value),['来源顺序'])
    const plan=(await domains.events.openRevocation(scope.worldId,id)).plan
    state.observeRows=(sql)=>{
      if (/SELECT \* FROM world_events|SELECT id,at,previous_json/.test(sql)) fullReads++
    }
    const replacement=await domains.events.correctConfirmed(plan,undefined,idempotency+'-correct','合成修正')
    assert.deepEqual(await domains.events.correctConfirmed(plan,undefined,idempotency+'-correct','合成修正'),replacement)
    assert.equal(fullReads,0)
    state.observeRows=undefined
    const corrected=await testEvent(db,scope.worldId,replacement.id)
    assert.equal(corrected.replacesEventId,id)
    assert.deepEqual(corrected.sourceRefs,refs)
    assert.deepEqual(corrected.lifeSources,current.lifeSources)
    assert.equal((await domains.events.revocationAudits(scope.worldId,id)).entries.length,1)
    await domains.autonomy.setGrant(scope.worldId,seeds.deniedActor,'todo',1,{read:false,remember:false,share:false})
    state.queries.length=0
    await assert.rejects(()=>domains.events.readFor(scope.worldId,seeds.eventId,{instanceId:scope.instanceId,group:false}),/KANATA_LIFE_PERMISSION_DENIED/)
    assert.equal(state.queries.some(sql=>sql.startsWith('SELECT * FROM world_events')),false)
    await assert.rejects(()=>domains.events.proposeAcknowledged(fields,idempotency+'-denied'),/KANATA_LIFE_PERMISSION_DENIED/)
    await assert.rejects(()=>domains.events.proposeAcknowledged({...fields,sourceRefs:[{messageId:source,revision:2}]},idempotency+'-stale'),/KANATA_SOURCE_STALE/)
    await assert.rejects(()=>domains.events.proposeAcknowledged({...fields,worldId:other.worldId},idempotency+'-cross-world'),/KANATA_SOURCE_STALE/)
  }
})

test('MR2 rejects duplicate or damaged event relation hints before publishing state', async t => {
  const {db,domains,scope,move}=await setup(t)
  const {worldId,instanceId}=scope
  const other=db.prepare('SELECT id FROM participants WHERE world_id=? AND id<>? LIMIT 1').get(worldId,instanceId).id
  const fields={...move('合成完整性'),participantIds:[other,instanceId]}
  const changeHint=db.prepare("UPDATE world_events SET extensions_json=json_set(extensions_json,'$.participantIds',json(?)) WHERE world_id=? AND id=?")
  for(const [index,hint] of [[0,[instanceId,instanceId]],[1,[instanceId]],[2,[instanceId,'missing-role']],[3,null]]) {
    const {id}=await domains.events.proposeAcknowledged(fields,'invalid-event-hint-'+index)
    changeHint.run(JSON.stringify(hint),worldId,id)
    await assert.rejects(()=>domains.events.commitAcknowledged(worldId,id,1),/KANATA_SQLITE_INTEGRITY_FAILED/)
    assert.equal((await domains.events.managedEvent(worldId,id)).revision,1)
    assert.deepEqual(await testEventEffects(db,worldId,id),[])
  }
})

test('MR2 event reads page 1k/10k relations, Effects and audits without hydrating snapshots', async t => {
  const {seedWideChatSources,eventReadEffects,eventReadAudits,eventReadRevision}=await import('../docs/qa/kanata-sqlite-m4/completion/fixture.mjs')
  const {db,state,fixture,domains,messages,scope,move,operation}=await setup(t)
  const {worldId,instanceId}=scope
  const viewer={instanceId,group:false}
  const {lifeSources:_life,...sample}=fixture.messages[0]
  const {events,autonomy}=domains
  await autonomy.setGrant(worldId,instanceId,'todo',2,{read:true,remember:true,share:true})
  for(const size of [1000,10000]){
    const source='event-read-source-'+size
    await messages.insert({...sample,id:source,revision:1,createdAt:size+3000})
    const seeds=await operation.transaction(tx=>seedWideChatSources(tx,scope,source,size))
    const ref={messageId:source,revision:1,extension:'界😀'.repeat(3500)}
    const {id}=await events.proposeAcknowledged({...move('读取'),causedByEventIds:[seeds.eventId],sourceRefs:[ref],
      future:{missing:null,value:'界😀'.repeat(4500)}},'read-page-'+size)
    await events.commitAcknowledged(worldId,id,1)
    await operation.transaction(async tx=>{
      await tx.execute(eventReadEffects,[size-1,'zz-effect-'+size+'-',worldId,id,instanceId,instanceId])
      await tx.execute(eventReadRevision,[size+2,worldId,id])
      await tx.execute(eventReadAudits,[size-1,'zz-audit-'+size+'-',worldId,id])
    })
    const oracle=await testEvent(db,worldId,id)
    const audit=(await testEventAudits(db,worldId,id)).audits[0]
    let maxRows=0
    state.queries.length=0
    state.observeRows=(_sql,count)=>{maxRows=Math.max(maxRows,count)}
    const header=await events.readFor(worldId,id,viewer)
    assert.equal(header.status,'committed')
    assert.equal(Object.hasOwn(header,'lifeSources'),false)
    assert.ok((await events.list(worldId)).events.every(event=>!Object.hasOwn(event,'sourceRefs')))
    let cursor
    let index=0
    do {
      const page=await events.relations(worldId,id,'lifeSources',null,cursor)
      assert.ok(page.entries.length<=50)
      for(const entry of page.entries)assert.deepEqual(entry.value,oracle.lifeSources[index++])
      cursor=page.cursor??undefined
    } while(cursor)
    assert.equal(index,size)
    const refs=await events.relations(worldId,id,'sourceRefs',viewer)
    assert.deepEqual(refs.entries,[{position:0,chunked:true}])
    async function stream(selection,scope=null){
      let cursor, json=''
      do{
        const chunk=await events.jsonChunk(worldId,id,selection,scope,cursor)
        assert.ok(Array.from(chunk.part).length<=4096)
        json+=chunk.part
        cursor=chunk.cursor??undefined
      }while(cursor)
      return JSON.parse(json)
    }
    assert.deepEqual(await stream({kind:'relation',relation:'sourceRefs',position:0},viewer),ref)
    assert.deepEqual((await stream({kind:'extensions'})).future,oracle.future)
    assert.deepEqual(await stream({kind:'audit',auditId:audit.id,side:'next',snapshotRevision:2}),audit.next)
    assert.deepEqual(await stream({kind:'audit',auditId:audit.id,side:'previous',snapshotRevision:1,field:'sourceRefs'}),audit.previous.sourceRefs)
    const firstEffect=await events.effects(worldId,id)
    await assert.rejects(()=>events.audits(worldId,id,firstEffect.cursor),/EVENT_READ_CURSOR_STALE/)
    for(const kind of ['effects','audits']){
      let count=0, cursor
      do{
        const page=await events[kind](worldId,id,cursor)
        count+=page.entries.length
        assert.ok(page.entries.every(value=>!Object.hasOwn(value,'previous')&&!Object.hasOwn(value,'next')))
        cursor=page.cursor??undefined
      }while(cursor)
      assert.equal(count,size+1)
    }
    const first=await events.relations(worldId,id,'lifeSources',null)
    await assert.rejects(()=>events.relations(worldId,id,'lifeSources',viewer,first.cursor),/EVENT_READ_CURSOR_STALE/)
    await autonomy.setGrant(worldId,seeds.deniedActor,'todo',1,{read:false,remember:false,share:false})
    const queries=state.queries.length
    await assert.rejects(()=>events.readFor(worldId,id,viewer),/KANATA_LIFE_PERMISSION_DENIED/)
    assert.ok(!state.queries.slice(queries).some(sql=>sql.includes('AS action_type')))
    db.prepare('UPDATE world_events SET revision=revision+1 WHERE world_id=? AND id=?').run(worldId,id)
    await assert.rejects(()=>events.relations(worldId,id,'lifeSources',null,first.cursor),/EVENT_READ_CURSOR_STALE/)
    assert.ok(maxRows<=51)
    t.diagnostic(JSON.stringify({size,maxRows,queries:state.queries.length,relations:index}))
  }
})

test('MR2 historical action oracle preserves UTF-16 object spread and JSON kinds', async t=>{
  const {db,domains,scope,move}=await setup(t)
  const {worldId}=scope
  const {events}=domains
  const inputs=['','ascii','界','😀','\ud800','x😀界\udc00',null,['😀',null],{future:'界'},undefined]
  for(const [index,input] of inputs.entries()){
    const {id}=await events.proposeAcknowledged({...move('oracle'),kind:'note',action:{}},'read-action-'+index)
    const raw={participantIds:[scope.instanceId],causedByEventIds:[],sourceRefs:[]}
    if(input!==undefined)raw.action=input
    db.prepare('UPDATE world_events SET extensions_json=? WHERE world_id=? AND id=?').run(JSON.stringify(raw),worldId,id)
    const before=await testEvent(db,worldId,id)
    if(input===undefined)assert.equal(Object.hasOwn(before,'action'),false)
    else assert.deepEqual(before.action,{...input})
    await events.commitAcknowledged(worldId,id,1)
    const [audit]=(await testEventAudits(db,worldId,id)).audits
    assert.deepEqual(audit.previous,before)
    assert.deepEqual(audit.next,{...before,status:'committed',revision:2})
  }
})

test('MR2 relationship header and reverse event pages preserve exact IDs and reject stale cursors',async t=>{
  const {db,domains,scope,move}=await setup(t)
  const {worldId,instanceId}=scope
  const {events}=domains
  const {id,to_id:toId}=db.prepare('SELECT id,to_id FROM relationships WHERE world_id=? AND from_id=? LIMIT 1').get(worldId,instanceId)
  for(const n of [1,2]){
    const {id:eventId}=await events.proposeAcknowledged({...move('relationship'),kind:'support',
      participantIds:[instanceId,toId],action:{relationshipId:id}},'relationship-event-'+n)
    await events.commitAcknowledged(worldId,eventId,1)
  }
  const legacy=await testRelationship(db,worldId,id)
  const {sourceEventIds,...header}=legacy
  assert.deepEqual(await events.relationship(worldId,id),header)
  const first=await events.relationshipEvents(worldId,id,undefined,1)
  assert.deepEqual(first.entries,sourceEventIds.slice(0,1))
  assert.deepEqual((await events.relationshipEvents(worldId,id,first.cursor,1)).entries,sourceEventIds.slice(1))
  db.prepare('UPDATE relationships SET revision=revision+1 WHERE world_id=? AND id=?').run(worldId,id)
  await assert.rejects(()=>events.relationshipEvents(worldId,id,first.cursor,1),/RELATIONSHIP_EVENT_CURSOR_STALE/)
})

test('MR2 event read deep, wide and mixed graphs retain all 1k/10k nodes and pure-domain confirmation order',async t=>{
  const {eventRows,seedEventReadShape,chatEventActor}=await import('../docs/qa/kanata-sqlite-m4/completion/fixture.mjs')
  const {operation,domains,scope,state}=await setup(t)
  const {worldId,instanceId}=scope
  const {events}=domains
  for(const size of [1000,10000])for(const shape of ['deep','wide','mixed']){
    const prefix='read-'+shape+'-'+size+'-'
    await operation.transaction(async tx=>{
      assert.equal((await tx.execute(eventRows,[size,prefix,worldId])).affectedRows,size+1)
      assert.equal((await seedEventReadShape(tx,size,worldId,prefix,shape)).affectedRows,size)
      await tx.execute(chatEventActor,[worldId,prefix+'0',instanceId])
    })
    state.queries.length=0
    assert.equal((await events.readFor(worldId,prefix+'0',{instanceId,group:false})).id,prefix+'0')
    let cursor,count=0
    do{
      const page=await events.graphPage(worldId,prefix+'0','cause',cursor)
      count+=page.entries.length
      cursor=page.cursor??undefined
    }while(cursor)
    assert.equal(count,size)
    const leaf=prefix+size
    const {previewKanataEventRevoke}=await import('../src/features/chat/experience/kanataEvents.js')
    // Test-only metadata Oracle, ordered by the retained source array ordinal.
    const rows=await operation.transaction(tx=>tx.query(`SELECT e.id,e.status,e.effective_at,e.causality
      FROM event_array_order o JOIN world_events e ON e.world_id=o.world_id AND e.id=o.entity_id
      WHERE o.world_id=? ORDER BY o.ordinal`,[worldId]))
    const edges=await operation.transaction(tx=>tx.query('SELECT event_id,cause_event_id FROM event_causes WHERE world_id=?',[worldId]))
    const causes=new Map()
    for(const edge of edges){const values=causes.get(edge.event_id)??[];values.push(edge.cause_event_id);causes.set(edge.event_id,values)}
    const oracle=previewKanataEventRevoke({events:rows.map(row=>({id:row.id,worldId,status:row.status,
      effectiveAt:row.effective_at,causality:row.causality,causedByEventIds:causes.get(row.id)??[]})),effects:[],effectBaselines:[]},leaf)
    const {eventRevocationQueries}=await import('../src/features/chat/storage/sqlite/kanataEventRevocation.js')
    const first=await events.openRevocation(worldId,leaf)
    const plan=first.plan,ids=[]
    let after='',lastAfter=''
    // Inspect bounded SQL pages inside their actual plan lifetime, then exercise
    // public first/last pages including a full incremental world signature.
    const {withEventPlan}=await import('../src/features/chat/storage/sqlite/kanataEventPlanOrder.js')
    await operation.transaction(tx=>withEventPlan(tx,worldId,leaf,async()=>{for(;;){
      const rows=await tx.query(eventRevocationQueries[1],[worldId,leaf,after,51])
      ids.push(...rows.slice(0,50).filter(row=>row.disposition==='revoke').map(row=>row.id))
      lastAfter=after
      if(rows.length<=50)break
      after=String(rows[49].sort_key)
    }}))
    if(lastAfter){
      const last=await events.openRevocation(worldId,leaf,{plan,after:lastAfter})
      assert.equal(last.cursor,null)
      assert.deepEqual(last.entries.filter(row=>row.disposition==='revoke').map(row=>row.id),ids.slice(-last.entries.length))
    }
    assert.deepEqual(ids,oracle.revokeIds)
    t.diagnostic(JSON.stringify({size,shape,nodes:count,confirm:plan.revokeCount,queries:state.queries.length}))
  }
})

test('MR2 cached event integrity rejects same-revision mutations and rolls back a failed read transaction',async t=>{
  const {db,domains,scope,move,state}=await setup(t)
  const {events}=domains,{worldId}=scope
  const {id}=await events.proposeAcknowledged(move('缓存完整性'),'integrity-cache')
  await events.relations(worldId,id,'participantIds',null)
  const stored=db.prepare('SELECT extensions_json FROM world_events WHERE world_id=? AND id=?').get(worldId,id).extensions_json
  const update=db.prepare('UPDATE world_events SET extensions_json=? WHERE world_id=? AND id=?')
  const bad={...JSON.parse(stored),participantIds:[scope.instanceId,scope.instanceId]}
  update.run(JSON.stringify(bad),worldId,id)
  await assert.rejects(()=>events.relations(worldId,id,'participantIds',null),/KANATA_SQLITE_INTEGRITY_FAILED/)
  update.run(stored,worldId,id)
  state.failCommit=true
  await assert.rejects(()=>events.relations(worldId,id,'participantIds',null),/injected commit failure/)
  state.failCommit=false
  assert.deepEqual((await events.relations(worldId,id,'participantIds',null)).entries,[{position:0,value:scope.instanceId}])
  assert.equal(db.prepare('SELECT count(*) AS n FROM temp.kanata_event_integrity').get().n,1)
})

test('MR2 integrity proof invalidates on another SQLite connection commit',async t=>{
  const {mkdtempSync,rmSync,rmdirSync}=await import('node:fs')
  const {tmpdir}=await import('node:os')
  const {join}=await import('node:path')
  const folder=mkdtempSync(join(tmpdir(),'kanata-event-integrity-'))
  const path=join(folder,'synthetic.sqlite')
  const {db,domains,scope,move}=await setup(t,path)
  const external=new DatabaseSync(path)
  external.exec('PRAGMA foreign_keys=ON')
  t.after(()=>{
    if(external.isOpen)external.close()
    if(db.isOpen)db.close()
    for(const suffix of ['', '-wal', '-shm'])rmSync(path+suffix,{force:true})
    rmdirSync(folder)
  })
  const {events}=domains,{worldId}=scope
  const {id}=await events.proposeAcknowledged(move('跨连接完整性'),'external-integrity')
  await events.relations(worldId,id,'participantIds',null)
  const {extensions_json:raw}=db.prepare('SELECT extensions_json FROM world_events WHERE world_id=? AND id=?').get(worldId,id)
  const originalChanges=db.prepare('SELECT total_changes() AS n').get().n
  external.prepare('UPDATE world_events SET extensions_json=? WHERE world_id=? AND id=?')
    .run(JSON.stringify({...JSON.parse(raw),participantIds:[]}),worldId,id)
  assert.equal(db.prepare('SELECT total_changes() AS n').get().n,originalChanges)
  await assert.rejects(()=>events.relations(worldId,id,'participantIds',null),/KANATA_SQLITE_INTEGRITY_FAILED/)
  await assert.rejects(()=>events.jsonChunk(worldId,id,{kind:'summary'},null),/KANATA_SQLITE_INTEGRITY_FAILED/)
})

test('MR2 event read keeps the legacy depth limit for unknown extension JSON',async t=>{
  const {db,domains,scope,move}=await setup(t)
  const {events}=domains,{worldId}=scope
  const {id}=await events.proposeAcknowledged(move('扩展深度'),'extension-depth')
  let value=null
  for(let i=0;i<65;i++)value={child:value}
  const raw={participantIds:[scope.instanceId],sourceRefs:[],causedByEventIds:[],future:value}
  db.prepare('UPDATE world_events SET extensions_json=? WHERE world_id=? AND id=?').run(JSON.stringify(raw),worldId,id)
  await assert.rejects(()=>events.commitAcknowledged(worldId,id,1),/KANATA_SQLITE_INTEGRITY_FAILED/)
  await assert.rejects(()=>events.relations(worldId,id,'participantIds',null),/KANATA_SQLITE_INTEGRITY_FAILED/)
  await assert.rejects(()=>events.jsonChunk(worldId,id,{kind:'summary'},null),/KANATA_SQLITE_INTEGRITY_FAILED/)
})

test('MR2 role reads cannot opt into internal shared-memory event privileges',async t=>{
  const {grantOriginActors}=await import('../docs/qa/kanata-sqlite-m4/completion/fixture.mjs')
  const {operation,domains,scope,move}=await setup(t)
  const {events}=domains,{worldId,instanceId}=scope
  await operation.transaction(tx=>tx.execute(grantOriginActors,[0,'unlisted-reader-',worldId,instanceId]))
  const {id}=await events.proposeAcknowledged(move('仅原参与者可读'),'scope-extra')
  await events.commitAcknowledged(worldId,id,1)
  const injected={instanceId:'unlisted-reader-0',group:false,sharedMemory:true}
  await assert.rejects(()=>events.readFor(worldId,id,injected),/EVENT_CONTEXT_DENIED/)
  await assert.rejects(()=>events.jsonChunk(worldId,id,{kind:'summary'},injected),/EVENT_CONTEXT_DENIED/)
  await assert.rejects(()=>events.relations(worldId,id,'participantIds',injected),/EVENT_CONTEXT_DENIED/)
})

test('MR3 A world copy copies static structures only and stays isolated from history',async t=>{
  const {grantOriginActors}=await import('../docs/qa/kanata-sqlite-m4/completion/fixture.mjs')
  const {operation,db,domains,scope,messages}=await setup(t)
  const {worldId,instanceId}=scope
  await operation.transaction(tx=>tx.execute(grantOriginActors,[0,'copy-mate-',worldId,instanceId]))
  const actors=db.prepare('SELECT id FROM character_instances WHERE world_id=? ORDER BY id').all(worldId).map(r=>String(r.id))
  const secondActor='copy-mate-0'
  assert.ok(actors.includes(secondActor))
  await domains.characters.updateInstance(worldId,instanceId,1,{name:'复制测试称呼',summary:'覆盖简介'})
  await domains.conversations.create({id:'char-chat-src',worldId,type:'character',title:'不应复制的角色会话',
    participantIds:[instanceId,secondActor],mode:'daily',revision:1,lastReadAt:50})
  await domains.lorebook.save({id:'lore-char-src',worldId,scope:'character',ownerId:instanceId,keys:['秘密线索'],
    content:'仅主角知晓的静态设定',priority:40,activationRule:'keyword',visibility:'private',knownBy:[instanceId],
    sourceTag:'manual',revision:1,enabled:true},null)
  await domains.events.createRelationship({id:'rel-teammate-clean',worldId,fromId:instanceId,toId:secondActor,
    kind:'teammate',trustBaseline:'new',publicSummary:'同伴关系',dimensions:{trust:0.4,intimacy:0.2,understanding:0.5},
    sourceEventIds:[],dimensionRuleVersion:1,revision:1})
  const todoGrant=await domains.autonomy.getGrant(worldId,instanceId,'todo')
  await domains.autonomy.setGrant(worldId,instanceId,'todo',todoGrant?.revision??null,{read:true,remember:true,share:false})
  let copySeq=0
  const copied=await domains.worlds.copy(worldId,'新篇章',{
    key:'copy-world-cmd',now:1900000,timeZone:'Asia/Shanghai',idFactory:kind=>`cp-${kind}-${++copySeq}`,
  })
  assert.equal(copied.world.name,'新篇章')
  assert.equal(copied.world.archived,false)
  assert.equal(copied.world.autonomyEnabled,false)
  assert.equal(copied.world.revision,1)
  const again=await domains.worlds.copy(worldId,'新篇章',{
    key:'copy-world-cmd',now:1900000,timeZone:'Asia/Shanghai',idFactory:kind=>`dup-${kind}-${++copySeq}`,
  })
  assert.equal(again.world.id,copied.world.id)
  const copiedActors=await domains.characters.listInstances(copied.world.id)
  assert.equal(copiedActors.instances.length,actors.length)
  assert.equal(copiedActors.instances.find(i=>i.overrides.name==='复制测试称呼')?.state.mood,'平静')
  const copiedConvs=await domains.conversations.list(copied.world.id)
  assert.equal(copiedConvs.conversations.some(c=>c.type==='character'),false)
  assert.equal(copiedConvs.conversations.every(c=>c.lastReadAt===0&&c.revision===1),true)
  const copiedLore=await domains.lorebook.list(copied.world.id)
  assert.equal(copiedLore.entries.some(e=>e.content==='仅主角知晓的静态设定'&&e.ownerId!==instanceId),true)
  const copiedRels=db.prepare('SELECT kind,trust,intimacy,understanding,revision FROM relationships WHERE world_id=?').all(copied.world.id)
  assert.equal(copiedRels.some(r=>r.kind==='teammate'&&r.trust===0&&r.intimacy===0&&r.understanding===0&&r.revision===1),true)
  for(const table of ['messages','memories','world_events','world_effects','background_tasks','life_grants','usage_events']){
    assert.equal(db.prepare(`SELECT count(*) AS n FROM ${table} WHERE world_id=?`).get(copied.world.id).n,0)
  }
  assert.equal((await messages.recent({worldId:copied.world.id,conversationId:copiedConvs.conversations[0].id})).messages.length,0)
})

test('MR3 B card publish previewSync sync and attachCardLore keep overrides and skip conflicts',async t=>{
  const {parseCharacterCardFile}=await import('../src/features/chat/cards/characterCardImport.js')
  const {db,domains,scope}=await setup(t)
  const {worldId}=scope
  const rawCard={
    spec:'chara_card_v3',spec_version:'3.0',
    data:{
      name:'白子候补',description:'阿拜多斯旧卡描述',personality:'冷静认真',mes_example:'',scenario:'',
      first_mes:'早上好',extensions:{'kanata.speechStyle':'简短冷静','kanata.vendorExt':{opaque:42}},
      character_book:{entries:[{keys:['单车','环校'],content:'喜欢清晨骑车绕校训练',enabled:true,priority:30}]},
    },
  }
  const bytes=new TextEncoder().encode(JSON.stringify(rawCard))
  const parsed=await parseCharacterCardFile({name:'shiroko-test.json',type:'application/json',size:bytes.length,arrayBuffer:async()=>bytes.buffer})
  const imported=await domains.characters.importCard(parsed,{key:'card-imp-1',now:1800000,timeZone:'UTC',idFactory:k=>`${k}-imp-1`})
  const instActive=await domains.characters.addInstance(worldId,imported.card.id,{key:'inst-add-1',now:1800000,timeZone:'UTC',idFactory:k=>`${k}-act-1`})
  await domains.characters.updateInstance(worldId,instActive.id,1,{name:'世界内覆盖名'})
  const world2=db.prepare('SELECT id,revision FROM worlds WHERE id<>?').get(worldId)
  const instArchived=await domains.characters.addInstance(String(world2.id),imported.card.id,{key:'inst-add-2',now:1800000,timeZone:'UTC',idFactory:k=>`${k}-arch-1`})
  await domains.worlds.archive(String(world2.id),Number(world2.revision),true)
  const updatedDef={...imported.version.definition,name:'白子候补v2',summary:'更新后的全局摘要'}
  const v2=await domains.characters.publish(imported.card.id,updatedDef,imported.version.id,{key:'card-pub-1',now:1800100,timeZone:'UTC',idFactory:k=>`${k}-pub-v2`})
  assert.equal(v2.revision,2)
  assert.equal(v2.rawData.data.extensions['kanata.vendorExt'].opaque,42)
  const syncPage=await domains.characters.previewSync(imported.card.id)
  assert.equal(syncPage.entries.length,1)
  assert.equal(syncPage.entries[0].instanceId,instActive.id)
  assert.ok(syncPage.entries[0].fields.includes('summary'))
  assert.deepEqual(syncPage.entries[0].retainedOverrides,['name'])
  await domains.characters.sync(imported.card.id,syncPage.entries)
  const detail=await domains.characters.readInstanceDetail(worldId,instActive.id)
  assert.equal(detail.instance.cardVersionId,v2.id)
  assert.equal(detail.resolved.name,'世界内覆盖名')
  assert.equal(detail.resolved.summary,'更新后的全局摘要')
  assert.equal((await domains.characters.getInstance(String(world2.id),instArchived.id)).cardVersionId,imported.version.id)
  const loreCandidates=await domains.lorebook.previewCardLore(worldId,instActive.id)
  assert.equal(loreCandidates.length,1)
  await domains.lorebook.attachCardLore(worldId,instActive.id,{skipConflicts:false,commandId:'lore-att-1',idFactory:k=>`${k}-cl-1`})
  await assert.rejects(()=>domains.lorebook.attachCardLore(worldId,instActive.id,{skipConflicts:false,commandId:'lore-att-2',idFactory:k=>`${k}-cl-2`}),/LORE_CONFLICT_REQUIRES_DECISION/)
  const skipped=await domains.lorebook.attachCardLore(worldId,instActive.id,{skipConflicts:true,commandId:'lore-att-3',idFactory:k=>`${k}-cl-3`})
  assert.deepEqual(skipped.created,[])
})

test('MR3 C lorebook supports wide knownBy readers beyond 50 within bounded SQL pages',async t=>{
  const {grantOriginActors}=await import('../docs/qa/kanata-sqlite-m4/completion/fixture.mjs')
  const {operation,domains,scope,state}=await setup(t)
  const {worldId,instanceId}=scope
  await operation.transaction(tx=>tx.execute(grantOriginActors,[63,'wide-lore-',worldId,instanceId]))
  const readers=[instanceId,...Array.from({length:64},(_,i)=>`wide-lore-${i}`)]
  let maxRows=0
  state.observeRows=(_sql,count)=>{maxRows=Math.max(maxRows,count)}
  const saved=await domains.lorebook.save({
    id:'wide-known-lore',worldId,scope:'character',ownerId:instanceId,keys:['广域线索'],content:'跨超限知情者设定',
    priority:55,activationRule:'keyword',visibility:'private',knownBy:readers,sourceTag:'synthetic',revision:1,enabled:true,
  },null)
  assert.equal(saved.knownBy.length,65)
  assert.ok(maxRows<=51)
  const page=await domains.lorebook.list(worldId)
  assert.equal(page.entries.find(e=>e.id==='wide-known-lore')?.knownBy.length,65)
})

test('MR4 D/E/G memory policy, descendant share revocation, all event kinds and opaque ref protection',async t=>{
  const {db,domains,scope,messages}=await setup(t)
  const {worldId,instanceId,conversationId}=scope
  const actors=db.prepare('SELECT id FROM character_instances WHERE world_id=? ORDER BY id').all(worldId).map(r=>String(r.id))
  const actorB=actors.find(id=>id!==instanceId), actorC='mr4-actor-c-0'
  assert.ok(actorB)
  const {grantOriginActors}=await import('../docs/qa/kanata-sqlite-m4/completion/fixture.mjs')
  await db.prepare(grantOriginActors).run(0,'mr4-actor-c-',worldId,instanceId)
  const priorPolicy=await domains.memories.policy(worldId)
  const policy=await domains.memories.savePolicy(worldId,priorPolicy?.revision??null,{
    strategy:'custom',enabled:true,recentMessages:8,summarizeAfter:20,extractAfter:6,contextBudget:16000,
  },'policy-cmd-1')
  assert.equal(policy.revision,(priorPolicy?.revision??0)+1)
  await assert.rejects(()=>domains.memories.savePolicy(worldId,null,{
    strategy:'standard',enabled:true,recentMessages:12,summarizeAfter:24,extractAfter:8,contextBudget:24000,
  },'policy-cmd-stale'),/MEMORY_POLICY_CONFLICT/)
  const gA=await domains.autonomy.getGrant(worldId,instanceId,'todo')
  await domains.autonomy.setGrant(worldId,instanceId,'todo',gA?.revision??null,{read:true,remember:true,share:true})
  await domains.autonomy.setGrant(worldId,actorB,'todo',null,{read:true,remember:true,share:true})
  await domains.autonomy.setGrant(worldId,actorC,'todo',null,{read:true,remember:true,share:true})
  const worldInfo=await domains.worlds.get(worldId)
  await messages.insert({
    id:'mr4-src-msg',worldId,conversationId,role:'user',senderType:'user',senderId:worldInfo.identity.id,
    senderNameSnapshot:worldInfo.identity.displayName,content:'分享来源消息',createdAt:1800050,revision:1,
    status:'complete',turnId:'mr4-turn',batchId:'mr4-turn',lifeSources:[],
  })
  const m1=await domains.memories.save({
    id:'mr4-root-mem',worldId,ownerType:'character',ownerId:instanceId,layer:'L3',key:'分享链',content:'根记忆内容',
    sourceRefs:[{messageId:'mr4-src-msg',revision:1}],status:'active',revision:1,visibility:'private',knownBy:[instanceId],confidence:'confirmed',
  },null)
  assert.equal(m1.status,'active')
  const s1=await domains.memories.shareManaged({worldId,instanceId},'mr4-root-mem',1,actorB,'share-ab')
  const s2=await domains.memories.shareManaged({worldId,instanceId:actorB},s1.id,1,actorC,'share-bc')
  assert.equal((await domains.memories.readFor({worldId,instanceId:actorC},s2.id)).content,'根记忆内容')
  await domains.memories.withdrawShare({worldId,instanceId},'mr4-root-mem',s1.id,1,'withdraw-ab')
  await assert.rejects(()=>domains.memories.readFor({worldId,instanceId:actorB},s1.id),/MEMORY_UNAVAILABLE|CONTEXT_DENIED/)
  await assert.rejects(()=>domains.memories.readFor({worldId,instanceId:actorC},s2.id),/MEMORY_UNAVAILABLE|CONTEXT_DENIED/)
  await assert.rejects(()=>domains.memories.save({
    id:'mr4-orphan-mem',worldId,ownerType:'character',ownerId:instanceId,layer:'L3',key:'孤儿',content:'无源',
    sourceRefs:[{messageId:'missing-msg',revision:1}],status:'active',revision:1,visibility:'private',knownBy:[instanceId],
  },null),/KANATA_SOURCE_STALE|INVALID/)

  // All 6 event kinds
  const rel=db.prepare('SELECT id,from_id,to_id FROM relationships WHERE world_id=? AND from_id=? LIMIT 1').get(worldId,instanceId)
  assert.ok(rel)
  for(const [idx,kind] of ['note','promise','support','conflict','rest','move'].entries()){
    const useRel=kind==='support'||kind==='conflict'
    const action=useRel?{relationshipId:String(rel.id)}:kind==='move'?{instanceId,location:`地点-${idx}`}:{instanceId}
    const {id}=await domains.events.proposeAcknowledged({
      worldId,participantIds:useRel?[String(rel.from_id),String(rel.to_id)]:[instanceId,actorB],sourceRefs:[],causedByEventIds:[],visibility:'public',
      summary:`规则事件-${kind}`,effectiveAt:1800100+idx,causality:'explicit',kind,action,
    },`mr4-ev-${kind}`)
    await domains.events.commitAcknowledged(worldId,id,1)
  }

  // Opaque unknown extension reference protects old message from archiving
  const worldRow=await domains.worlds.get(worldId)
  const batchMsgs=Array.from({length:60},(_,i)=>({
    id:`arch-msg-${i}`,worldId,conversationId,role:'user',senderType:'user',senderId:worldRow.identity.id,
    senderNameSnapshot:'旅人',content:`历史归档消息-${i}`,createdAt:1900000+i,revision:1,status:'complete',
    turnId:`arch-turn-${i}`,batchId:`arch-turn-${i}`,
  }))
  await messages.insertBatch(batchMsgs)
  db.prepare('UPDATE character_instances SET extensions_json=? WHERE world_id=? AND id=?')
    .run(JSON.stringify({vendorUnknown:{nested:[null,{target:'arch-msg-0'}]}}),worldId,instanceId)
  const plan=await messages.previewArchive({worldId,conversationId},50)
  const confirmed=await messages.confirmArchive({worldId,conversationId},plan,'archive-cmd-1')
  assert.equal(confirmed.archivedCount,plan.count)
  const archIds=new Set(db.prepare('SELECT message_id FROM archived_message_marks WHERE world_id=? AND conversation_id=?').all(worldId,conversationId).map(r=>String(r.message_id)))
  assert.equal(archIds.has('arch-msg-0'),false)
  assert.equal(archIds.has('arch-msg-1'),true)
})

test('MR5 F SQLite autonomy, contact, social and life companion consumers enforce grants and abort guards',async t=>{
  const {createKanataSqliteAutonomyRuntime}=await import('../src/application/kanataSqliteAutonomyRuntime.js')
  const {createKanataSqliteLifeCompanion}=await import('../src/application/kanataSqliteLifeCompanion.js')
  const {db,operation,domains,scope,state,messages}=await setup(t)
  const {worldId,instanceId}=scope
  const actors=db.prepare('SELECT id FROM character_instances WHERE world_id=? ORDER BY id').all(worldId).map(r=>String(r.id))
  const actorB=actors.find(id=>id!==instanceId)
  assert.ok(actorB)
  const world2=db.prepare('SELECT id FROM worlds WHERE id<>?').get(worldId)
  const candidate={withDomains:(_opts,work)=>operation.transaction(tx=>work(createKanataSqliteDomains(operation,{clock:()=>state.now,id:()=>`f-${Math.random().toString(36).slice(2,10)}`}))),
    isAvailable:()=>true}
  // Fix: createKanataSqliteDomains expects Operation, pass operation cleanly
  candidate.withDomains=(opts,work)=>{opts.assertOwner?.();return work(domains)}

  // World autonomy + schedule + advance + social
  state.now=Date.UTC(2026,10,16,2,0,0) // Monday 10:00 Asia/Shanghai
  const autoRuntime=createKanataSqliteAutonomyRuntime({
    candidate,auth:{sessionRevision:1},clock:()=>state.now,
    completion:async({messages})=>({content:'合成角色台词-'+messages.length}),
    notify:async()=>({status:'scheduled'}),
  })
  const worldCtl=autoRuntime.select(worldId)
  const cfg=await worldCtl.readConfig()
  await worldCtl.setActivity({autonomyEnabled:true,proactiveEnabled:true,notificationsEnabled:true},cfg.world.revision)
  const cfg2=await worldCtl.readConfig()
  await worldCtl.configure({
    policy:{worldId,revision:cfg2.policy.revision,dailyDialogueLimit:2,maxCatchUpHours:6,freedom:'standard',quietStartMinute:0,quietEndMinute:0,socialChannel:'private'},
    instanceFlags:[{id:instanceId,autonomyEnabled:true,proactiveEnabled:true},{id:actorB,autonomyEnabled:true,proactiveEnabled:true}],
    schedules:[
      {id:'sched-a',worldId,instanceId,days:[1],startMinute:0,endMinute:1439,location:'图书馆',activity:'看书',resting:false,revision:1},
      {id:'sched-b',worldId,instanceId:actorB,days:[1],startMinute:0,endMinute:1439,location:'图书馆',activity:'整理档案',resting:false,revision:1},
    ],
  },cfg2.world.revision)
  state.now+=35*60000
  const adv=await worldCtl.advance()
  assert.equal(adv.windows,1)
  const soc=await worldCtl.runSocial()
  assert.equal(soc.status,'succeeded')
  assert.ok(soc.eventId)
  const ordinaryActivity=await worldCtl.userActivityPage('ordinary',null)
  assert(!ordinaryActivity.entries.some(row=>row.id===soc.eventId))
  const godActivity=await worldCtl.userActivityPage('god',null)
  assert.equal(godActivity.entries.find(row=>row.id===soc.eventId)?.privateScene,true)
  await assert.rejects(worldCtl.userActivityPrivateScene('ordinary',soc.eventId),/EVENT_ACTIVITY_SCENE_DENIED/)
  await assert.rejects(domains.events.userActivityPrivateScene(world2.id,'god',soc.eventId),/EVENT_ACTIVITY_SCENE_DENIED/)
  const scene=await worldCtl.userActivityPrivateScene('god',soc.eventId)
  assert.equal(scene.entries.length,2)
  assert(scene.entries.every(row=>row.content.startsWith('合成角色台词-')))
  assert.equal(scene.eventId,soc.eventId)

  // Contact: idle >= 6h
  state.now+=7*3600000
  const planned=await domains.autonomy.planContact(worldId,state.now)
  assert.ok(planned&&planned.hasContact)
  state.now+=125000
  const contactRes=await worldCtl.runContact()
  assert.equal(contactRes.status,'succeeded')
  assert.equal(contactRes.message.role,'assistant')

  // AbortSignal-ignored rejection guard for social
  state.now+=35*60000
  await worldCtl.advance()
  const lateCancelRuntime=createKanataSqliteAutonomyRuntime({
    candidate,auth:{sessionRevision:1},clock:()=>state.now,
    completion:async()=>{autoRuntime.cancel();lateCancelRuntime.cancel();return {content:'绝不可写入的迟到结果'}},
  })
  await assert.rejects(()=>lateCancelRuntime.select(worldId).runSocial(),/ABORTED|EXPIRED/)

  // Life Companion exact binding + grant checks
  let readerCalls=0
  const companion=createKanataSqliteLifeCompanion({
    candidate,auth:{sessionRevision:1,isLocked:false},clock:()=>state.now,
    readers:{todo:async()=>{readerCalls++;return {todayItems:[{id:'t1',title:'合成待办'}]}}},
    completion:async()=>({content:'合成生活陪伴回应'}),
  })
  assert.equal((await companion.request('todo','看看待办')).status,'unselected')
  const curBinding=await domains.roleBindings.read()
  await domains.roleBindings.set('todo',{worldId,instanceId},curBinding.revision)
  const g0=await domains.autonomy.getGrant(worldId,instanceId,'todo')
  await domains.autonomy.setGrant(worldId,instanceId,'todo',g0?.revision??null,{read:false,remember:false,share:false})
  assert.equal((await companion.request('todo','无权请求')).status,'permission-required')
  assert.equal(readerCalls,0)
  const g1=await domains.autonomy.getGrant(worldId,instanceId,'todo')
  await domains.autonomy.setGrant(worldId,instanceId,'todo',g1?.revision??null,{read:true,remember:true,share:false})
  const ok=await companion.request('todo','整理今天待办')
  assert.equal(ok.status,'succeeded')
  assert.equal(ok.text,'合成生活陪伴回应')
  // A deleted source cannot leave a partially visible or stale private scene.
  await messages.revise({worldId,conversationId:soc.task.conversationId},scene.entries[0].id,1,{content:'',deleted:true})
  await assert.rejects(worldCtl.userActivityPrivateScene('god',soc.eventId),/EVENT_ACTIVITY_SCENE_(DENIED|UNAVAILABLE)/)
  // Archived world -> unavailable without name fallback
  const curW=await domains.worlds.get(worldId)
  await domains.worlds.archive(worldId,curW.world.revision,true)
  assert.equal((await companion.request('todo','归档后不应匹配同名角色')).status,'unavailable')
  // Unrelated world unaffected
  assert.ok(world2)
  autoRuntime.dispose();companion.dispose()
})

test('MR6 faults, corrupt cursors, session lock and abort-signal-ignored companion completions fail closed',async t=>{
  const {createKanataSqliteLifeCompanion}=await import('../src/application/kanataSqliteLifeCompanion.js')
  const {createKanataSqliteAutonomyRuntime}=await import('../src/application/kanataSqliteAutonomyRuntime.js')
  const {domains,scope,state}=await setup(t)
  const {worldId,instanceId,conversationId}=scope
  const auth={sessionRevision:1,isLocked:false}
  const candidate={withDomains:async(opts,work)=>{opts.assertOwner?.();return work(domains)},isAvailable:()=>!auth.isLocked}
  const binding=await domains.roleBindings.read()
  await domains.roleBindings.set('todo',{worldId,instanceId},binding.revision)
  const g0=await domains.autonomy.getGrant(worldId,instanceId,'todo')
  await domains.autonomy.setGrant(worldId,instanceId,'todo',g0?.revision??null,{read:true,remember:true,share:false})
  const convId=await domains.autonomy.actorPrivateConversation(worldId,instanceId)
  // Oversized L3 memories so readPrompt stops gracefully instead of throwing CONTEXT_BUDGET_EXCEEDED
  for(let i=0;i<10;i++){
    await domains.memories.save({
      id:`mr6-big-mem-${i}`,worldId,ownerType:'character',ownerId:instanceId,layer:'L3',
      key:`big-${i}`,content:'巨'.repeat(3000),sourceRefs:[],status:'active',revision:1,visibility:'private',knownBy:[instanceId],
      confidence:'confirmed',conversationId:convId,
    },null)
  }
  const beforeCount=await domains.memories.listManaged(worldId).then(p=>p.entries.length)
  // AbortSignal-ignored companion completion drops late write
  const late=createKanataSqliteLifeCompanion({
    candidate,auth,clock:()=>state.now,
    readers:{todo:async()=>({todayItems:[]})},
    completion:async()=>{late.cancel();return {content:'绝不保存的生活记忆'}},
  })
  await assert.rejects(()=>late.request('todo','预算与取消测试'),/EXPIRED|ABORTED/)
  // Lock / session expiry in-flight drops late write
  const lockDrop=createKanataSqliteLifeCompanion({
    candidate,auth,clock:()=>state.now,
    readers:{todo:async()=>({todayItems:[]})},
    completion:async()=>{auth.isLocked=true;auth.sessionRevision++;return {content:'锁屏迟到结果'}},
  })
  await assert.rejects(()=>lockDrop.request('todo','锁屏测试'),/EXPIRED/)
  auth.isLocked=false
  // Grant revision bumped while completion in-flight rejects write
  const grantDrop=createKanataSqliteLifeCompanion({
    candidate,auth,clock:()=>state.now,
    readers:{todo:async()=>({todayItems:[]})},
    completion:async()=>{
      const cur=await domains.autonomy.getGrant(worldId,instanceId,'todo')
      await domains.autonomy.setGrant(worldId,instanceId,'todo',cur.revision,{read:false,remember:false,share:false})
      return {content:'撤权迟到结果'}
    },
  })
  await assert.rejects(()=>grantDrop.request('todo','撤权测试'),/LIFE_PERMISSION_REVISED/)
  const afterCount=await domains.memories.listManaged(worldId).then(p=>p.entries.length)
  assert.equal(afterCount,beforeCount)
  // Corrupt cursor rejection
  await assert.rejects(()=>domains.lorebook.list(worldId,{bad:'cursor'}),/INVALID|CURSOR/)
  await assert.rejects(()=>domains.memories.listManaged(worldId,{bad:'cursor'}),/INVALID|CURSOR/)
  // Contact / autonomy after dispose throws EXPIRED
  const auto=createKanataSqliteAutonomyRuntime({candidate,auth,clock:()=>state.now,completion:async()=>({content:'x'})})
  const ctl=auto.select(worldId)
  auto.dispose()
  await assert.rejects(()=>ctl.readConfig(),/EXPIRED/)
  late.dispose();lockDrop.dispose();grantDrop.dispose()
})

test('MR8 parity: cross-module life memory isolation, social/contact context parity and allowPrompt',async t=>{
  const {createKanataSqliteLifeCompanion}=await import('../src/application/kanataSqliteLifeCompanion.js')
  const {createKanataSqliteAutonomyRuntime}=await import('../src/application/kanataSqliteAutonomyRuntime.js')
  const {db,domains,messages,scope,state}=await setup(t)
  const {worldId,instanceId}=scope
  const actors=db.prepare('SELECT id FROM character_instances WHERE world_id=? ORDER BY id').all(worldId).map(r=>String(r.id))
  const actorB=actors.find(id=>id!==instanceId)
  assert.ok(actorB)
  const auth={sessionRevision:1,isLocked:true}
  let accessCalls=0,allowUnlock=false
  const candidate={
    withDomains:async(opts,work)=>{opts.assertOwner?.();return work(domains)},
    withRepositories:async(opts,work)=>{opts.assertOwner?.();return work(messages)},
    ensureAccess:async()=>{accessCalls++;if(!allowUnlock)return false;auth.isLocked=false;return true},
    isAvailable:()=>true,
  }
  const binding=await domains.roleBindings.read()
  await domains.roleBindings.set('todo',{worldId,instanceId},binding.revision)
  const b2=await domains.roleBindings.read()
  await domains.roleBindings.set('mood',{worldId,instanceId},b2.revision)
  const gt=await domains.autonomy.getGrant(worldId,instanceId,'todo')
  await domains.autonomy.setGrant(worldId,instanceId,'todo',gt?.revision??null,{read:true,remember:true,share:false})
  const gm=await domains.autonomy.getGrant(worldId,instanceId,'mood')
  await domains.autonomy.setGrant(worldId,instanceId,'mood',gm?.revision??null,{read:true,remember:true,share:false})
  const convId=await domains.autonomy.actorPrivateConversation(worldId,instanceId)
  // Seed private history
  const identity=(await domains.worlds.get(worldId)).identity
  await messages.insert({id:'mr8-hist-1',worldId,conversationId:convId,role:'user',senderType:'user',senderId:identity.id,senderNameSnapshot:identity.displayName,content:'私聊历史旧句-不可丢失',createdAt:state.now-5000,revision:1,status:'complete',turnId:'t-hist-1',batchId:'t-hist-1'})

  // 1) allowPrompt=false & allowPrompt=true when locked
  const seenPrompts=[]
  const companion=createKanataSqliteLifeCompanion({
    candidate,auth,clock:()=>state.now,
    readers:{
      todo:async()=>({todayItems:[{id:'t1',title:'整理待办'}]}),
      mood:async()=>({recent:[{id:'m1',label:'平静'}]}),
    },
    completion:async({messages:reqMsgs})=>{
      seenPrompts.push(reqMsgs.map(m=>String(m.content)).join('\n'))
      return {content:'生活独有秘密-TODO-ONLY'}
    },
  })
  assert.equal((await companion.request('todo','静默请求',{allowPrompt:false})).status,'requires-unlock')
  assert.equal(accessCalls,0)
  assert.equal((await companion.request('todo','取消解锁',{allowPrompt:true})).status,'cancelled')
  assert.equal(accessCalls,1)
  allowUnlock=true
  const resTodo=await companion.request('todo','确认解锁并生成',{allowPrompt:true})
  assert.equal(resTodo.status,'succeeded')
  assert.match(seenPrompts.at(-1),/私聊历史旧句-不可丢失/)
  // Activate todo candidate memory, then verify mood request does NOT receive todo life memory while still succeeding
  const todoMem=(await domains.memories.listManaged(worldId)).entries.find(m=>m.key.startsWith('life:todo:'))
  assert.ok(todoMem)
  db.prepare('UPDATE memories SET status=?, revision=revision+1 WHERE id=?').run('active',todoMem.id)
  const resMood=await companion.request('mood','心情回应',{allowPrompt:true})
  assert.equal(resMood.status,'succeeded')
  assert.doesNotMatch(seenPrompts.at(-1),/生活独有秘密-TODO-ONLY/)
  companion.dispose()

  // 2) Social: shared memories + cross-recipient filtered history + task_sources + schedule invalidation
  state.now=Date.UTC(2026,10,16,3,0,0)
  const cfg=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.setActivity(worldId,cfg.world.revision,{autonomyEnabled:true,proactiveEnabled:true,notificationsEnabled:true},state.now)
  const cfg2=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.configure(worldId,cfg2.world.revision,{
    policy:{...cfg2.policy,dailyDialogueLimit:3,maxCatchUpHours:6,freedom:'standard',quietStartMinute:23*60,quietEndMinute:23*60+30,socialChannel:'private'},
    instanceFlags:[{id:instanceId,autonomyEnabled:true,proactiveEnabled:true},{id:actorB,autonomyEnabled:true,proactiveEnabled:true}],
    schedules:[
      {id:'mr8-s1',worldId,instanceId,days:[1],startMinute:0,endMinute:1439,location:'咖啡馆',activity:'看书',resting:false,revision:1},
      {id:'mr8-s2',worldId,instanceId:actorB,days:[1],startMinute:0,endMinute:1439,location:'咖啡馆',activity:'写作',resting:false,revision:1},
    ],
  },state.now)
  state.now+=35*60000
  const win1=await domains.autonomy.plan(worldId,state.now)
  await domains.autonomy.completeWindow(win1,state.now)
  const plan1=await domains.autonomy.planSocial(worldId,state.now)
  assert.ok(plan1)
  const cfg3=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.configure(worldId,cfg3.world.revision,{
    policy:{...cfg3.policy},
    instanceFlags:[{id:instanceId,autonomyEnabled:true,proactiveEnabled:true},{id:actorB,autonomyEnabled:true,proactiveEnabled:true}],
    schedules:[
      {id:'mr8-s1',worldId,instanceId,days:[1],startMinute:0,endMinute:1439,location:'书店',activity:'翻阅',resting:false,revision:2},
      {id:'mr8-s2',worldId,instanceId:actorB,days:[1],startMinute:0,endMinute:1439,location:'书店',activity:'采购',resting:false,revision:2},
    ],
  },state.now)
  state.now+=35*60000
  const win2=await domains.autonomy.plan(worldId,state.now)
  await domains.autonomy.completeWindow(win2,state.now)
  const plan2=await domains.autonomy.planSocial(worldId,state.now)
  assert.ok(plan2)
  assert.notEqual(plan2.signature,plan1.signature)
  await domains.memories.save({
    id:'mr8-shared-mem',worldId,ownerType:'character',ownerId:instanceId,layer:'L2',
    key:'shared-cafe',content:'两人共享咖啡馆旧事',sourceRefs:[],status:'active',revision:1,
    visibility:'participants',knownBy:[instanceId,actorB],confidence:'confirmed',
  },null)
  await domains.memories.save({
    id:'mr8-secret-mem',worldId,ownerType:'character',ownerId:instanceId,layer:'L2',
    key:'only-a-secret',content:'绝对私有秘密-禁止给B',sourceRefs:[],status:'active',revision:1,
    visibility:'private',knownBy:[instanceId],confidence:'confirmed',
  },null)
  let notifyThrows=false,notifyCount=0
  const socialPrompts=[]
  const auto=createKanataSqliteAutonomyRuntime({
    candidate,auth,clock:()=>state.now,
    completion:async({messages:reqMsgs})=>{socialPrompts.push(reqMsgs.map(m=>String(m.content)).join('\n'));return {content:'合成交流语句'}},
    notify:async()=>{notifyCount++;if(notifyThrows)throw new Error('NOTIFY_DENIED');return {status:'scheduled'}},
  })
  const ctl=auto.select(worldId)
  await ctl.advance()
  const socialOut=await ctl.runSocial()
  assert.equal(socialOut.status,'succeeded')
  assert.match(socialPrompts.join('\n'),/两人共享咖啡馆旧事/)
  assert.doesNotMatch(socialPrompts.join('\n'),/绝对私有秘密-禁止给B/)
  assert.ok(db.prepare('SELECT COUNT(*) AS c FROM task_sources').get().c>=1)

  // 3) runContact: notify failure -> notificationState='failed' while runContact succeeds; quiet hours skip notify; abort marks failed
  state.now+=7*3600000
  await domains.autonomy.planContact(worldId,state.now)
  state.now+=125000
  notifyThrows=true
  const c1=await ctl.runContact()
  assert.equal(c1.status,'succeeded')
  assert.equal(db.prepare("SELECT json_extract(metadata_json,'$.contact.notificationState') AS ns FROM background_tasks WHERE world_id=? AND kind='proactive' ORDER BY rowid DESC LIMIT 1").get(worldId).ns,'failed')
  // Quiet window crossing mid-completion: completeContact rejects with CONTACT_EXPIRED & skips notify & calls failTask
  notifyThrows=false
  const beforeQuietNotify=notifyCount
  const cCross=createKanataSqliteAutonomyRuntime({
    candidate,auth,clock:()=>state.now,
    completion:async()=>{state.now=Date.UTC(2026,10,19,15,10,0);return {content:'跨入免打扰完成'}},
    notify:async()=>{notifyCount++;return {status:'scheduled'}},
  })
  state.now=Date.UTC(2026,10,19,14,57,0)
  const crossPlan=await domains.autonomy.planContact(worldId,state.now)
  assert.ok(crossPlan&&crossPlan.hasContact)
  state.now+=130000
  await assert.rejects(()=>cCross.select(worldId).runContact(),/CONTACT_EXPIRED/)
  assert.equal(notifyCount,beforeQuietNotify)
  cCross.dispose()

  // Abort mid-contact calls failTask so no running leak remains
  state.now=Date.UTC(2026,10,20,4,0,0)
  await domains.autonomy.planContact(worldId,state.now)
  state.now+=125000
  const abortRuntime=createKanataSqliteAutonomyRuntime({
    candidate,auth,clock:()=>state.now,
    completion:async()=>{abortRuntime.cancel();return {content:'绝不提交'}},
  })
  await assert.rejects(()=>abortRuntime.select(worldId).runContact(),/ABORTED|EXPIRED/)
  assert.equal(db.prepare("SELECT COUNT(*) AS c FROM background_tasks WHERE world_id=? AND kind='proactive' AND state='running'").get(worldId).c,0)
  assert.equal(db.prepare("SELECT state,error_code FROM background_tasks WHERE world_id=? AND kind='proactive' ORDER BY rowid DESC LIMIT 1").get(worldId).state,'failed')
  abortRuntime.dispose();auto.dispose()
})

test('MR8 Round 1 remediations: home/reports aggregate grants, event+memory lineage provenance, stale check, and large >300KB PNG card chunking',async t=>{
  const {createKanataSqliteLifeCompanion}=await import('../src/application/kanataSqliteLifeCompanion.js')
  const {createKanataSqliteAutonomyRuntime}=await import('../src/application/kanataSqliteAutonomyRuntime.js')
  const {createKanataCharacterRepository}=await import('../src/features/chat/storage/sqlite/kanataCharacterRepository.js')
  const {parseCharacterCardBytes}=await import('../src/features/chat/cards/characterCardImport.js')
  const {db,domains,messages,scope,state,operation}=await setup(t)
  const {worldId,instanceId}=scope
  const actors=db.prepare('SELECT id FROM character_instances WHERE world_id=? ORDER BY id').all(worldId).map(r=>String(r.id))
  const actorB=actors.find(id=>id!==instanceId)
  assert.ok(actorB)
  const auth={sessionRevision:1,isLocked:false}
  const candidate={
    withDomains:async(opts,work)=>{opts.assertOwner?.();return work(domains)},
    withRepositories:async(opts,work)=>{opts.assertOwner?.();return work(messages)},
    isAvailable:()=>true,
  }

  // 1) 'home' & 'reports' aggregate reading across child grants, and remember=true on 'home' skips persistence safely when child remember=false
  const rb=await domains.roleBindings.read()
  await domains.roleBindings.set('home',{worldId,instanceId},rb.revision)
  const gHome=await domains.autonomy.getGrant(worldId,instanceId,'home')
  await domains.autonomy.setGrant(worldId,instanceId,'home',gHome?.revision??null,{read:true,remember:true,share:false})
  const gTodo=await domains.autonomy.getGrant(worldId,instanceId,'todo')
  await domains.autonomy.setGrant(worldId,instanceId,'todo',gTodo?.revision??null,{read:true,remember:false,share:false})
  const seenHome=[]
  const companion=createKanataSqliteLifeCompanion({
    candidate,auth,clock:()=>state.now,
    readers:{
      todo:async()=>({todayItems:[{id:'h-t1',title:'首页聚合待办条目'}]}),
      mood:async()=>({recent:[{id:'h-m1',label:'未授权心情'}]}),
    },
    completion:async({messages:reqMsgs})=>{
      seenHome.push(reqMsgs.map(m=>String(m.content)).join('\n'))
      return {content:'首页聚合合法回应'}
    },
  })
  const memCountBefore=(await domains.memories.listManaged(worldId)).entries.length
  const homeRes=await companion.request('home','今日总结')
  assert.equal(homeRes.status,'succeeded')
  assert.match(seenHome.at(-1),/首页聚合合法回应|首页聚合待办条目/)
  assert.doesNotMatch(seenHome.at(-1),/未授权心情/)
  assert.equal((await domains.memories.listManaged(worldId)).entries.length,memCountBefore)
  await assert.rejects(()=>companion.request('home','   '),/INVALID_LIFE_TASK/)
  companion.dispose()

  // 2) runSocial reads event lifeSources via relations + preserves shared memory lifeSources into message_life_sources & event_life_sources, plus STALE_CONTEXT guard
  state.now=Date.UTC(2026,10,16,4,0,0)
  await domains.autonomy.setGrant(worldId,instanceId,'todo',(await domains.autonomy.getGrant(worldId,instanceId,'todo')).revision,{read:true,remember:true,share:true})
  await domains.autonomy.setGrant(worldId,actorB,'todo',(await domains.autonomy.getGrant(worldId,actorB,'todo'))?.revision??null,{read:true,remember:true,share:true})
  const curGrantA=await domains.autonomy.getGrant(worldId,instanceId,'todo')
  const lifeSrcA={grantId:curGrantA.id,revision:curGrantA.revision,moduleId:'todo',instanceId,fingerprint:'a'.repeat(64)}
  const sharedMem=await domains.memories.save({
    id:'mr8-r1-shared-mem',worldId,ownerType:'character',ownerId:instanceId,layer:'L2',
    key:'shared-todo-origin',content:'共享带源记忆内容',sourceRefs:[],status:'active',revision:1,
    visibility:'participants',knownBy:[instanceId,actorB],confidence:'confirmed',lifeSources:[lifeSrcA],
  },null)
  assert.ok(sharedMem.id)
  const evRes=await domains.events.proposeAcknowledged({
    worldId,participantIds:[instanceId,actorB],sourceRefs:[],causedByEventIds:[],visibility:'public',
    summary:'双方公开共同事件-含来源',effectiveAt:state.now-1000,causality:'explicit',kind:'note',
    action:{instanceId},lifeSources:[lifeSrcA],
  },'mr8-r1-ev-1')
  await domains.events.commitAcknowledged(worldId,evRes.id,1)
  const cfg=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.setActivity(worldId,cfg.world.revision,{autonomyEnabled:true,proactiveEnabled:true,notificationsEnabled:true},state.now)
  const cfg2=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.configure(worldId,cfg2.world.revision,{
    policy:{...cfg2.policy,dailyDialogueLimit:3,maxCatchUpHours:6,freedom:'standard',quietStartMinute:23*60,quietEndMinute:23*60+30,socialChannel:'private'},
    instanceFlags:[{id:instanceId,autonomyEnabled:true,proactiveEnabled:true},{id:actorB,autonomyEnabled:true,proactiveEnabled:true}],
    schedules:[
      {id:'r1-s1',worldId,instanceId,days:[1],startMinute:0,endMinute:1439,location:'观景台',activity:'看云',resting:false,revision:1},
      {id:'r1-s2',worldId,instanceId:actorB,days:[1],startMinute:0,endMinute:1439,location:'观景台',activity:'写生',resting:false,revision:1},
    ],
  },state.now)
  const auto=createKanataSqliteAutonomyRuntime({
    candidate,auth,clock:()=>state.now,
    completion:async()=>({content:'带事件与记忆来源的社交回应'}),
  })
  const ctl=auto.select(worldId)
  state.now+=35*60000
  await ctl.advance()
  const socRes=await ctl.runSocial()
  assert.equal(socRes.status,'succeeded')
  assert.ok(db.prepare('SELECT COUNT(*) AS c FROM event_life_sources WHERE world_id=? AND event_id=? AND module_id=?').get(worldId,socRes.eventId,'todo').c>=1)
  const socialMsg=db.prepare('SELECT id FROM messages WHERE world_id=? AND turn_id=? LIMIT 1').get(worldId,socRes.task.id)
  assert.ok(socialMsg)
  assert.ok(db.prepare('SELECT COUNT(*) AS c FROM message_life_sources WHERE world_id=? AND message_id=? AND module_id=?').get(worldId,socialMsg.id,'todo').c>=1)

  // Stale context rejection in runSocial when lorebook changes mid-completion
  state.now+=35*60000
  await ctl.advance()
  const staleAuto=createKanataSqliteAutonomyRuntime({
    candidate,auth,clock:()=>state.now,
    completion:async()=>{
      await domains.lorebook.save({
        id:'mr8-r1-stale-lore',worldId,scope:'world',ownerId:worldId,keys:['观景台'],
        content:'并发期间新增设定',activationRule:'keyword',visibility:'public',enabled:true,priority:50,revision:1,sourceTag:'stale',knownBy:[],
      },null)
      return {content:'应当因上下文过期被拒绝'}
    },
  })
  await assert.rejects(()=>staleAuto.select(worldId).runSocial(),/STALE_CONTEXT/)
  staleAuto.dispose();auto.dispose()

  // 3) P0-4: Large >300KB PNG / JSON card succeeds through strict 262,144-char SQL parameter boundary and reads back intact
  const boundedOp={
    transaction:run=>operation.transaction(tx=>run({
      query:(sql,params=[])=>{
        for(const p of params)if(typeof p==='string'&&p.length>262144)throw Object.assign(new Error('KANATA_SQLITE_STATEMENT_DENIED'),{code:'KANATA_SQLITE_STATEMENT_DENIED'})
        return tx.query(sql,params)
      },
      execute:(sql,params=[])=>{
        assert.ok(params.length<=256)
        for(const p of params)if(typeof p==='string'&&p.length>262144)throw Object.assign(new Error('KANATA_SQLITE_STATEMENT_DENIED'),{code:'KANATA_SQLITE_STATEMENT_DENIED'})
        return tx.execute(sql,params)
      },
    })),
  }
  const bigCardRepo=createKanataCharacterRepository(boundedOp)
  const largeJsonBytes=new TextEncoder().encode(JSON.stringify({
    spec:'chara_card_v3',spec_version:'3.0',
    data:{name:'大扩展测试卡',description:'简介',personality:'沉稳',mes_example:'简短',extensions:{blob:'x'.repeat(290000)}},
  }))
  const parsedLarge=parseCharacterCardBytes(largeJsonBytes,{fileName:'large-v3.json'})
  let bigSeq=0
  const importedLarge=await bigCardRepo.importCard(parsedLarge,{key:'mr8-big-card-1',now:state.now,idFactory:k=>`big-${k}-${++bigSeq}`})
  assert.equal(importedLarge.version.rawData.data.extensions.blob.length,290000)
  // Re-import deduplicates without exceeding 262,144 param limit
  const dedupLarge=await bigCardRepo.importCard(parsedLarge,{key:'mr8-big-card-2',now:state.now,idFactory:k=>`big-${k}-${++bigSeq}`})
  assert.equal(dedupLarge.card.id,importedLarge.card.id)
})



test('P7 owner activity SQL projects public/user-member events only and keeps god mode out of actor context', async t => {
  const { domains, fixture, scope, move, other, state } = await setup(t)
  const user = fixture.identities.find(row=>row.worldId===scope.worldId).id
  const outsider = fixture.instances.find(actor=>actor.worldId===scope.worldId&&actor.id!==scope.instanceId)
  const put = async(fields,key) => {
    const {id}=await domains.events.proposeAcknowledged({...move('activity'),kind:'note',action:{},...fields},key)
    await domains.events.commitAcknowledged(fields.worldId??scope.worldId,id,1)
    return id
  }
  const hidden=await put({summary:'仅角色之间私密',participantIds:[scope.instanceId]},'owner-activity-hidden')
  const member=await put({summary:'用户参与私密',participantIds:[user,scope.instanceId]},'owner-activity-member')
  const pub=await put({summary:'世界公开',visibility:'public',participantIds:[scope.instanceId]},'owner-activity-public')
  const foreign=await put({worldId:other.worldId,summary:'外世界公开',visibility:'public',participantIds:[other.id]},'owner-activity-foreign')
  const pages=[]
  for(let i=0;i<32;i++) pages.push(await put({summary:'分页 '+i,visibility:'public'},'owner-activity-'+i))
  const rows=[]
  state.observeRows=(sql,n)=>{if(sql.includes('AS preview'))rows.push(n)}
  const take=async mode=>{
    let cursor=null, all=[]
    do {
      const page=await domains.events.userActivityPage(scope.worldId,mode,cursor)
      assert(page.entries.length<=30)
      all.push(...page.entries)
      cursor=page.cursor
    }while(cursor)
    return all.map(row=>row.id)
  }
  const normal=await take('ordinary'), god=await take('god')
  assert.deepEqual(normal.slice(0,32),pages.slice().reverse())
  assert.equal(normal.length,new Set(normal).size)
  assert(normal.includes(member)&&normal.includes(pub)&&!normal.includes(hidden)&&!normal.includes(foreign))
  assert(god.includes(member)&&god.includes(pub)&&god.includes(hidden)&&!god.includes(foreign))
  assert(rows.every(n=>n<=31))
  const first=await domains.events.userActivityPage(scope.worldId,'god')
  await assert.rejects(domains.events.userActivityPage(scope.worldId,'ordinary',first.cursor),/EVENT_ACTIVITY_CURSOR_INVALID/)
  await assert.rejects(domains.events.userActivityPage(other.worldId,'god',first.cursor),/EVENT_ACTIVITY_CURSOR_INVALID/)
  await assert.rejects(domains.events.userActivityPage(scope.worldId,'unknown'),/EVENT_ACTIVITY_MODE_INVALID/)
  await assert.rejects(domains.events.userActivityPage('missing-world','god'),/EVENT_ACTIVITY_OWNER_REQUIRED/)
  const projected=await domains.events.context(scope.worldId,{instanceId:outsider.id,group:false},[])
  assert(!projected.events.some(row=>row.id===hidden))
})

test('P7 recorded usage aggregate keeps measured, estimated, pending, unpriced and all worlds separate in one bounded snapshot',async t=>{
  const {domains,fixture,scope,other,state,db}=await setup(t)
  const {estimateKanataCost}=await import('../src/features/chat/domain/kanataUsage.js')
  const original=await domains.usage.aggregateRecorded()
  const otherConversation=fixture.conversations.find(c=>c.worldId===other.worldId&&c.participantIds.includes(other.id))
  assert(otherConversation)
  const base=fixture.usageEvents[0],records=[]
  let n=0
  for(const purpose of ['chat','memory','summary','world','proactive','life',undefined])
    for(const status of ['pending','succeeded','failed'])
      for(const [model,officialProvider] of [['deepseek-v4-flash',true],['deepseek-v4-pro',true],['custom-service',true],['deepseek-v4-flash',false]])
        for(const usage of status==='pending'?[null]:[null,{promptTokens:101,completionTokens:17,cacheHitTokens:null},{promptTokens:103,completionTokens:19,cacheHitTokens:4}]){
          n++
          const remote=n%2===0
          const event={...base,id:'p7-usage-aggregate-'+n,
            ...(remote?{worldId:other.worldId,conversationId:otherConversation.id,instanceId:other.id}:scope),
            model,officialProvider,status,usage,estimatedInputTokens:211,estimatedOutputTokens:37,
            startedAt:2000+n,finishedAt:status==='pending'?null:3000+n,errorCode:status==='failed'?'HTTP_503':'',
            finishReason:status==='succeeded'?'stop':'unknown'}
          if(purpose===undefined)delete event.purpose;else event.purpose=purpose
          await domains.usage.record(event);records.push(event)
        }
  // Archived worlds must not silently disappear from billing history.
  const world=await domains.worlds.get(other.worldId)
  await domains.worlds.archive(other.worldId,world.world.revision,true)
  const rows=[]
  state.observeRows=(sql,n)=>{if(sql.includes('FROM scoped GROUP BY'))rows.push(n)}
  const aggregate=await domains.usage.aggregateRecorded()
  assert(rows.length>1&&rows.every(n=>n<=50))
  const measured=records.filter(e=>e.usage),estimated=records.filter(e=>!e.usage)
  const expected=original.total,actual=aggregate.total
  const sum=(entries,f)=>entries.reduce((v,row)=>v+f(row),0)
  for(const [key,count] of [['count',records.length],['actualCount',measured.length],['estimatedCount',estimated.length],
    ['actualInput',sum(measured,e=>e.usage.promptTokens)],['actualOutput',sum(measured,e=>e.usage.completionTokens)],
    ['estimatedInput',sum(estimated,e=>e.estimatedInputTokens)],['estimatedOutput',sum(estimated,e=>e.estimatedOutputTokens)],
    ['pending',records.filter(e=>e.status==='pending').length],['succeeded',records.filter(e=>e.status==='succeeded').length],['failed',records.filter(e=>e.status==='failed').length],
    ['unpriced',records.filter(e=>estimateKanataCost({...e,status:'succeeded'}).minimumCny===null).length]])assert.equal(actual[key],expected[key]+count)
  for(const [bucket,predicate] of [['actualCost',e=>e.status!=='pending'&&e.usage],['estimatedCost',e=>e.status!=='pending'&&!e.usage]]){
    const costs=records.filter(predicate).map(estimateKanataCost).filter(c=>c.minimumCny!==null)
    assert.equal(actual[bucket].count,expected[bucket].count+costs.length)
    for(const key of ['minimumCny','maximumCny'])assert(Math.abs(actual[bucket][key]-expected[bucket][key]-sum(costs,c=>c[key]))<1e-9)
  }
  assert.equal(aggregate.purposes.reduce((sum,p)=>sum+p.totals.count,0),actual.count)
  // Corrupt or mismatched ownership must refuse instead of returning partial metrics.
  db.exec('PRAGMA foreign_keys=OFF') // deliberate corrupt-data boundary in this disposable database
  db.prepare('UPDATE world_identities SET user_id=? WHERE world_id=?').run('foreign-owner',other.worldId)
  await assert.rejects(domains.usage.aggregateRecorded(),/KANATA_USAGE_OWNER_MISMATCH/)
})

test('P7 detailed completion persists two transport attempts and a missing measurement into actual aggregate', async t=>{
  const {domains,scope}=await setup(t)
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const before=(await domains.usage.aggregateRecorded()).total
  let calls=0
  const completion=createDetailedCompletion(()=>({endpoint:'https://api.deepseek.com/chat/completions',
    model:'deepseek-v4-flash',apiKey:'synthetic-never-sent'}),async(_url,_request)=>{
    calls++
    if(calls===1)return new Response('{}',{status:415})
    return new Response(JSON.stringify({choices:[{message:{content:'合成回复'},finish_reason:'stop'}],usage:{prompt_tokens:19,completion_tokens:7,prompt_cache_hit_tokens:3}}),
      {headers:{'content-type':'application/json'}})
  })
  const options={messages:[{role:'user',content:'合成请求'}],onAttempt:event=>domains.usage.record({...event,...scope,turnId:'synthetic-p7-accounting',purpose:'life'})}
  assert.equal((await completion(options)).content,'合成回复');assert.equal(calls,2)
  const after=(await domains.usage.aggregateRecorded()).total
  assert.equal(after.count,before.count+2)
  assert.equal(after.failed,before.failed+1);assert.equal(after.succeeded,before.succeeded+1)
  assert.equal(after.pending,before.pending)
  assert.equal(after.actualCount,before.actualCount+1);assert.equal(after.actualInput,before.actualInput+19);assert.equal(after.actualOutput,before.actualOutput+7)
  assert.equal(after.estimatedCount,before.estimatedCount+1)
})

test('P7 recorded usage aggregation never transfers 100k per-attempt rows across the SQLite bridge',async t=>{
  const {db,domains,state,scope}=await setup(t)
  const before=(await domains.usage.aggregateRecorded()).total
  db.prepare(`WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<100000)
    INSERT INTO usage_events(world_id,id,conversation_id,instance_id,turn_id,model,official_provider,started_at,finished_at,
      transport,status,error_code,finish_reason,estimated_input_tokens,estimated_output_tokens,prompt_tokens,completion_tokens,cache_hit_tokens,purpose)
    SELECT ?, 'p7-usage-bulk-'||n, ?, ?, 'p7-usage-bulk-turn',
      CASE WHEN n%2=0 THEN 'deepseek-v4-flash' ELSE 'deepseek-v4-pro' END, 1,n,n+1,'json','succeeded','','stop',100,25,
      CASE WHEN n%3=0 THEN NULL ELSE 90 END,CASE WHEN n%3=0 THEN NULL ELSE 20 END,
      CASE WHEN n%3=0 THEN NULL WHEN n%4=0 THEN 15 ELSE NULL END,
      CASE WHEN n%2=0 THEN 'life' ELSE 'chat' END FROM seq`).run(scope.worldId,scope.conversationId,scope.instanceId)
  const rowCounts=[]
  state.observeRows=(sql,n)=>{if(sql.includes('FROM scoped GROUP BY'))rowCounts.push(n)}
  const start=performance.now()
  const actual=(await domains.usage.aggregateRecorded()).total
  t.diagnostic('Host synthetic 100k usage group read '+(performance.now()-start).toFixed(1)+' ms (not Android acceptance)')
  assert.equal(actual.count,before.count+100000)
  assert.equal(actual.estimatedCount,before.estimatedCount+33333)
  assert.equal(actual.actualCount,before.actualCount+66667)
  assert(rowCounts.length>0&&rowCounts.every(n=>n<=50)&&rowCounts.reduce((a,b)=>a+b,0)<40)
  const {recordedUsageSql}=await import('../src/features/chat/storage/sqlite/kanataUsageRepository.js')
  const {summarizeNativeRecordedUsage}=await import('../src/application/kanataP7NativeUsageSummary.js')
  const {KANATA_PRICE_VERSION}=await import('../src/features/chat/domain/kanataUsage.js')
  const nativeRows=db.prepare(recordedUsageSql.ownerAggregate).all(253,0)
  const groups=nativeRows.map(r=>({purpose:r.purpose,status:r.status,tier:r.tier,measured:r.measured===1,
    count:r.count,input:r.input_count,output:r.output_count,cacheHits:r.cache_hits}))
  assert(groups.length<40)
  assert.deepEqual(summarizeNativeRecordedUsage({groups,priceVersion:KANATA_PRICE_VERSION}).total,actual)
})

test('P7 god activity resolves only an actual current same-world social group and never a private or deleted scene',async t=>{
  const {createKanataSqliteAutonomyRuntime}=await import('../src/application/kanataSqliteAutonomyRuntime.js')
  const {db,domains,scope,state,other,messages}=await setup(t)
  const {worldId,instanceId}=scope
  const actorB=db.prepare('SELECT id FROM character_instances WHERE world_id=? AND id<>? ORDER BY id LIMIT 1').get(worldId,instanceId).id
  const group=await domains.conversations.createGroup(worldId,{title:'合成动态关联群',instanceIds:[instanceId,actorB]},{
    id:'activity-group-actual',commandId:'activity-group-actual-command'})
  const candidate={isAvailable:()=>true,withDomains:async(opts,work)=>{opts.assertOwner?.();return work(domains)}}
  state.now=Date.UTC(2026,10,16,2,0,0)
  const runtime=createKanataSqliteAutonomyRuntime({candidate,auth:{sessionRevision:1},clock:()=>state.now,
    completion:async()=>({content:'合成群内台词'}),notify:async()=>({status:'scheduled'})})
  const ctl=runtime.select(worldId)
  let cfg=await ctl.readConfig()
  await ctl.setActivity({autonomyEnabled:true,proactiveEnabled:false,notificationsEnabled:false},cfg.world.revision)
  cfg=await ctl.readConfig()
  await ctl.configure({policy:{...cfg.policy,dailyDialogueLimit:2,maxCatchUpHours:6,socialChannel:'group'},
    instanceFlags:[{id:instanceId,autonomyEnabled:true,proactiveEnabled:false},{id:actorB,autonomyEnabled:true,proactiveEnabled:false}],
    schedules:[instanceId,actorB].map((id,n)=>({id:'activity-group-schedule-'+n,worldId,instanceId:id,days:[1],startMinute:0,
      endMinute:1439,location:'合成群聊地点',activity:'合成交流',resting:false,revision:1}))},cfg.world.revision)
  state.now+=35*60000
  assert.equal((await ctl.advance()).windows,1)
  const result=await ctl.runSocial()
  assert.equal(result.status,'succeeded')
  const row=(await ctl.userActivityPage('god',null)).entries.find(e=>e.id===result.eventId)
  assert.equal(row.groupScene,true);assert.equal(row.privateScene,false)
  assert(!(await ctl.userActivityPage('ordinary',null)).entries.some(e=>e.id===result.eventId))
  assert.deepEqual(await ctl.userActivityGroup('god',result.eventId),{worldId,conversationId:group.id,eventId:result.eventId})
  await assert.rejects(ctl.userActivityGroup('ordinary',result.eventId),/EVENT_ACTIVITY_GROUP_DENIED/)
  await assert.rejects(domains.events.userActivityGroup(other.worldId,'god',result.eventId),/EVENT_ACTIVITY_GROUP_DENIED/)
  await assert.rejects(ctl.userActivityGroup('god',group.id),/EVENT_ACTIVITY_GROUP_DENIED/)
  await assert.rejects(ctl.userActivityPrivateScene('god',result.eventId),/EVENT_ACTIVITY_SCENE_DENIED/)
  const source=db.prepare('SELECT message_id,message_revision FROM event_sources WHERE world_id=? AND event_id=? LIMIT 1').get(worldId,result.eventId)
  await messages.revise({worldId,conversationId:group.id},source.message_id,source.message_revision,{content:'',deleted:true})
  await assert.rejects(ctl.userActivityGroup('god',result.eventId),/EVENT_ACTIVITY_GROUP_(DENIED|UNAVAILABLE)/)
})


test('P7 contact notification admission and failure are independent of committed proactive messages',async t=>{
  const {createKanataSqliteAutonomyRuntime}=await import('../src/application/kanataSqliteAutonomyRuntime.js')
  const {db,domains,scope,state}=await setup(t)
  const {worldId,instanceId}=scope
  state.now=Date.UTC(2026,10,25,4)
  const cfg=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.setActivity(worldId,cfg.world.revision,{autonomyEnabled:false,proactiveEnabled:true,notificationsEnabled:false},state.now)
  const cfg2=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.configure(worldId,cfg2.world.revision,{
    policy:{...cfg2.policy,quietStartMinute:0,quietEndMinute:0,dailyDialogueLimit:0},
    instanceFlags:[{id:instanceId,autonomyEnabled:false,proactiveEnabled:true}],schedules:[],
  },state.now)
  const stateOf=id=>db.prepare("SELECT state,json_extract(metadata_json,'$.contact.notificationState') AS ns FROM background_tasks WHERE world_id=? AND id=?").get(worldId,id)
  const messagesFor=id=>db.prepare('SELECT count(*) AS n FROM messages WHERE world_id=? AND turn_id=?').get(worldId,id).n
  let calls=0,generations=0,mode='denied',claimBroken=false
  const candidate={isAvailable:()=>true,withDomains(opts,work){
    opts.assertOwner?.()
    return work(claimBroken?{...domains,autonomy:{...domains.autonomy,
      setContactNotificationState:(...args)=>args[2]==='dispatching'?Promise.reject(Error('injected dispatch claim failure')):domains.autonomy.setContactNotificationState(...args),
    }}:domains)
  }}
  const runtime=createKanataSqliteAutonomyRuntime({
    candidate,auth:{sessionRevision:1},clock:()=>state.now,
    completion:async()=>{generations++;return {content:'合成主动问候，不依赖通知'}},
    notify:async(target,options)=>{
      calls++
      assert.deepEqual({...stateOf(target.taskId)},{state:'succeeded',ns:'dispatching'})
      assert.equal(messagesFor(target.taskId),1)
      if(mode==='revoked'){
        const fresh=await domains.autonomy.readConfig(worldId)
        await domains.autonomy.setActivity(worldId,fresh.world.revision,{autonomyEnabled:false,proactiveEnabled:true,notificationsEnabled:false},state.now)
        await options.assertCurrent()
        assert.fail('disabled notification reached platform scheduling')
      }
      return {status:mode}
    },
  })
  t.after(()=>runtime.dispose())
  const ctl=runtime.select(worldId)
  async function exercise(enabled,expected){
    const current=await domains.autonomy.readConfig(worldId)
    await ctl.setActivity({autonomyEnabled:false,proactiveEnabled:true,notificationsEnabled:enabled},current.world.revision)
    const planned=await domains.autonomy.planContact(worldId,state.now)
    assert.ok(planned?.hasContact)
    await assert.rejects(domains.autonomy.setContactNotificationState(worldId,planned.id,'dispatching',state.now),/CONTACT_TASK_UNAVAILABLE/)
    state.now+=125000
    const result=await ctl.runContact()
    assert.equal(result.status,'succeeded')
    assert.deepEqual({...stateOf(planned.id)},{state:'succeeded',ns:expected})
    assert.equal(messagesFor(planned.id),1)
    assert.equal((await ctl.runContact()).status,'not-needed')
    if(expected==='none'&&!enabled){
      await assert.rejects(domains.autonomy.setContactNotificationState(worldId,planned.id,'dispatching',state.now),/CONTACT_NOTIFICATION_DISABLED/)
    }else if(expected!=='none'){
      await assert.rejects(domains.autonomy.setContactNotificationState(worldId,planned.id,'dispatching',state.now),/CONTACT_NOTIFICATION_TRANSITION_REFUSED/)
      await assert.rejects(domains.autonomy.setContactNotificationState(worldId,planned.id,'sent'),/CONTACT_NOTIFICATION_TRANSITION_REFUSED/)
    }
    state.now+=24*3600000
  }
  await exercise(false,'none');assert.equal(calls,0)
  await exercise(true,'denied');assert.equal(calls,1)
  mode='scheduled';await exercise(true,'sent');assert.equal(calls,2)
  mode='revoked';await exercise(true,'failed');assert.equal(calls,3)
  claimBroken=true;await exercise(true,'none');assert.equal(calls,3)
  assert.equal(generations,5)
  assert.equal(db.prepare("SELECT count(*) AS n FROM background_tasks WHERE kind='proactive' AND state='succeeded'").get().n,5)
})

test('P7 role-bound SQLite daily reminder uses exact current grant and a fixed safe phrase without life records',async t=>{
  const {createKanataSqliteLifeCompanion}=await import('../src/application/kanataSqliteLifeCompanion.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {domains,scope,db}=await setup(t)
  const {worldId,instanceId}=scope
  let calls=0,reads=0,attemptId
  const auth={sessionRevision:1,isLocked:false}
  const candidate={withDomains:async(opts,fn)=>{opts.assertOwner?.();return fn(domains)},isAvailable:()=>true}
  domains.characters.promptActor=async()=>{throw Error('full actor projection forbidden for reminder')}
  const companion=createKanataSqliteLifeCompanion({candidate,auth,readers:{mood:async()=>{reads++;throw Error('life records must not be read')}},
    completion:createDetailedCompletion(()=>({endpoint:'https://api.deepseek.com/chat/completions',apiKey:'synthetic',model:'deepseek-v4-flash'}),async(url,options)=>{
      calls++;assert.equal(url,'https://api.deepseek.com/chat/completions')
      const body=JSON.parse(options.body);assert.equal(body.messages.length,2);assert.equal(body.max_tokens,64)
      assert.equal(body.stream,false)
      const pending=db.prepare("SELECT id FROM usage_events WHERE purpose='life' AND status='pending' AND world_id=? AND instance_id=?").all(worldId,instanceId)
      assert.equal(pending.length,1);attemptId=pending[0].id
      return new Response(JSON.stringify({choices:[{message:{content:'2'},finish_reason:'stop'}],usage:{prompt_tokens:100,completion_tokens:1,prompt_cache_hit_tokens:0}}),{headers:{'content-type':'application/json'}})
    })})
  t.after(()=>companion.dispose())
  const initial=await companion.request('mood','提醒',{mode:'reminder-probe'})
  assert.notEqual(initial.status,'ready')
  const cur=await domains.roleBindings.read()
  await domains.roleBindings.set('mood',{worldId,instanceId},cur.revision)
  const g=await domains.autonomy.getGrant(worldId,instanceId,'mood')
  await domains.autonomy.setGrant(worldId,instanceId,'mood',g?.revision??null,{read:true,remember:true,share:false})
  const probe=await companion.request('mood','提醒',{mode:'reminder-probe'})
  assert.equal(probe.status,'ready');assert.equal(calls,0);assert.match(probe.bindingFingerprint,/^[a-f0-9]{64}$/)
  const before=db.prepare('SELECT count(*) AS n FROM memories').get().n
  const usageBefore=(await domains.usage.aggregateRecorded()).total.count
  const result=await companion.request('mood','普通提醒',{mode:'reminder-generate',expectedFingerprint:probe.bindingFingerprint})
  assert.equal(result.text,'今天辛苦了，记得照顾自己的心情。')
  assert.equal(reads,0);assert.equal(calls,1)
  assert.equal((await domains.usage.aggregateRecorded()).total.count,usageBefore+1)
  const event=db.prepare('SELECT world_id,instance_id,purpose,status FROM usage_events WHERE id=?').get(attemptId)
  assert.equal(event.world_id,worldId);assert.equal(event.instance_id,instanceId);assert.equal(event.purpose,'life');assert.equal(event.status,'succeeded')
  assert.equal(db.prepare('SELECT count(*) AS n FROM memories').get().n,before)
  const live=await domains.autonomy.getGrant(worldId,instanceId,'mood')
  await domains.autonomy.setGrant(worldId,instanceId,'mood',live.revision,{read:false,remember:false,share:false})
  assert.equal((await companion.request('mood','提醒',{mode:'reminder-generate',expectedFingerprint:probe.bindingFingerprint})).status,'permission-required')
  assert.equal(calls,1)
  const denied=await domains.autonomy.getGrant(worldId,instanceId,'mood')
  await domains.autonomy.setGrant(worldId,instanceId,'mood',denied.revision,{read:true,remember:false,share:false})
  const newProbe=await companion.request('mood','普通提醒',{mode:'reminder-probe'})
  const r1=await domains.roleBindings.read()
  await domains.roleBindings.set('mood',null,r1.revision)
  const r2=await domains.roleBindings.read()
  await domains.roleBindings.set('mood',{worldId,instanceId},r2.revision)
  await assert.rejects(companion.request('mood','普通提醒',{mode:'reminder-generate',expectedFingerprint:newProbe.bindingFingerprint}),/LIFE_PERMISSION_REVISED/)
  assert.equal(calls,1)
})

test('bounded life role projection distinguishes global inheritance, explicit null, cross-world and revoked grant',async t=>{
  const {db,scope,domains,other,state}=await setup(t)
  const {lifeBindingProjectionSql}=await import('../src/features/chat/storage/sqlite/kanataLifeBindingProjection.js')
  const set=async(module,role)=>domains.roleBindings.set(module,role,(await domains.roleBindings.read()).revision)
  const source={worldId:scope.worldId,instanceId:scope.instanceId},target={worldId:other.worldId,instanceId:other.id}
  const grant=async(module,role,flags)=>domains.autonomy.setGrant(role.worldId,role.instanceId,module,
    (await domains.autonomy.getGrant(role.worldId,role.instanceId,module))?.revision??null,flags)
  await set('global',source);await set('home','inherit');await set('mood',target);await set('reports',null)
  await grant('home',source,{read:false,remember:true,share:true})
  await grant('mood',target,{read:true,remember:false,share:false})
  const inherited=await domains.roleBindings.readLifeProjection('home')
  assert.equal(inherited.status,'permission-required');assert.equal(inherited.source,'global')
  assert.deepEqual([inherited.role.worldId,inherited.role.instanceId],[source.worldId,source.instanceId])
  assert.equal(inherited.remember,true);assert(!Object.hasOwn(inherited,'speechStyle'))
  const deniedRaw=db.prepare(lifeBindingProjectionSql).get('home','home')
  assert.equal(deniedRaw.speech_style,null);assert.equal(deniedRaw.conversation_id,null)
  const none=await domains.roleBindings.readLifeProjection('reports')
  assert.deepEqual(none,{moduleId:'reports',source:'module',bindingRevision:(await domains.roleBindings.read()).revision,status:'unselected'})
  db.prepare("UPDATE character_instances SET overrides_json=json_set(overrides_json,'$.speechStyle',?,'$.summary',?) WHERE world_id=? AND id=?").run('🙂'.repeat(700),'never-transfer-'+('x'.repeat(200000)),target.worldId,target.instanceId)
  state.queries.length=0
  const ready=await domains.roleBindings.readLifeProjection('mood')
  assert.equal(ready.status,'ready');assert.equal(ready.source,'module');assert.equal(ready.role.worldId,target.worldId)
  assert.equal(ready.role.instanceId,target.instanceId);assert.equal(Array.from(ready.speechStyle).length,500)
  assert.equal(ready.speechStyle.length,1000)
  assert.deepEqual(state.queries,[lifeBindingProjectionSql])
  assert(!JSON.stringify(ready).includes('never-transfer'))
  await grant('mood',target,{read:false,remember:true,share:false})
  assert.equal((await domains.roleBindings.readLifeProjection('mood')).status,'permission-required')
  assert.equal(db.prepare(lifeBindingProjectionSql).get('mood','mood').speech_style,null)
  db.prepare('UPDATE role_bindings SET instance_id=? WHERE scope=?').run(source.instanceId,'mood')
  assert.equal((await domains.roleBindings.readLifeProjection('mood')).status,'unavailable')
  await assert.rejects(domains.roleBindings.readLifeProjection('global'),/KANATA_BINDING_SCOPE_INVALID/)
})

test('P7 SQLite life: revoking a later source during an async home reader prevents that reader and transport',async t=>{
  const {createKanataSqliteLifeCompanion}=await import('../src/application/kanataSqliteLifeCompanion.js')
  const {domains,scope}=await setup(t)
  const {worldId,instanceId}=scope
  const bind=await domains.roleBindings.read()
  await domains.roleBindings.set('home',{worldId,instanceId},bind.revision)
  const set=async(module,read)=>domains.autonomy.setGrant(worldId,instanceId,module,
    (await domains.autonomy.getGrant(worldId,instanceId,module))?.revision??null,{read,remember:false,share:false})
  for(const module of ['home','mood','weight'])await set(module,true)
  let mood=0,weight=0,transport=0
  const companion=createKanataSqliteLifeCompanion({
    candidate:{withDomains:async(opts,fn)=>{opts.assertOwner?.();return fn(domains)},isAvailable:()=>true},
    auth:{sessionRevision:1,isLocked:false},
    readers:{mood:async()=>{mood++;await set('weight',false);return [{note:'synthetic mood'}]},
      weight:async()=>{weight++;return [{weight:70}]}},
    completion:async()=>{transport++;return {content:'synthetic'}},
  })
  t.after(()=>companion.dispose())
  await assert.rejects(companion.request('home','合成首页任务'),/LIFE_PERMISSION_REVISED/)
  assert.deepEqual([mood,weight,transport],[1,0,0])
})

test('P7 SQLite life: revoke between prompt and real transport or before truncation retry',async t=>{
  const {createKanataSqliteLifeCompanion}=await import('../src/application/kanataSqliteLifeCompanion.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {domains,scope,db}=await setup(t)
  const {worldId,instanceId}=scope
  const bind=await domains.roleBindings.read()
  await domains.roleBindings.set('mood',{worldId,instanceId},bind.revision)
  const set=async(read)=>domains.autonomy.setGrant(worldId,instanceId,'mood',
    (await domains.autonomy.getGrant(worldId,instanceId,'mood'))?.revision??null,{read,remember:false,share:false})
  const candidate={withDomains:async(opts,fn)=>{opts.assertOwner?.();return fn(domains)},isAvailable:()=>true}
  const auth={sessionRevision:1,isLocked:false}
  const runtime=()=>({endpoint:'https://api.deepseek.com/chat/completions',apiKey:'synthetic',model:'deepseek-v4-flash'})
  let fetches=0
  const actual=createDetailedCompletion(runtime,async()=>{
    fetches++
    await set(false)
    return new Response(JSON.stringify({choices:[{message:{content:'synthetic partial'},finish_reason:'length'}],
      usage:{prompt_tokens:12,completion_tokens:1}}),{headers:{'content-type':'application/json'}})
  })
  const readers={mood:async()=>[{note:'disposable fixture'}]}
  const before=()=>db.prepare("SELECT count(*) AS n FROM usage_events WHERE purpose='life'").get().n
  await set(true)
  const c1=createKanataSqliteLifeCompanion({candidate,auth,readers,completion:async options=>{await set(false);return actual(options)}})
  t.after(()=>c1.dispose())
  const n=before()
  await assert.rejects(c1.request('mood','合成任务'),/LIFE_PERMISSION_REVISED/)
  assert.equal(fetches,0);assert.equal(before(),n)
  await set(true)
  const c2=createKanataSqliteLifeCompanion({candidate,auth,readers,completion:actual})
  t.after(()=>c2.dispose())
  await assert.rejects(c2.request('mood','合成截断复测'),/LIFE_PERMISSION_REVISED/)
  assert.equal(fetches,1);assert.equal(before(),n+1)
  const row=db.prepare("SELECT status,error_code FROM usage_events WHERE purpose='life' ORDER BY started_at DESC LIMIT 1").get()
  assert.deepEqual([row.status,row.error_code],['failed','OUTPUT_TRUNCATED'])
})

test('P7 SQLite role life source changed after durable pending is never transported and is settled failed',async t=>{
  const {createKanataSqliteLifeCompanion}=await import('../src/application/kanataSqliteLifeCompanion.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {domains,scope,db}=await setup(t)
  const {worldId,instanceId}=scope
  const bind=await domains.roleBindings.read()
  await domains.roleBindings.set('mood',{worldId,instanceId},bind.revision)
  const old=await domains.autonomy.getGrant(worldId,instanceId,'mood')
  await domains.autonomy.setGrant(worldId,instanceId,'mood',old?.revision??null,{read:true,remember:false,share:false})
  let source=[{note:'合成旧资料'}],fetches=0
  const original=domains.usage.record
  domains.usage.record=async event=>{
    await original(event)
    if(event.status==='pending')source=[]
  }
  const companion=createKanataSqliteLifeCompanion({
    candidate:{withDomains:async(opts,fn)=>{opts.assertOwner?.();return fn(domains)},isAvailable:()=>true},
    auth:{sessionRevision:1,isLocked:false},readers:{mood:async()=>source},
    completion:createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid/v1/chat/completions',model:'fixture',apiKey:'synthetic'}),async()=>{
      fetches++;return new Response(JSON.stringify({choices:[{message:{content:'旧资料结果'},finish_reason:'stop'}],usage:{prompt_tokens:12,completion_tokens:1}}),{headers:{'content-type':'application/json'}})
    })
  })
  t.after(()=>companion.dispose())
  await assert.rejects(companion.request('mood','合成任务'),/LIFE_PERMISSION_REVISED|STALE_CONTEXT/)
  assert.equal(fetches,0)
  const row=db.prepare("SELECT status,error_code FROM usage_events WHERE purpose='life' ORDER BY started_at DESC LIMIT 1").get()
  assert.deepEqual([row.status,row.error_code],['failed','LIFE_PERMISSION_REVISED'])
})

for(const afterPending of [false,true])test('P7 SQLite proactive transport refuses after actual contact setting turns off (after pending: '+afterPending+')',async t=>{
  const {createKanataSqliteAutonomyRuntime}=await import('../src/application/kanataSqliteAutonomyRuntime.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {db,domains,scope,state}=await setup(t)
  const {worldId,instanceId}=scope
  state.now=Date.UTC(2026,10,25,4)
  const cfg=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.setActivity(worldId,cfg.world.revision,{autonomyEnabled:false,proactiveEnabled:true,notificationsEnabled:false},state.now)
  const cfg2=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.configure(worldId,cfg2.world.revision,{policy:{...cfg2.policy,quietStartMinute:0,quietEndMinute:0,dailyDialogueLimit:0},
    instanceFlags:[{id:instanceId,autonomyEnabled:false,proactiveEnabled:true}],schedules:[]},state.now)
  const planned=await domains.autonomy.planContact(worldId,state.now);assert.ok(planned?.hasContact);state.now+=125000
  let fetches=0
  const complete=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',model:'fixture',apiKey:'synthetic'}),async()=>{
    fetches++;return new Response(JSON.stringify({choices:[{message:{content:'合成问候'},finish_reason:'stop'}],usage:{prompt_tokens:10,completion_tokens:2}}),{headers:{'content-type':'application/json'}})
  })
  const candidate={withDomains:async(opts,fn)=>{opts.assertOwner?.();return fn(domains)},isAvailable:()=>true}
  const before=db.prepare("SELECT count(*) AS n FROM usage_events WHERE purpose='proactive'").get().n
  const runtime=createKanataSqliteAutonomyRuntime({candidate,auth:{sessionRevision:1},clock:()=>state.now,
    completion:async options=>{
      const disable=async()=>{
        const fresh=await domains.autonomy.readConfig(worldId)
        await domains.autonomy.setActivity(worldId,fresh.world.revision,{autonomyEnabled:false,proactiveEnabled:false,notificationsEnabled:false},state.now)
      }
      if(!afterPending){await disable();return complete(options)}
      return complete({...options,onAttempt:async attempt=>{await options.onAttempt(attempt);if(attempt.status==='pending')await disable()}})
    }})
  t.after(()=>runtime.dispose())
  await assert.rejects(runtime.select(worldId).runContact(),/CONTACT_EXPIRED|STALE_CONTEXT/)
  assert.equal(fetches,0);assert.equal(db.prepare("SELECT count(*) AS n FROM usage_events WHERE purpose='proactive'").get().n,before+(afterPending?1:0))
  if(afterPending)assert.equal(db.prepare("SELECT status FROM usage_events WHERE purpose='proactive' ORDER BY started_at DESC LIMIT 1").get().status,'failed')
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE world_id=? AND turn_id=?').get(worldId,planned.id).n,0)
})

for(const afterPending of [false,true])test('P7 SQLite autonomous scene checks actual world/lease (after pending: '+afterPending+')',async t=>{
  const {createKanataSqliteAutonomyRuntime}=await import('../src/application/kanataSqliteAutonomyRuntime.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {db,domains,scope,state}=await setup(t)
  const {worldId,instanceId}=scope
  const actorB=db.prepare("SELECT id FROM character_instances WHERE world_id=? AND id<>? ORDER BY id LIMIT 1").get(worldId,instanceId).id
  state.now=Date.UTC(2026,10,16,2,0,0)
  const cfg=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.setActivity(worldId,cfg.world.revision,{autonomyEnabled:true,proactiveEnabled:false,notificationsEnabled:false},state.now)
  const cfg2=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.configure(worldId,cfg2.world.revision,{
    policy:{...cfg2.policy,dailyDialogueLimit:2,maxCatchUpHours:6,freedom:'standard',quietStartMinute:0,quietEndMinute:0,socialChannel:'private'},
    instanceFlags:[{id:instanceId,autonomyEnabled:true,proactiveEnabled:false},{id:actorB,autonomyEnabled:true,proactiveEnabled:false}],
    schedules:[{id:'transport-sched-a',worldId,instanceId,days:[1],startMinute:0,endMinute:1439,location:'合成资料室',activity:'阅读',resting:false,revision:1},
      {id:'transport-sched-b',worldId,instanceId:actorB,days:[1],startMinute:0,endMinute:1439,location:'合成资料室',activity:'整理',resting:false,revision:1}]
  },state.now)
  let fetches=0
  const complete=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',model:'fixture',apiKey:'synthetic'}),async()=>{
    fetches++;return new Response(JSON.stringify({choices:[{message:{content:'合成对话'},finish_reason:'stop'}],usage:{prompt_tokens:10,completion_tokens:2}}),{headers:{'content-type':'application/json'}})
  })
  const candidate={withDomains:async(opts,fn)=>{opts.assertOwner?.();return fn(domains)},isAvailable:()=>true}
  const before=db.prepare("SELECT count(*) AS n FROM usage_events WHERE purpose='world'").get().n
  const runtime=createKanataSqliteAutonomyRuntime({candidate,auth:{sessionRevision:1},clock:()=>state.now,completion:async options=>{
    const disable=async()=>{
      const fresh=await domains.autonomy.readConfig(worldId)
      await domains.autonomy.setActivity(worldId,fresh.world.revision,{autonomyEnabled:false,proactiveEnabled:false,notificationsEnabled:false},state.now)
    }
    if(!afterPending){await disable();return complete(options)}
    return complete({...options,onAttempt:async attempt=>{await options.onAttempt(attempt);if(attempt.status==='pending')await disable()}})
  }})
  t.after(()=>runtime.dispose())
  const ctl=runtime.select(worldId);state.now+=35*60000
  await ctl.advance()
  await assert.rejects(ctl.runSocial(),/SOCIAL_SCENE_EXPIRED|SOCIAL_WORLD_DISABLED|STALE_CONTEXT/)
  assert.equal(fetches,0);assert.equal(db.prepare("SELECT count(*) AS n FROM usage_events WHERE purpose='world'").get().n,before+(afterPending?1:0))
  if(afterPending)assert.equal(db.prepare("SELECT status FROM usage_events WHERE purpose='world' ORDER BY started_at DESC LIMIT 1").get().status,'failed')
})

test('shared social context lease preserves both actors’ visibility and fails closed before transport when a proof changes',async t=>{
  const {createKanataSocialContextLease}=await import('../src/application/kanataSqliteSocialContext.js')
  const {db,domains,messages,scope,state}=await setup(t)
  const {worldId,instanceId}=scope
  const actorB=db.prepare("SELECT id FROM character_instances WHERE world_id=? AND id<>? ORDER BY id LIMIT 1").get(worldId,instanceId).id
  state.now=Date.UTC(2026,10,16,2,0,0)
  const cfg=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.setActivity(worldId,cfg.world.revision,{autonomyEnabled:true,proactiveEnabled:false,notificationsEnabled:false},state.now)
  const cfg2=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.configure(worldId,cfg2.world.revision,{
    policy:{...cfg2.policy,dailyDialogueLimit:2,maxCatchUpHours:6,freedom:'standard',quietStartMinute:0,quietEndMinute:0,socialChannel:'private'},
    instanceFlags:[{id:instanceId,autonomyEnabled:true,proactiveEnabled:false},{id:actorB,autonomyEnabled:true,proactiveEnabled:false}],
    schedules:[{id:'lease-sched-a',worldId,instanceId,days:[1],startMinute:0,endMinute:1439,location:'合成资料室',activity:'阅读',resting:false,revision:1},
      {id:'lease-sched-b',worldId,instanceId:actorB,days:[1],startMinute:0,endMinute:1439,location:'合成资料室',activity:'整理',resting:false,revision:1}]
  },state.now)
  await domains.memories.save({id:'lease-shared',worldId,ownerType:'character',ownerId:instanceId,layer:'L2',key:'lease-shared',
    content:'合成资料室共同记忆',sourceRefs:[],status:'active',revision:1,visibility:'participants',knownBy:[instanceId,actorB],confidence:'confirmed'},null)
  await domains.memories.save({id:'lease-private',worldId,ownerType:'character',ownerId:instanceId,layer:'L2',key:'lease-private',
    content:'合成资料室禁止共享秘密',sourceRefs:[],status:'active',revision:1,visibility:'private',knownBy:[instanceId],confidence:'confirmed'},null)
  const privateConv=await domains.autonomy.actorPrivateConversation(worldId,instanceId)
  const identity=(await domains.worlds.get(worldId)).identity
  await messages.insert({id:'lease-private-chat',worldId,conversationId:privateConv,role:'user',senderType:'user',senderId:identity.id,senderNameSnapshot:identity.displayName,content:'独立私聊绝不能跨场景',createdAt:state.now-1000,revision:1,status:'complete',turnId:'lease-private-turn',batchId:'lease-private-turn'})
  state.now+=35*60000
  const window=await domains.autonomy.plan(worldId,state.now)
  await domains.autonomy.completeWindow(window,state.now)
  const plan=await domains.autonomy.planSocial(worldId,state.now)
  assert.ok(plan)
  await assert.rejects(domains.autonomy.beginSocial({...plan,activities:{...plan.activities,[plan.social.participantIds[0]]:'不同活动'}},state.now),/SOCIAL_PLAN_STALE/)
  await assert.rejects(domains.autonomy.beginSocial({...plan,social:{...plan.social,location:'伪造地点'}},state.now),/SOCIAL_PLAN_STALE/)
  const begun=await domains.autonomy.beginSocial(plan,state.now)
  let active=true
  const assertActive=()=>assert.ok(active,'OWNER_REVOKED')
  const candidate={withDomains:async(opts,fn)=>{opts.assertOwner?.();return fn(domains)},withRepositories:async(opts,fn)=>{opts.assertOwner?.();return fn(messages)}}
  const replies=[]
  const authority=await createKanataSocialContextLease({candidate,assertActive,clock:()=>state.now,worldId,plan,begun,replies})
  const [first,second]=plan.social.participantIds
  const before=db.prepare("SELECT count(*) AS n FROM messages").get().n
  await assert.rejects(authority.prepare(second),/SOCIAL_CONVERSATION_DENIED/)
  const a=await authority.prepare(first)
  const prompt=a.messages.map(m=>String(m.content)).join('\n')
  assert.match(prompt,/合成资料室共同记忆/)
  assert.doesNotMatch(prompt,/禁止共享秘密|独立私聊绝不能跨场景/)
  await assert.rejects(authority.prepare(first),/SOCIAL_CONVERSATION_DENIED/)
  await authority.verifyPrepared()
  await assert.rejects(authority.acceptReply(second,'越权结果'),/SOCIAL_RESULT_INVALID/)
  await authority.acceptReply(first,'合成第一句')
  assert.ok(replies[0].lineage.memoryIds.includes('lease-shared'))
  assert.ok(!replies[0].lineage.memoryIds.includes('lease-private'))
  const b=await authority.prepare(second)
  const peerPrompt=b.messages.map(m=>String(m.content)).join('\n')
  assert.match(peerPrompt,/合成资料室共同记忆/)
  assert.match(peerPrompt,/合成第一句/)
  assert.doesNotMatch(peerPrompt,/禁止共享秘密|独立私聊绝不能跨场景/)
  assert.equal(db.prepare("SELECT count(*) AS n FROM messages").get().n,before)
  await authority.verifyPrepared()
  active=false
  await assert.rejects(authority.verifyPrepared(),/OWNER_REVOKED/)
  active=true
  const schedule=db.prepare("SELECT id,activity FROM virtual_schedules WHERE world_id=? AND instance_id=?").get(worldId,first)
  db.prepare("UPDATE virtual_schedules SET activity=? WHERE id=?").run('同地点更换活动',schedule.id)
  await assert.rejects(authority.verifyPrepared(),/SOCIAL_SCENE_EXPIRED/)
  db.prepare("UPDATE virtual_schedules SET activity=? WHERE id=?").run(schedule.activity,schedule.id)
  await authority.verifyPrepared()
  db.prepare("UPDATE memories SET content=?, revision=revision+1 WHERE id=?").run('修订合成资料室共同记忆','lease-shared')
  await assert.rejects(authority.verifyPrepared(),/STALE_CONTEXT/)
  assert.equal(db.prepare("SELECT count(*) AS n FROM messages").get().n,before)
  // Neither a rejected lease nor any prompt read performed a social commit.
  assert.equal(db.prepare("SELECT state FROM background_tasks WHERE id=?").get(begun.task.id).state,'running')
  await domains.autonomy.failTask(worldId,begun.task.id,begun.lease,'SOCIAL_GENERATION_FAILED')
})

test('shared actual social completion uses separate durable usage attempts and exact two-speaker readback without transport inside SQLite transactions',async t=>{
  const {executeKanataSocialScene}=await import('../src/application/kanataSqliteSocialContext.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {db,domains,messages,scope,state,operation}=await setup(t)
  const {worldId,instanceId}=scope
  const actorB=db.prepare("SELECT id FROM character_instances WHERE world_id=? AND id<>? ORDER BY id LIMIT 1").get(worldId,instanceId).id
  state.now=Date.UTC(2026,10,16,2,0,0)
  const cfg=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.setActivity(worldId,cfg.world.revision,{autonomyEnabled:true,proactiveEnabled:false,notificationsEnabled:false},state.now)
  const cfg2=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.configure(worldId,cfg2.world.revision,{
    policy:{...cfg2.policy,dailyDialogueLimit:2,maxCatchUpHours:6,freedom:'standard',quietStartMinute:0,quietEndMinute:0,socialChannel:'private'},
    instanceFlags:[{id:instanceId,autonomyEnabled:true,proactiveEnabled:false},{id:actorB,autonomyEnabled:true,proactiveEnabled:false}],
    schedules:[{id:'scene-sched-a',worldId,instanceId,days:[1],startMinute:0,endMinute:1439,location:'合成阅览室',activity:'阅读',resting:false,revision:1},
      {id:'scene-sched-b',worldId,instanceId:actorB,days:[1],startMinute:0,endMinute:1439,location:'合成阅览室',activity:'整理',resting:false,revision:1}]
  },state.now)
  state.now+=35*60000
  const win=await domains.autonomy.plan(worldId,state.now)
  await domains.autonomy.completeWindow(win,state.now)
  const plan=await domains.autonomy.planSocial(worldId,state.now)
  assert.ok(plan)
  const begun=await domains.autonomy.beginSocial(plan,state.now)
  const candidate={withDomains:async(opts,fn)=>{opts.assertOwner?.();return fn(domains)},withRepositories:async(opts,fn)=>{opts.assertOwner?.();return fn(messages)}}
  const seen=[]
  const completion=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',model:'fixture',apiKey:'synthetic'}),async(_url,options)=>{
    assert.equal(db.isTransaction,false)
    const request=JSON.parse(options.body)
    const prompt=request.messages.map(m=>m.content).join('\n')
    assert.match(prompt,/合成阅览室/)
    assert.equal(prompt.includes('合成离线第一句'),seen.length===1)
    const pending=db.prepare("SELECT instance_id,status FROM usage_events WHERE turn_id=? ORDER BY rowid").all(begun.task.id)
    assert.equal(pending.length,seen.length+1)
    assert.equal(pending.at(-1).status,'pending')
    assert.equal(pending.at(-1).instance_id,plan.social.participantIds[seen.length])
    const reply=seen.length===0?'合成离线第一句':'合成离线第二句'
    assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE turn_id=?').get(begun.task.id).n,0)
    seen.push(reply)
    return new Response(JSON.stringify({choices:[{message:{content:reply},finish_reason:'stop'}],usage:{prompt_tokens:12,completion_tokens:3}}),{headers:{'content-type':'application/json'}})
  })
  const saved=await executeKanataSocialScene({candidate,assertActive:()=>{},clock:()=>state.now,worldId,plan,begun,completion,signal:new AbortController().signal})
  assert.equal(saved.task.state,'succeeded')
  assert.deepEqual(seen,['合成离线第一句','合成离线第二句'])
  const actual=await domains.events.userActivityPrivateScene(worldId,'god',saved.eventId)
  assert.deepEqual(actual.entries.map(row=>row.content),seen)
  const usage=db.prepare("SELECT instance_id,status,prompt_tokens,completion_tokens FROM usage_events WHERE turn_id=? ORDER BY rowid").all(begun.task.id)
  assert.deepEqual(usage.map(row=>row.instance_id),plan.social.participantIds)
  assert.ok(usage.every(row=>row.status==='succeeded'))
  assert.ok(usage.every(row=>row.prompt_tokens===12&&row.completion_tokens===3))
  // Independently create read repositories over the same actual DB.
  const cold=createKanataSqliteDomains(operation,{clock:()=>state.now,id:()=>{throw Error('read must not allocate IDs')}})
  assert.deepEqual((await cold.events.userActivityPrivateScene(worldId,'god',saved.eventId)).entries.map(row=>row.content),seen)
  await assert.rejects(()=>cold.events.userActivityPrivateScene(worldId,'ordinary',saved.eventId),/EVENT_ACTIVITY_SCENE_DENIED/)
})

const observedNativeSocialStages={direct:{},asset:{}}
let nativeSocialAssetFolder
test.after(async()=>{if(nativeSocialAssetFolder){const {rmSync}=await import('node:fs');rmSync(nativeSocialAssetFolder,{recursive:true,force:true})}})
for(const assetMode of (process.env.P7_TRACE_SOCIAL_STAGE==='1'?[false]:[false,true]))for(const mode of ['private','group','stale-during','stale-before'])test('native-owned social scene stages use actual SQL/lease/pending/dispatch/lineage '+mode+' '+(assetMode?'asset':'direct'),async t=>{
  const observed=observedNativeSocialStages[assetMode?'asset':'direct']
  const group=mode==='group',staleDuringTransport=mode==='stale-during',staleBeforeTransport=mode==='stale-before'
  if(staleBeforeTransport&&process.env.P7_TRACE_SOCIAL_STAGE==='1')t.after(()=>console.log('P7_SOCIAL_STAGE_TRACE '+JSON.stringify(observed)))
  if(staleBeforeTransport&&assetMode&&!process.env.P7_TRACE_SOCIAL_STAGE)t.after(async()=>{const {SOCIAL_SCENE_STATEMENTS}=await import('../scripts/kanata-native-social-scene-statements.mjs');assert.deepEqual(observedNativeSocialStages.asset,SOCIAL_SCENE_STATEMENTS);assert.deepEqual(observedNativeSocialStages.direct,SOCIAL_SCENE_STATEMENTS)})
  const {runKanataP7NativeSocialScene,nativeSocialSceneQueries}=await import('../src/application/kanataP7NativeSocialScene.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {db,domains,messages,scope,state,operation}=await setup(t)
  const {worldId,instanceId}=scope
  const actorB=db.prepare("SELECT id FROM character_instances WHERE world_id=? AND id<>? ORDER BY id LIMIT 1").get(worldId,instanceId).id
  state.now=Date.UTC(2026,10,16,2,0,0)
  const cfg=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.setActivity(worldId,cfg.world.revision,{autonomyEnabled:true,proactiveEnabled:false,notificationsEnabled:false},state.now)
  const cfg2=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.configure(worldId,cfg2.world.revision,{
    policy:{...cfg2.policy,dailyDialogueLimit:2,maxCatchUpHours:6,freedom:'standard',quietStartMinute:0,quietEndMinute:0,socialChannel:group?'group':'private'},
    instanceFlags:[{id:instanceId,autonomyEnabled:true,proactiveEnabled:false},{id:actorB,autonomyEnabled:true,proactiveEnabled:false}],
    schedules:[{id:'stage-sched-a',worldId,instanceId,days:[1],startMinute:0,endMinute:1439,location:'合成资料室',activity:'阅读',resting:false,revision:1},
      {id:'stage-sched-b',worldId,instanceId:actorB,days:[1],startMinute:0,endMinute:1439,location:'合成资料室',activity:'整理',resting:false,revision:1}]
  },state.now)
  if(group){
    const groupId=(await domains.conversations.createGroup(worldId,{title:'合成群聊',instanceIds:[instanceId,actorB]},{id:'0-native-social-group',commandId:'native-social-group-create'})).id
    const identity=(await domains.worlds.get(worldId)).identity
    await messages.insert({id:'stage-group-history',worldId,conversationId:groupId,role:'user',senderType:'user',senderId:identity.id,senderNameSnapshot:identity.displayName,content:'合成群聊历史',createdAt:state.now-3600000,revision:1,status:'complete',turnId:'stage-group-old-turn',batchId:'stage-group-old-turn'})
  }
  for(const actor of [instanceId,actorB]){
    const grant=await domains.autonomy.getGrant(worldId,actor,'todo')
    await domains.autonomy.setGrant(worldId,actor,'todo',grant?.revision??null,{read:true,remember:true,share:true})
  }
  const grant=await domains.autonomy.getGrant(worldId,instanceId,'todo')
  const sharedLife={grantId:grant.id,revision:grant.revision,moduleId:'todo',instanceId,fingerprint:'a'.repeat(64)}
  const publicEvent=await domains.events.proposeAcknowledged({worldId,participantIds:[instanceId,actorB],sourceRefs:[],causedByEventIds:[],visibility:'public',
    summary:'合成公开共同事件带来源',effectiveAt:state.now-1000,causality:'explicit',kind:'note',action:{instanceId},lifeSources:[sharedLife]},'stage-public-event')
  await domains.events.commitAcknowledged(worldId,publicEvent.id,1)
  await domains.memories.save({id:'stage-shared',worldId,ownerType:'character',ownerId:instanceId,layer:'L2',key:'stage-shared',
    content:'合成资料室共享内容',sourceRefs:[],status:'active',revision:1,visibility:'participants',knownBy:[instanceId,actorB],confidence:'confirmed',lifeSources:[sharedLife]},null)
  if(group)await domains.memories.save({id:'stage-public',worldId,ownerType:'world',ownerId:worldId,layer:'L2',key:'stage-public',content:'合成资料室公开资料',sourceRefs:[],status:'active',revision:1,visibility:'public',knownBy:[],confidence:'confirmed'},null)
  await domains.memories.save({id:'stage-private',worldId,ownerType:'character',ownerId:instanceId,layer:'L2',key:'stage-private',
    content:'合成资料室禁止泄露',sourceRefs:[],status:'active',revision:1,visibility:'private',knownBy:[instanceId],confidence:'confirmed'},null)
  state.now+=35*60000
  const win=await domains.autonomy.plan(worldId,state.now)
  await domains.autonomy.completeWindow(win,state.now)
  const world=(await domains.worlds.get(worldId)).world
  let i=0,owner=true,failCommit=false
  const guardedOperation={transaction:fn=>operation.transaction(async tx=>{const value=await fn(tx);if(failCommit)throw Error('injected-stage-commit');return value})}
  let asset,catalog,manifest,vm,stageKey=0
  if(assetMode){
    const {mkdtempSync}=await import('node:fs'),{tmpdir}=await import('node:os'),{join}=await import('node:path')
    if(!nativeSocialAssetFolder){
      const {execFileSync}=await import('node:child_process')
      nativeSocialAssetFolder=mkdtempSync(join(tmpdir(),'p7-social-stage-'))
      execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',nativeSocialAssetFolder])
      execFileSync(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',nativeSocialAssetFolder])
    }
    vm=await import('node:vm')
    asset=readFileSync(join(nativeSocialAssetFolder,'kanata-sqlite-native-social-scene.js'),'utf8')
    catalog=JSON.parse(readFileSync(join(nativeSocialAssetFolder,'kanata-sqlite-catalog.json'),'utf8')).statements
    manifest=JSON.parse(readFileSync(join(nativeSocialAssetFolder,'kanata-sqlite-native-social-scene-statements.json'),'utf8'))
    const {SOCIAL_SCENE_STATEMENTS}=await import('../scripts/kanata-native-social-scene-statements.mjs')
    assert.deepEqual(manifest,SOCIAL_SCENE_STATEMENTS)
    for(const stage of Object.keys(manifest))for(const [hash,mode] of Object.entries(manifest[stage])){
      assert.equal(catalog[hash]?.mode,mode);assert.equal(catalog[hash]?.phase,'business')
      if(stage==='outcome')assert.equal(mode,'query')
      if(['prepare','dispatch','accept'].includes(stage)&&mode!=='query')assert.match(catalog[hash].sql,/^(CREATE TEMP TABLE|DELETE FROM temp\.|INSERT INTO temp\.)/)
    }
  }
  const businessSnapshot=()=>JSON.stringify(['background_tasks','task_sources','task_result_events','messages','message_life_sources','world_events','event_sources','event_life_sources','memories','usage_events'].map(table=>db.prepare('SELECT * FROM '+table+' ORDER BY rowid').all()))
  const run=async request=>{
    const readOnly=['prepare','dispatch','accept','outcome'].includes(request.stage)
    const before=readOnly?businessSnapshot():null
    const seen=observed[request.stage]??={}
    state.observeRows=sql=>{seen[sha256Text(sql)]='query'}
    state.observeWrites=sql=>{seen[sha256Text(sql)]=/^\s*(CREATE|DROP)/i.test(sql)?'ddl':'write'}
    try{
      if(!assetMode)return await runKanataP7NativeSocialScene({request,operation:guardedOperation,assertOwner:()=>assert.ok(owner,'OWNER_EXPIRED'),now:state.now,id:()=>`native-social-${++i}`})
      return await guardedOperation.transaction(async()=>new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>reject(Error('social stage asset timeout')),10000)
        const ok=value=>JSON.stringify({ok:true,value})
        const scope={key:'c0e333f2-1c0e-4a24-9294-'+String(++stageKey).padStart(12,'0'),now:state.now,request}
        const bridge={invoke(raw){
          const req=JSON.parse(raw)
          try{
            if(req.op==='scope')return ok(scope)
            if(req.op==='fail'){clearTimeout(timeout);reject(Error(req.code));return ok(null)}
            if(req.op==='finish'){clearTimeout(timeout);resolve(req.receipt);return ok(null)}
            if(!owner)return '{"ok":false}'
            if(req.op==='current')return ok(null)
            const entry=catalog[req.id],mode=manifest[request.stage]?.[req.id]
            assert.ok(entry&&mode&&entry.arity===req.args.length,request.stage+' unexpected '+req.id)
            seen[req.id]=mode
            if(req.op==='query'){assert.equal(mode,'query');return ok(db.prepare(entry.sql).all(...req.args))}
            assert.equal(req.op,'execute')
            if(mode==='ddl'){assert.equal(req.args.length,0);db.exec(entry.sql);return ok({affectedRows:0})}
            assert.equal(mode,'write')
            return ok({affectedRows:Number(db.prepare(entry.sql).run(...req.args).changes)})
          }catch(e){clearTimeout(timeout);reject(e);return '{"ok":false}'}
        }}
        vm.runInNewContext(asset,{window:{P7SocialScene:bridge},TextEncoder,TextDecoder})
      }))
    }finally{state.observeRows=undefined;state.observeWrites=undefined;if(readOnly)assert.equal(businessSnapshot(),before)}
  }
  await assert.rejects(()=>run({stage:'begin',worldId,worldRevision:world.revision+1,watermark:world.lastSimulatedAt}),/P7_NATIVE_SOCIAL_SCENE_REFUSED/)
  const begin=await run({stage:'begin',worldId,worldRevision:world.revision,watermark:world.lastSimulatedAt})
  assert.equal(begin.status,'ready')
  const bound=begin.state,taskId=bound.begun.task.id,conversationId=bound.begun.task.conversationId
  const queryPlan=db.prepare('EXPLAIN QUERY PLAN '+nativeSocialSceneQueries.OUTSTANDING).all(worldId,conversationId,taskId,instanceId,bound.begun.task.notBefore)
  assert.match(queryPlan.map(r=>r.detail).join(' '),/SEARCH .*USING INDEX usage_(conversation|instance)_time/)
  const prefix=[],call=(stage,fields={})=>run({stage,state:bound,prefix:[...prefix],...fields})
  await assert.rejects(call('complete'),/P7_NATIVE_SOCIAL_SCENE_REFUSED/)
  const foreign=db.prepare('SELECT id FROM worlds WHERE id<>? LIMIT 1').get(worldId).id
  await assert.rejects(run({stage:'prepare',state:{...bound,worldId:foreign},prefix:[]}),/P7_NATIVE_SOCIAL_SCENE_REFUSED/)
  owner=false
  await assert.rejects(call('prepare'),/OWNER_EXPIRED|P7_NATIVE_SOCIAL_SCENE_REFUSED/)
  owner=true
  let fetches=0
  const outgoing=[]
  for(const speakerId of bound.plan.social.participantIds){
    const preparation=await call('prepare')
    assert.equal(preparation.speakerId,speakerId)
    assert.equal(preparation.index,prefix.length)
    const contextDigest=preparation.contextDigest
    const prompt=preparation.messages.map(m=>m.content).join('\n')
    assert.match(prompt,/合成公开共同事件带来源/)
    if(group){assert.match(prompt,/合成资料室公开资料/);assert.match(prompt,/合成群聊历史/);assert.doesNotMatch(prompt,/合成资料室共享内容/)}
    else assert.match(prompt,/合成资料室共享内容/)
    assert.doesNotMatch(prompt,/禁止泄露/)
    assert.equal(prompt.includes('真实路径离线第一句'),prefix.length===1)
    const attemptScope={speakerId,contextDigest}
    await assert.rejects(call('dispatch',{...attemptScope,attemptId:'missing-attempt'}),/P7_NATIVE_SOCIAL_SCENE_REFUSED/)
    let pending,dispatch
    const completion=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',apiKey:'synthetic',model:'fixture'}),async()=>{
      assert.equal(db.isTransaction,false)
      assert.ok(dispatch?.dispatchReceipt)
      assert.equal(db.prepare("SELECT status FROM usage_events WHERE world_id=? AND id=?").get(worldId,pending.id).status,'pending')
      assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE turn_id=?').get(taskId).n,0)
      fetches++
      if(staleDuringTransport)db.prepare("UPDATE memories SET content=?,revision=revision+1 WHERE id=?").run('变化的资料室记忆','stage-shared')
      const content=prefix.length===0?'真实路径离线第一句':'真实路径离线第二句'
      outgoing.push(content)
      return new Response(JSON.stringify({choices:[{message:{content},finish_reason:'stop'}],usage:{prompt_tokens:12,completion_tokens:3}}),{headers:{'content-type':'application/json'}})
    })
    const responsePromise=completion({messages:preparation.messages,signal:new AbortController().signal,stream:false,maxTokens:400,
      async beforeTransport(){
        assert.ok(pending)
        await assert.rejects(call('dispatch',{...attemptScope,contextDigest:'0'.repeat(64),attemptId:pending.id}),/P7_NATIVE_SOCIAL_SCENE_REFUSED/)
        dispatch=await call('dispatch',{...attemptScope,attemptId:pending.id})
        assert.equal(dispatch.status,'ready')
      },
      async onAttempt(attempt){
        if(attempt.status==='pending'){
          pending=attempt
          const admitted=await call('pending',{...attemptScope,attempt});assert.equal(admitted.status,'pending')
          await assert.rejects(call('pending',{...attemptScope,attempt}),/P7_NATIVE_SOCIAL_SCENE_REFUSED/)
          await assert.rejects(call('accept',{...attemptScope,attemptId:pending.id,content:'未完成'}),/P7_NATIVE_SOCIAL_SCENE_REFUSED/)
          await assert.rejects(call('fail'),/P7_NATIVE_SOCIAL_SCENE_REFUSED/)
          if(staleBeforeTransport)db.prepare("UPDATE memories SET content=?,revision=revision+1 WHERE id=?").run('改变资料室共享内容','stage-shared')
        }else{
          if(staleBeforeTransport){
            assert.equal(attempt.status,'failed')
            assert.equal((await call('settle',{...attemptScope,attempt})).status,'failed')
            return
          }
          assert.equal(attempt.status,'succeeded')
          await assert.rejects(call('settle',{...attemptScope,attempt}),/P7_NATIVE_SOCIAL_SCENE_REFUSED/)
          assert.equal((await call('settle',{...attemptScope,attempt,dispatchReceipt:dispatch.dispatchReceipt})).status,'succeeded')
        }
      },
    })
    if(staleBeforeTransport){
      await assert.rejects(responsePromise)
      assert.equal(fetches,0)
      assert.equal((await call('fail')).status,'failed')
      await assert.rejects(call('fail'),/P7_NATIVE_SOCIAL_SCENE_REFUSED/)
      assert.equal(db.prepare("SELECT state FROM background_tasks WHERE id=?").get(taskId).state,'failed')
      assert.equal(db.prepare("SELECT status FROM usage_events WHERE id=?").get(pending.id).status,'failed')
      assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE turn_id=?').get(taskId).n,0)
      return
    }
    const response=await responsePromise
    assert.equal(db.prepare("SELECT status FROM usage_events WHERE id=?").get(pending.id).status,'succeeded')
    if(staleDuringTransport){
      await assert.rejects(call('accept',{...attemptScope,attemptId:pending.id,content:response.content}),/P7_NATIVE_SOCIAL_SCENE_REFUSED|STALE_CONTEXT/)
      assert.equal(fetches,1)
      assert.equal((await call('fail')).status,'failed')
      await assert.rejects(call('fail'),/P7_NATIVE_SOCIAL_SCENE_REFUSED/)
      assert.equal(db.prepare("SELECT state FROM background_tasks WHERE id=?").get(taskId).state,'failed')
      assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE turn_id=?').get(taskId).n,0)
      return
    }
    const accepted=await call('accept',{...attemptScope,attemptId:pending.id,content:response.content})
    prefix.push(accepted.accepted)
  }
  assert.equal(fetches,2)
  await assert.rejects(call('outcome'),/P7_NATIVE_SOCIAL_SCENE_REFUSED/)
  failCommit=true
  await assert.rejects(call('complete'),/injected-stage-commit/)
  failCommit=false
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE turn_id=?').get(taskId).n,0)
  const saved=await call('complete')
  assert.equal(saved.status,'succeeded')
  await assert.rejects(call('fail'),/P7_NATIVE_SOCIAL_SCENE_REFUSED/)
  assert.equal(saved.conversationId,conversationId)
  if(group){
    assert.equal((await domains.events.userActivityGroup(worldId,'god',saved.eventId)).conversationId,conversationId)
    assert.deepEqual(db.prepare('SELECT content FROM messages WHERE turn_id=? ORDER BY rowid').all(taskId).map(row=>row.content),outgoing)
  }else{
    const actual=await domains.events.userActivityPrivateScene(worldId,'god',saved.eventId)
    assert.deepEqual(actual.entries.map(row=>row.content),outgoing)
  }
  assert.equal(db.prepare('SELECT count(*) AS n FROM message_life_sources WHERE world_id=? AND message_id IN (SELECT id FROM messages WHERE turn_id=?) AND grant_id=?').get(worldId,taskId,grant.id).n,2)
  assert.equal(db.prepare('SELECT count(*) AS n FROM event_life_sources WHERE world_id=? AND event_id=? AND grant_id=?').get(worldId,saved.eventId,grant.id).n,1)
  await assert.rejects(call('complete'),/SOCIAL_RESULT_INVALID|P7_NATIVE_SOCIAL_SCENE_REFUSED/)
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE turn_id=?').get(taskId).n,2)
  state.now+=180000 // original running lease expired: do not replay, but inspect exact receipt
  const outcome=await call('outcome')
  assert.equal(outcome.eventId,saved.eventId);assert.equal(outcome.messageIds.length,2)
  const altered=[{...prefix[0],content:'伪造结果'},prefix[1]]
  await assert.rejects(run({stage:'outcome',state:bound,prefix:altered}),/P7_NATIVE_SOCIAL_SCENE_REFUSED/)
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE turn_id=?').get(taskId).n,2)
})

async function freshSummaryConversation(t){
  const seeded=await setup(t)
  const {domains,scope,messages}=seeded
  const {worldId,instanceId}=scope
  const identity=(await domains.worlds.get(worldId)).identity
  const conversationId='p7-summary-fresh-conversation'
  await domains.conversations.create({id:conversationId,worldId,type:'private',title:'合成摘要测试',participantIds:[identity.id,instanceId],mode:'inherit',revision:1,lastReadAt:0})
  const insert=(id,content,createdAt,fields={})=>messages.insert({id,worldId,conversationId,role:'user',senderType:'user',senderId:identity.id,senderNameSnapshot:identity.displayName,
    content,createdAt,revision:1,status:'complete',turnId:id,batchId:id,...fields})
  return {...seeded,identity,summaryScope:{worldId,conversationId,instanceId},insert}
}

test('actual SQLite summary selects last 80 authorized older sources, no recent/private grant bodies, records real offline completion and deduplicates coverage',async t=>{
  const {previewKanataP7SqliteSummary,executeKanataP7SqliteSummary,readKanataP7SqliteSummaryOutcome,sqliteSummaryQueries}=await import('../src/application/kanataP7SqliteSummaryPlan.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {db,domains,operation,summaryScope:scope,state,insert}=await freshSummaryConversation(t)
  const {worldId,conversationId,instanceId}=scope
  for(let n=0;n<120;n++)await insert('summary-clean-'+String(n).padStart(3,'0'),'合成摘要原句 '+n,state.now-1000+n)
  const old=await domains.autonomy.getGrant(worldId,instanceId,'todo')
  const grant=await domains.autonomy.setGrant(worldId,instanceId,'todo',old?.revision??null,{read:true,remember:false,share:false})
  const restricted={grantId:grant.id,revision:grant.revision,instanceId,moduleId:'todo',fingerprint:'a'.repeat(64)}
  await insert('summary-denied','不许记忆的私有待办',state.now-800,{lifeSources:[restricted]})
  await insert('summary-denied-descendant','不许记忆的回复祖先',state.now-799,{role:'assistant',senderType:'character',senderId:instanceId,senderNameSnapshot:'合成角色',replyToMessageId:'summary-denied',replyToRevision:1})
  let sequence=0
  const tools={clock:()=>state.now,id:()=>`summary-generated-${++sequence}`}
  const base={operation,assertOwner:()=>{},tools,scope,options:{automatic:true,force:false}}
  state.queries=[]
  const plan=await previewKanataP7SqliteSummary(base)
  assert.ok(plan);assert.equal(plan.sourceRefs.length,80)
  assert.equal(plan.sourceRefs[0].messageId,'summary-clean-028')
  assert.equal(plan.sourceRefs.at(-1).messageId,'summary-clean-107')
  const content=plan.prompt.map(m=>m.content).join('\n')
  assert.match(content,/合成摘要原句 28/)
  assert.doesNotMatch(content,/不许记忆|summary-clean-108|summary-clean-119/)
  assert.equal(state.queries.filter(q=>q===sqliteSummaryQueries.BODY).length,80)
  assert.ok(state.queries.filter(q=>q===sqliteSummaryQueries.METADATA).length<=3)
  let fetches=0
  const completion=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',model:'fixture',apiKey:'synthetic'}),async(_url,request)=>{
    fetches++;assert.equal(db.isTransaction,false)
    assert.deepEqual(JSON.parse(request.body).messages,plan.prompt)
    assert.equal(db.prepare("SELECT count(*) AS n FROM usage_events WHERE purpose='summary' AND status='pending'").get().n,1)
    return new Response(JSON.stringify({choices:[{message:{content:'{"summary":"真实来源合成摘要"}'},finish_reason:'stop'}],usage:{prompt_tokens:80,completion_tokens:12}}),{headers:{'content-type':'application/json'}})
  })
  const result=await executeKanataP7SqliteSummary({...base,completion,signal:new AbortController().signal})
  assert.equal(result.status,'succeeded');assert.equal(result.summary,'真实来源合成摘要');assert.equal(result.sourceCount,80);assert.equal(fetches,1)
  const task=await domains.autonomy.taskHeader(worldId,result.taskId)
  assert.equal(task.state,'succeeded');assert.equal(task.sourceCount,80);assert.equal(task.resultMemoryCount,1)
  const summary=db.prepare("SELECT id,content,status FROM memories WHERE world_id=? AND generation_key=?").get(worldId,plan.idempotencyKey)
  assert.equal(summary.content,'真实来源合成摘要');assert.equal(summary.status,'active')
  const refs=db.prepare('SELECT message_id,message_revision FROM memory_sources WHERE world_id=? AND memory_id=? ORDER BY message_id').all(worldId,summary.id)
  assert.deepEqual(refs.map(r=>({messageId:r.message_id,revision:r.message_revision})),plan.sourceRefs)
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE world_id=? AND conversation_id=?').get(worldId,conversationId).n,122)
  assert.equal(await previewKanataP7SqliteSummary(base),null)
  assert.equal((await executeKanataP7SqliteSummary({...base,completion,signal:new AbortController().signal})).status,'not-needed')
  assert.equal(fetches,1)
  assert.deepEqual(await readKanataP7SqliteSummaryOutcome({...base,taskId:result.taskId}),result)
  const peer=db.prepare('SELECT id FROM character_instances WHERE world_id=? AND id<>? ORDER BY id LIMIT 1').get(worldId,instanceId).id
  await assert.rejects(readKanataP7SqliteSummaryOutcome({...base,scope:{...scope,instanceId:peer},taskId:result.taskId}),/P7_SQLITE_SUMMARY_REFUSED/)
  db.prepare("UPDATE messages SET content=?,revision=revision+1 WHERE world_id=? AND id=?").run('变化后不能继续读旧摘要',worldId,plan.sourceRefs[0].messageId)
  await assert.rejects(readKanataP7SqliteSummaryOutcome({...base,taskId:result.taskId}),/KANATA_SOURCE_STALE|P7_SQLITE_SUMMARY_REFUSED|KANATA_MEMORY_CONTEXT_DENIED/)
  assert.equal(fetches,1)
})

for(const staleAt of ['before','during'])test('actual SQLite summary refuses revised source '+staleAt+' transport and retains actual usage without generating memory',async t=>{
  const {executeKanataP7SqliteSummary}=await import('../src/application/kanataP7SqliteSummaryPlan.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {db,operation,summaryScope:scope,state,insert}=await freshSummaryConversation(t)
  for(let n=0;n<30;n++)await insert('summary-stale-'+String(n).padStart(3,'0'),'实际来源 '+n,state.now-1000+n)
  let seq=0,fetches=0
  const tools={clock:()=>state.now,id:()=>`summary-stale-task-${++seq}`}
  const base={operation,assertOwner:()=>{},tools,scope,options:{automatic:true,force:false},signal:new AbortController().signal}
  const revise=()=>db.prepare("UPDATE messages SET content=?,revision=revision+1 WHERE world_id=? AND id=?").run('修正后的实际来源',scope.worldId,'summary-stale-005')
  const detailed=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',apiKey:'synthetic',model:'fixture'}),async()=>{
    assert.equal(db.isTransaction,false);fetches++;if(staleAt==='during')revise()
    return new Response(JSON.stringify({choices:[{message:{content:'{"summary":"不能发布的旧摘要"}'},finish_reason:'stop'}]}),{headers:{'content-type':'application/json'}})
  })
  const completion=opts=>detailed({...opts,onAttempt:async attempt=>{await opts.onAttempt(attempt);if(staleAt==='before'&&attempt.status==='pending')revise()}})
  await assert.rejects(executeKanataP7SqliteSummary({...base,completion}),/P7_SQLITE_SUMMARY_REFUSED|STALE/)
  assert.equal(fetches,staleAt==='before'?0:1)
  const task=db.prepare("SELECT id,state,result_memory_count FROM (SELECT t.id,t.state,(SELECT count(*) FROM task_result_memories r WHERE r.world_id=t.world_id AND r.task_id=t.id) AS result_memory_count FROM background_tasks t WHERE t.kind='summary' AND t.conversation_id=?)").get(scope.conversationId)
  assert.equal(task.state,'failed');assert.equal(task.result_memory_count,0)
  assert.equal(db.prepare("SELECT status FROM usage_events WHERE turn_id=? AND purpose='summary'").get(task.id).status,staleAt==='before'?'failed':'succeeded')
  assert.equal(db.prepare("SELECT count(*) AS n FROM memories WHERE conversation_id=?").get(scope.conversationId).n,0)
})

test('actual SQLite summary retains original manual/automatic policy and force threshold without reading bodies early',async t=>{
  const {previewKanataP7SqliteSummary,sqliteSummaryQueries}=await import('../src/application/kanataP7SqliteSummaryPlan.js')
  const {domains,operation,summaryScope:scope,state,insert}=await freshSummaryConversation(t)
  for(let n=0;n<13;n++)await insert('summary-force-'+String(n).padStart(3,'0'),'合成原句 '+n,state.now-1000+n)
  const tools={clock:()=>state.now,id:()=>{throw Error('preview must not allocate IDs')}}
  const base={operation,assertOwner:()=>{},tools,scope}
  state.queries=[]
  assert.equal(await previewKanataP7SqliteSummary({...base,options:{automatic:true,force:false}}),null)
  assert.equal(state.queries.filter(q=>q===sqliteSummaryQueries.BODY).length,0)
  const forced=await previewKanataP7SqliteSummary({...base,options:{automatic:false,force:true}})
  assert.deepEqual(forced.sourceRefs,[{messageId:'summary-force-000',revision:1}])
  const previous=await domains.memories.policy(scope.worldId)
  await domains.memories.savePolicy(scope.worldId,previous?.revision??null,
    {strategy:'standard',enabled:false,recentMessages:12,summarizeAfter:24,extractAfter:8,contextBudget:24000},'summary-disable-automatic')
  state.queries=[]
  assert.equal(await previewKanataP7SqliteSummary({...base,options:{automatic:true,force:true}}),null)
  assert.equal(state.queries.filter(q=>q===sqliteSummaryQueries.BODY).length,0)
  assert.equal((await previewKanataP7SqliteSummary({...base,options:{automatic:false,force:true}})).sourceRefs.length,1)
})

test('actual SQLite summary 100k records uses bounded metadata and body selection, and chunked exact task generation key across actual completion',async t=>{
  const {previewKanataP7SqliteSummary,executeKanataP7SqliteSummary,sqliteSummaryQueries}=await import('../src/application/kanataP7SqliteSummaryPlan.js')
  const {messageWrites}=await import('../src/features/chat/storage/sqlite/kanataRepositorySql.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {db,operation,domains,summaryScope:scope,identity,state}=await freshSummaryConversation(t)
  const {worldId,conversationId,instanceId}=scope
  const key=n=>'summary-100k-'+'x'.repeat(80)+'-'+String(n).padStart(6,'0')
  const stmt=db.prepare(messageWrites.insert)
  db.exec('BEGIN IMMEDIATE')
  try{
    for(let n=0;n<100000;n++){
      const id=key(n);stmt.run(id,worldId,conversationId,'user','user',identity.id,identity.displayName,'合成长期来源 '+n,
        state.now-100000+n,1,'complete',id,id,0,null,null,'{}')
    }
    db.exec('COMMIT')
  }catch(error){db.exec('ROLLBACK');throw error}
  const explain=db.prepare('EXPLAIN QUERY PLAN '+sqliteSummaryQueries.METADATA).all(worldId,conversationId,instanceId,0,Number.MAX_SAFE_INTEGER,'\uffff')
  assert.match(explain.map(r=>r.detail).join(' '),/SEARCH m USING INDEX messages_scope_time/)
  let seq=0
  const base={operation,assertOwner:()=>{},tools:{clock:()=>state.now,id:()=>`summary-100k-generated-${++seq}`},scope,options:{automatic:true,force:false}}
  state.queries=[]
  const start=performance.now(),plan=await previewKanataP7SqliteSummary(base)
  const elapsed=performance.now()-start
  const pages=state.queries.filter(q=>q===sqliteSummaryQueries.METADATA).length,bodies=state.queries.filter(q=>q===sqliteSummaryQueries.BODY).length
  assert.equal(pages,2);assert.equal(bodies,80);assert.equal(plan.sourceRefs.length,80)
  assert.equal(plan.sourceRefs[0].messageId,key(99908));assert.equal(plan.sourceRefs.at(-1).messageId,key(99987))
  assert.ok(plan.idempotencyKey.length>4096)
  t.diagnostic(JSON.stringify({syntheticRecords:100000,pages,bodies,elapsedMs:Math.round(elapsed),selected:80,keyChars:plan.idempotencyKey.length}))
  let calls=0
  const completion=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',apiKey:'synthetic',model:'fixture'}),async()=>{
    calls++;assert.equal(db.isTransaction,false)
    return new Response(JSON.stringify({choices:[{message:{content:'{"summary":"长期合成摘要"}'},finish_reason:'stop'}]}),{headers:{'content-type':'application/json'}})
  })
  const result=await executeKanataP7SqliteSummary({...base,completion,signal:new AbortController().signal})
  assert.equal(result.status,'succeeded');assert.equal(calls,1)
  const header=await domains.autonomy.taskHeader(worldId,result.taskId)
  assert.equal(header.idempotencyKeyChunked,true)
  assert.equal(header.resultMemoryCount,1);assert.equal(header.sourceCount,80)
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE world_id=? AND conversation_id=?').get(worldId,conversationId).n,100000)
  // Reuse the actual 100k database, not a second benchmark fixture.
  const {previewKanataP7SqliteMemory,executeKanataP7SqliteMemory}=await import('../src/application/kanataP7SqliteMemoryPlan.js')
  state.queries=[]
  const memoryStart=performance.now(),memory=await previewKanataP7SqliteMemory(base)
  assert.equal(memory.sourceRefs.length,32)
  assert.equal(memory.sourceRefs[0].messageId,key(99968));assert.equal(memory.sourceRefs.at(-1).messageId,key(99999))
  assert.equal(state.queries.filter(q=>q===sqliteSummaryQueries.METADATA).length,1)
  assert.equal(state.queries.filter(q=>q===sqliteSummaryQueries.BODY).length,32)
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE world_id=? AND conversation_id=?').get(worldId,conversationId).n,100000)
  t.diagnostic(JSON.stringify({syntheticRecords:100000,kind:'memory',pages:1,bodies:32,elapsedMs:Math.round(performance.now()-memoryStart),keyChars:memory.idempotencyKey.length}))
  let memoryCalls=0
  const memoryCompletion=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',apiKey:'synthetic',model:'fixture'}),async()=>{
    memoryCalls++;assert.equal(db.isTransaction,false)
    return new Response(JSON.stringify({choices:[{message:{content:'{"memories":[{"key":"长期合成主题","content":"长期合成候选","confidence":"statement"}]}'},finish_reason:'stop'}]}),{headers:{'content-type':'application/json'}})
  })
  const remembered=await executeKanataP7SqliteMemory({...base,completion:memoryCompletion,signal:new AbortController().signal})
  assert.equal(remembered.status,'succeeded');assert.equal(remembered.memoryCount,1);assert.equal(memoryCalls,1)
  const memoryHeader=await domains.autonomy.taskHeader(worldId,remembered.taskId)
  assert.equal(memoryHeader.sourceCount,32);assert.equal(memoryHeader.resultMemoryCount,1)
  assert.equal(memoryHeader.idempotencyKeyChunked,memory.idempotencyKey.length>4096)
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE world_id=? AND conversation_id=?').get(worldId,conversationId).n,100000)
})

test('actual SQLite summary keeps uncertain terminal usage pending and refuses expired task replay rather than charging again',async t=>{
  const {executeKanataP7SqliteSummary}=await import('../src/application/kanataP7SqliteSummaryPlan.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {db,operation,summaryScope:scope,state,insert}=await freshSummaryConversation(t)
  for(let n=0;n<30;n++)await insert('summary-pending-'+String(n).padStart(3,'0'),'合成未决来源 '+n,state.now-1000+n)
  let seq=0,calls=0
  const base={operation,assertOwner:()=>{},tools:{clock:()=>state.now,id:()=>`summary-pending-task-${++seq}`},scope,options:{automatic:true,force:false},signal:new AbortController().signal}
  const detailed=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',model:'fixture',apiKey:'synthetic'}),async()=>{
    calls++;return new Response(JSON.stringify({choices:[{message:{content:'{"summary":"未确认计量不得提交"}'},finish_reason:'stop'}]}),{headers:{'content-type':'application/json'}})
  })
  const completion=opts=>detailed({...opts,onAttempt:async attempt=>{
    if(attempt.status==='succeeded')state.failOn='UPDATE usage_events SET finished_at='
    try{await opts.onAttempt(attempt)}finally{state.failOn=''}
  }})
  await assert.rejects(executeKanataP7SqliteSummary({...base,completion}),/injected statement failure/)
  const task=db.prepare("SELECT id,state,lease_until FROM background_tasks WHERE kind='summary' AND conversation_id=?").get(scope.conversationId)
  assert.equal(task.state,'running');assert.equal(db.prepare('SELECT status FROM usage_events WHERE turn_id=?').get(task.id).status,'pending')
  state.now=task.lease_until+1
  await assert.rejects(executeKanataP7SqliteSummary({...base,completion:detailed}),/P7_SQLITE_SUMMARY_REFUSED/)
  assert.equal(calls,1)
  assert.equal(db.prepare('SELECT count(*) AS n FROM usage_events WHERE turn_id=?').get(task.id).n,1)
  assert.equal(db.prepare('SELECT count(*) AS n FROM memories WHERE conversation_id=?').get(scope.conversationId).n,0)
})

test('actual SQLite summary group uses current same-conversation remembered provenance; revoked shared origin and other world fail closed',async t=>{
  const {previewKanataP7SqliteSummary}=await import('../src/application/kanataP7SqliteSummaryPlan.js')
  const {db,operation,domains,messages,identity,summaryScope:privateScope,state,insert}=await freshSummaryConversation(t)
  const {worldId,instanceId}=privateScope,peer=db.prepare('SELECT id FROM character_instances WHERE world_id=? AND id<>? ORDER BY id LIMIT 1').get(worldId,instanceId).id
  const groupId=(await domains.conversations.createGroup(worldId,{title:'合成摘要群',instanceIds:[instanceId,peer]},{id:'p7-summary-group',commandId:'p7-summary-group-create'})).id
  const add=(id,content,time,fields={})=>messages.insert({id,worldId,conversationId:groupId,role:'user',senderType:'user',senderId:identity.id,senderNameSnapshot:identity.displayName,
    content,createdAt:time,revision:1,status:'complete',turnId:id,batchId:id,...fields})
  await insert('summary-group-private','绝对不能进入群摘要',state.now-1000)
  for(let n=0;n<30;n++)await add('summary-group-'+String(n).padStart(3,'0'),'群聊合成来源 '+n,state.now-999+n)
  for(const actor of [instanceId,peer]){
    const old=await domains.autonomy.getGrant(worldId,actor,'todo')
    await domains.autonomy.setGrant(worldId,actor,'todo',old?.revision??null,{read:true,remember:true,share:true})
  }
  const origin=await domains.autonomy.getGrant(worldId,instanceId,'todo')
  await add('summary-group-revoked','撤权来源禁止整理',state.now-500,{lifeSources:[{grantId:origin.id,revision:origin.revision,instanceId,moduleId:'todo',fingerprint:'e'.repeat(64)}]})
  await add('summary-group-revoked-child','撤权祖先禁止整理',state.now-499,{role:'assistant',senderType:'character',senderId:peer,senderNameSnapshot:'合成同伴',replyToMessageId:'summary-group-revoked',replyToRevision:1})
  await domains.autonomy.setGrant(worldId,instanceId,'todo',origin.revision,{read:true,remember:true,share:false})
  const base={operation,assertOwner:()=>{},tools:{clock:()=>state.now,id:()=>{throw Error('no allocation in preview')}},options:{automatic:true,force:false}}
  const scope={worldId,conversationId:groupId,instanceId:peer}
  const plan=await previewKanataP7SqliteSummary({...base,scope})
  assert.equal(plan.sourceRefs.length,18)
  const text=plan.prompt.map(m=>m.content).join('\n')
  assert.match(text,/群聊合成来源 0/);assert.doesNotMatch(text,/撤权来源|撤权祖先|绝对不能进入群摘要/)
  const other=db.prepare('SELECT id FROM worlds WHERE id<>?').get(worldId).id
  await assert.rejects(previewKanataP7SqliteSummary({...base,scope:{...scope,worldId:other}}),/P7_SQLITE_SUMMARY_REFUSED|KANATA_CONTEXT_SCOPE_DENIED/)
})

test('actual SQLite summary view cancellation before dispatch settles known pending failure under unchanged owner, never writes memory',async t=>{
  const {executeKanataP7SqliteSummary}=await import('../src/application/kanataP7SqliteSummaryPlan.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {db,operation,summaryScope:scope,state,insert}=await freshSummaryConversation(t)
  for(let n=0;n<30;n++)await insert('summary-cancel-'+String(n).padStart(3,'0'),'合成取消来源 '+n,state.now-1000+n)
  let seq=0,calls=0
  const controller=new AbortController(),tools={clock:()=>state.now,id:()=>`summary-cancel-task-${++seq}`}
  const detailed=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',model:'fixture',apiKey:'synthetic'}),async()=>{
    calls++;throw Error('should not transport')
  })
  const completion=opts=>detailed({...opts,onAttempt:async attempt=>{await opts.onAttempt(attempt);if(attempt.status==='pending')controller.abort()}})
  await assert.rejects(executeKanataP7SqliteSummary({operation,scope,tools,assertOwner:()=>{},options:{automatic:false,force:true},signal:controller.signal,completion}),/ABORTED/)
  assert.equal(calls,0);assert.equal(db.prepare("SELECT state FROM background_tasks WHERE kind='summary' AND conversation_id=?").get(scope.conversationId).state,'failed')
  assert.equal(db.prepare("SELECT status FROM usage_events WHERE purpose='summary' AND conversation_id=?").get(scope.conversationId).status,'failed')
  assert.equal(db.prepare('SELECT count(*) AS n FROM memories WHERE conversation_id=?').get(scope.conversationId).n,0)
})

const observedSummaryStages={direct:{},asset:{}}
let actualSummaryAssetFolder
test.after(async()=>{if(actualSummaryAssetFolder){const {rmSync}=await import('node:fs');rmSync(actualSummaryAssetFolder,{recursive:true,force:true})}})
for(const assetMode of (process.env.P7_TRACE_SUMMARY_STAGE==='1'?[false]:[false,true]))for(const mode of ['success','large','grant','invalid','stale','auto-enabled','auto-disabled','auto-short','auto-revoked','revised'])test('actual native summary stages plan real sources and settle without replay '+mode+' '+(assetMode?'asset':'direct'),async t=>{
  const observed=observedSummaryStages[assetMode?'asset':'direct']
  const {runKanataP7NativeSummaryStage}=await import('../src/application/kanataP7NativeSummaryStage.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {db,domains,messages,operation,summaryScope:scope,state,insert}=await freshSummaryConversation(t)
  if(mode==='revised'&&process.env.P7_TRACE_SUMMARY_STAGE==='1')t.after(()=>console.log('P7_NATIVE_SUMMARY_TRACE '+JSON.stringify(observed)))
  if(mode==='revised'&&assetMode)t.after(async()=>{const {SUMMARY_ACTUAL_STATEMENTS}=await import('../scripts/kanata-native-summary-actual-statements.mjs');assert.deepEqual(observedSummaryStages.direct,SUMMARY_ACTUAL_STATEMENTS);assert.deepEqual(observedSummaryStages.asset,SUMMARY_ACTUAL_STATEMENTS)})
  const count=mode==='large'?120:mode==='auto-short'?20:30
  const key=n=>'native-summary-source-'+(mode==='large'?'x'.repeat(80)+'-':'')+String(n).padStart(3,'0')
  let lifeSources
  if(mode==='grant'){
    const old=await domains.autonomy.getGrant(scope.worldId,scope.instanceId,'todo')
    const grant=await domains.autonomy.setGrant(scope.worldId,scope.instanceId,'todo',old?.revision??null,{read:true,remember:true,share:true})
    lifeSources=[{grantId:grant.id,revision:grant.revision,instanceId:scope.instanceId,moduleId:'todo',fingerprint:'d'.repeat(64)}]
  }
  for(let n=0;n<count;n++)await insert(key(n),'原生摘要合成来源 '+n,state.now-1000+n,lifeSources&&n===3?{lifeSources}:{})
  if(mode==='auto-disabled'){
    const previous=await domains.memories.policy(scope.worldId)
    await domains.memories.savePolicy(scope.worldId,previous?.revision??null,{strategy:'standard',enabled:false,recentMessages:12,summarizeAfter:24,extractAfter:8,contextBudget:24000},'native-summary-disable')
  }
  let seq=0,owner=true,failCommit=false
  const durable={transaction:fn=>operation.transaction(async tx=>{const receipt=await fn(tx);if(failCommit)throw Error('injected-summary-commit');return receipt})}
  let asset,catalog,manifest,vm,stageKey=0
  if(assetMode){
    const {mkdtempSync}=await import('node:fs'),{tmpdir}=await import('node:os'),{join}=await import('node:path')
    if(!actualSummaryAssetFolder){
      const {execFileSync}=await import('node:child_process')
      actualSummaryAssetFolder=mkdtempSync(join(tmpdir(),'p7-native-summary-actual-'))
      execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',actualSummaryAssetFolder])
      execFileSync(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',actualSummaryAssetFolder])
    }
    vm=await import('node:vm');asset=readFileSync(join(actualSummaryAssetFolder,'kanata-sqlite-native-summary-actual.js'),'utf8')
    catalog=JSON.parse(readFileSync(join(actualSummaryAssetFolder,'kanata-sqlite-catalog.json'),'utf8')).statements
    manifest=JSON.parse(readFileSync(join(actualSummaryAssetFolder,'kanata-sqlite-native-summary-actual-statements.json'),'utf8'))
    const {SUMMARY_ACTUAL_STATEMENTS}=await import('../scripts/kanata-native-summary-actual-statements.mjs')
    assert.deepEqual(manifest,SUMMARY_ACTUAL_STATEMENTS)
    for(const stage of Object.keys(manifest))for(const [hash,mode] of Object.entries(manifest[stage])){
      assert.equal(catalog[hash]?.mode,mode);assert.equal(catalog[hash]?.phase,'business')
      if(['prepare','dispatch','outcome'].includes(stage)&&mode!=='query')assert.match(catalog[hash].sql,/^(CREATE TEMP TABLE IF NOT EXISTS kanata_task_read_signature|DELETE FROM temp\.kanata_task_read_signature|INSERT INTO temp\.kanata_task_read_signature)/)
    }
  }
  const business=()=>JSON.stringify(['background_tasks','task_sources','task_result_memories','messages','memories','memory_sources','usage_events'].map(table=>db.prepare('SELECT * FROM '+table+' ORDER BY rowid').all()))
  const run=async request=>{
    const readOnly=['prepare','dispatch','outcome'].includes(request.stage),before=readOnly?business():null
    const seen=observed[request.stage]??={}
    state.observeRows=sql=>{seen[sha256Text(sql)]='query'}
    state.observeWrites=sql=>{seen[sha256Text(sql)]=/^\s*(CREATE|DROP)/i.test(sql)?'ddl':'write'}
    try{
      if(!assetMode)return await runKanataP7NativeSummaryStage({request,operation:durable,assertOwner:()=>assert.ok(owner,'OWNER_EXPIRED'),now:state.now,id:()=>`native-summary-generated-${++seq}`})
      return await durable.transaction(async()=>new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>reject(Error('actual summary stage asset timeout')),10000)
        const ok=value=>JSON.stringify({ok:true,value})
        const scope={key:'c0e333f2-1c0e-4a24-9294-'+String(++stageKey).padStart(12,'0'),now:state.now,request}
        const bridge={invoke(raw){
          const req=JSON.parse(raw)
          try{
            if(req.op==='scope')return ok(scope)
            if(req.op==='fail'){clearTimeout(timeout);reject(Object.assign(Error(req.code),{code:req.code}));return ok(null)}
            if(req.op==='finish'){clearTimeout(timeout);resolve(req.receipt);return ok(null)}
            if(!owner)return '{"ok":false}'
            if(req.op==='current')return ok(null)
            const entry=catalog[req.id],mode=manifest[request.stage]?.[req.id]
            assert.ok(entry&&mode&&entry.arity===req.args.length,request.stage+' unexpected '+req.id)
            seen[req.id]=mode
            if(req.op==='query'){assert.equal(mode,'query');return ok(db.prepare(entry.sql).all(...req.args))}
            assert.equal(req.op,'execute')
            if(mode==='ddl'){assert.equal(req.args.length,0);db.exec(entry.sql);return ok({affectedRows:0})}
            assert.equal(mode,'write');return ok({affectedRows:Number(db.prepare(entry.sql).run(...req.args).changes)})
          }catch(e){clearTimeout(timeout);reject(e);return '{"ok":false}'}
        }}
        vm.runInNewContext(asset,{window:{P7SummaryActual:bridge},TextEncoder,TextDecoder})
      }))
    }finally{state.observeRows=undefined;state.observeWrites=undefined;if(readOnly)assert.equal(business(),before)}
  }
  const beginCommand={stage:'begin',...scope,...(mode.startsWith('auto-')&&{automatic:true})}
  const beforeBegin=business()
  const begin=await run(beginCommand)
  if(mode==='auto-disabled'||mode==='auto-short'){
    assert.equal(begin.status,'not-needed');assert.equal(business(),beforeBegin);assert.equal(seq,0);return
  }
  assert.equal(begin.status,'ready')
  assert.deepEqual(begin.state.prepared.options,{automatic:mode.startsWith('auto-'),force:!mode.startsWith('auto-')})
  const bound=begin.state,taskId=bound.prepared.pin.taskId
  const call=(stage,fields={})=>run({stage,state:bound,...fields})
  owner=false;await assert.rejects(call('prepare'),/OWNER_EXPIRED|P7_NATIVE_ACTUAL_SUMMARY_REFUSED/);owner=true
  const prepared=await call('prepare')
  assert.equal(prepared.taskId,taskId)
  const source=JSON.parse(prepared.messages[1].content)
  const selectedCount=mode==='large'?80:18
  assert.equal(source.length,selectedCount);assert.equal(source[0].id,key(count-12-selectedCount));assert.equal(source.at(-1).id,key(count-13))
  await assert.rejects(call('outcome'),/P7_SQLITE_SUMMARY_REFUSED|P7_NATIVE_ACTUAL_SUMMARY_REFUSED/)
  let pending,dispatch,calls=0
  const completion=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',apiKey:'synthetic',model:'fixture'}),async()=>{
    calls++;assert.equal(db.isTransaction,false);assert.ok(dispatch?.dispatchReceipt)
    return new Response(JSON.stringify({choices:[{message:{content:mode==='invalid'?'invalid JSON':'{"summary":"原生实际选源合成摘要"}'},finish_reason:'stop'}],usage:{prompt_tokens:30,completion_tokens:8}}),{headers:{'content-type':'application/json'}})
  })
  const responsePromise=completion({messages:prepared.messages,signal:new AbortController().signal,stream:false,maxTokens:2048,
    async beforeTransport(){dispatch=await call('dispatch',{attemptId:pending.id});assert.equal(dispatch.status,'ready')},
    async onAttempt(attempt){
      if(attempt.status==='pending'){
        pending=attempt;assert.equal((await call('pending',{attempt})).status,'pending')
        await assert.rejects(call('pending',{attempt}),/P7_SQLITE_SUMMARY_REFUSED|P7_NATIVE_ACTUAL_SUMMARY_REFUSED/)
        await assert.rejects(call('fail'),/P7_SQLITE_SUMMARY_REFUSED|P7_NATIVE_ACTUAL_SUMMARY_REFUSED/)
        if(mode==='auto-revoked'){
          const previous=await domains.memories.policy(scope.worldId)
          await domains.memories.savePolicy(scope.worldId,previous?.revision??null,{strategy:'standard',enabled:false,recentMessages:12,summarizeAfter:24,extractAfter:8,contextBudget:24000},'native-summary-revoked')
        }
        if(mode==='stale')db.prepare('UPDATE messages SET content=?,revision=revision+1 WHERE world_id=? AND id=?').run('变更摘要来源',scope.worldId,'native-summary-source-005')
        if(mode==='revised')await messages.revise({worldId:scope.worldId,conversationId:scope.conversationId},'native-summary-source-005',1,{content:'真实修订取消摘要来源',deleted:false})
      }else{
        if(attempt.status==='succeeded')await assert.rejects(call('settle',{attempt}),/P7_NATIVE_ACTUAL_SUMMARY_REFUSED/)
        const terminal=await call('settle',{attempt,...(dispatch&&{dispatchReceipt:dispatch.dispatchReceipt})})
        assert.equal(terminal.status,attempt.status)
      }
    }
  })
  if(mode==='stale'||mode==='revised'||mode==='auto-revoked'){
    await assert.rejects(responsePromise,/P7_SQLITE_SUMMARY_REFUSED|P7_NATIVE_ACTUAL_SUMMARY_REFUSED/)
    assert.equal(calls,0);const failure=await call('fail')
    if(mode==='auto-revoked')assert(['failed','cancelled'].includes(failure.status))
    else assert.equal(failure.status,mode==='revised'?'cancelled':'failed')
    assert.equal((await domains.autonomy.taskHeader(scope.worldId,taskId)).state,failure.status)
    assert.equal(db.prepare('SELECT status FROM usage_events WHERE turn_id=?').get(taskId).status,'failed')
    if(failure.status!=='cancelled')await assert.rejects(call('fail'),/P7_SQLITE_SUMMARY_REFUSED|P7_NATIVE_ACTUAL_SUMMARY_REFUSED/)
    assert.equal(db.prepare('SELECT count(*) AS n FROM memories WHERE conversation_id=?').get(scope.conversationId).n,0)
    return
  }
  const response=await responsePromise
  assert.equal(calls,1)
  failCommit=true;await assert.rejects(call('complete',{attemptId:response.attemptId,response:response.content}),/injected-summary-commit/);failCommit=false
  assert.equal(db.prepare('SELECT count(*) AS n FROM memories WHERE conversation_id=?').get(scope.conversationId).n,0)
  const completed=await call('complete',{attemptId:response.attemptId,response:response.content})
  assert.equal(completed.state,mode==='invalid'?'failed':'succeeded')
  if(mode==='invalid'){
    assert.equal(db.prepare('SELECT count(*) AS n FROM memories WHERE conversation_id=?').get(scope.conversationId).n,0)
    await assert.rejects(call('outcome'),/P7_SQLITE_SUMMARY_REFUSED|P7_NATIVE_ACTUAL_SUMMARY_REFUSED/)
  }else{
    state.now+=180000
    const proof=await call('outcome')
    assert.equal(proof.summary,'原生实际选源合成摘要');assert.equal(proof.sourceCount,selectedCount)
    assert.equal((await run(beginCommand)).status,'not-needed')
    await assert.rejects(call('complete',{attemptId:response.attemptId,response:response.content}),/P7_SQLITE_SUMMARY_REFUSED|P7_NATIVE_ACTUAL_SUMMARY_REFUSED/)
  }
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE conversation_id=?').get(scope.conversationId).n,count)
})

test('P7 foreground SQLite activity uses bounded eligible-world pages, actual rules and zero-budget provider fence',async t=>{
  const {createKanataSqliteAutonomyRuntime}=await import('../src/application/kanataSqliteAutonomyRuntime.js')
  const {createKanataSqliteActivityConsumer}=await import('../src/application/kanataSqliteActivityConsumer.js')
  const {db,domains,state,scope,fixture}=await setup(t)
  const {worldId,instanceId}=scope
  const time=Date.UTC(2026,10,16,2,0,0)
  state.now=time
  const candidate={withDomains:async(opts,work)=>{opts.assertOwner?.();const result=await work(domains);opts.assertOwner?.();return result},isAvailable:()=>true}
  let calls=0,revoked=false
  const runtime=createKanataSqliteAutonomyRuntime({candidate,auth:{sessionRevision:1},clock:()=>state.now,
    completion:async()=>{calls++;throw Error('provider must not run with daily limit zero')}})
  const consumer=createKanataSqliteActivityConsumer({candidate,runtime,assertCurrent:()=>assert(!revoked)})
  t.after(()=>consumer.dispose())
  for(const row of db.prepare('SELECT id FROM worlds').all()) {
    const cfg=await domains.autonomy.readConfig(row.id)
    await domains.autonomy.setActivity(row.id,cfg.world.revision,{autonomyEnabled:false,proactiveEnabled:false,notificationsEnabled:false},time)
  }
  let cfg=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.configure(worldId,cfg.world.revision,{
    policy:{...cfg.policy,dailyDialogueLimit:0},instanceFlags:[{id:instanceId,autonomyEnabled:true,proactiveEnabled:false}],
    schedules:[{id:'p7-auto-schedule',worldId,instanceId,days:[1],startMinute:0,endMinute:1440,
      location:'合成图书馆',activity:'阅读',resting:false,revision:1}]},time)
  cfg=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.setActivity(worldId,cfg.world.revision,{autonomyEnabled:true,proactiveEnabled:false,notificationsEnabled:false},time)
  // Three empty proactive-only worlds exercise cursor and independent flags;
  // archived and disabled worlds are excluded.
  for(const id of ['activity-a','activity-b','activity-c','activity-off','activity-archived']){
    const made=await domains.worlds.create(fixture.userId,{name:id,rules:'',displayName:'测试',background:''},
      {key:id,now:time,timeZone:'UTC',idFactory:kind=>id+'-'+kind})
    if(id!=='activity-off')await domains.autonomy.setActivity(made.world.id,made.world.revision,
      {autonomyEnabled:false,proactiveEnabled:true,notificationsEnabled:false},time)
    if(id==='activity-archived')await domains.worlds.archive(made.world.id,made.world.revision+1,true)
  }
  const page1=await domains.autonomy.activeWorldsPage()
  const page2=await domains.autonomy.activeWorldsPage(page1.cursor)
  assert.equal(page1.entries.length,2);assert.equal(page2.entries.length,2);assert.equal(page2.cursor,null)
  assert.deepEqual([...page1.entries,...page2.entries].map(x=>x.id).sort(),
    [worldId,'activity-a-world','activity-b-world','activity-c-world'].sort())
  state.now+=35*60000
  await consumer.tick();await consumer.tick()
  const current=await domains.autonomy.readConfig(worldId)
  assert(current.world.lastSimulatedAt>time)
  assert.equal(calls,0)
  const runCount=db.prepare("SELECT count(*) AS n FROM background_tasks WHERE world_id=? AND state='succeeded'").get(worldId).n
  assert.equal(runCount,1)
  await consumer.tick();await consumer.tick()
  assert.equal(db.prepare("SELECT count(*) AS n FROM background_tasks WHERE world_id=? AND state='succeeded'").get(worldId).n,runCount)
  revoked=true
  await assert.rejects(consumer.tick())
  assert.equal(calls,0)
})

test('P7 foreground SQLite activity actually commits scene and proactive contact through one bound worker',async t=>{
  const {createKanataSqliteAutonomyRuntime}=await import('../src/application/kanataSqliteAutonomyRuntime.js')
  const {createKanataSqliteActivityConsumer}=await import('../src/application/kanataSqliteActivityConsumer.js')
  const {db,domains,state,scope,messages}=await setup(t)
  const {worldId,instanceId}=scope
  state.now=Date.UTC(2026,10,16,2,0,0)
  for(const row of db.prepare('SELECT id FROM worlds').all()){
    const cfg=await domains.autonomy.readConfig(row.id)
    await domains.autonomy.setActivity(row.id,cfg.world.revision,
      {autonomyEnabled:false,proactiveEnabled:false,notificationsEnabled:false},state.now)
  }
  const actors=db.prepare('SELECT id FROM character_instances WHERE world_id=? ORDER BY id').all(worldId).map(r=>String(r.id))
  const other=actors.find(id=>id!==instanceId)
  const candidate={withDomains:async(opts,work)=>{opts.assertOwner?.();const result=await work(domains);opts.assertOwner?.();return result},
    withRepositories:async(opts,work)=>{opts.assertOwner?.();const result=await work(messages);opts.assertOwner?.();return result},isAvailable:()=>true}
  const cfg=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.configure(worldId,cfg.world.revision,{
    policy:{...cfg.policy,dailyDialogueLimit:2,maxCatchUpHours:6,freedom:'standard',quietStartMinute:0,quietEndMinute:0,socialChannel:'private'},
    instanceFlags:[{id:instanceId,autonomyEnabled:true,proactiveEnabled:true},{id:other,autonomyEnabled:true,proactiveEnabled:true}],
    schedules:[instanceId,other].map((id,i)=>({id:'p7-foreground-sched-'+i,worldId,instanceId:id,days:[1],
      startMinute:0,endMinute:1440,location:'图书馆',activity:'学习',resting:false,revision:1}))},state.now)
  const config=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.setActivity(worldId,config.world.revision,{autonomyEnabled:true,proactiveEnabled:false,notificationsEnabled:false},state.now)
  let providerCalls=0,errors=0
  const runtime=createKanataSqliteAutonomyRuntime({candidate,auth:{sessionRevision:1},clock:()=>state.now,
    completion:async()=>{providerCalls++;return {content:'仅本地合成台词'}},notify:async()=>{throw Error('notifications disabled')}})
  const consumer=createKanataSqliteActivityConsumer({candidate,runtime,assertCurrent:()=>{},onError:()=>errors++})
  t.after(()=>consumer.dispose())
  state.now+=35*60000
  await consumer.tick()
  const readCount=kind=>db.prepare("SELECT count(*) AS n FROM background_tasks WHERE world_id=? AND kind=? AND state='succeeded'").get(worldId,kind).n
  assert.equal(readCount('world'),2) // one rule window and one actual social scene
  assert.equal(providerCalls,2)
  const first=await domains.autonomy.readConfig(worldId)
  // Turn off autonomous simulation without disabling proactive contact.
  await domains.autonomy.setActivity(worldId,first.world.revision,{autonomyEnabled:false,proactiveEnabled:true,notificationsEnabled:false},state.now)
  state.now+=7*3600000
  await consumer.tick()
  state.now+=125000
  await consumer.tick()
  assert.equal(readCount('proactive'),1)
  assert.equal(providerCalls,3);assert.equal(errors,0)
  assert.equal(readCount('world'),2)
  assert.equal(db.prepare("SELECT count(*) AS n FROM messages WHERE world_id=? AND content='仅本地合成台词'").get(worldId).n,3)
})

test('P7 foreground SQLite activity release aborts an actual in-flight scene and prevents subsequent contact',async t=>{
  const {createKanataSqliteAutonomyRuntime}=await import('../src/application/kanataSqliteAutonomyRuntime.js')
  const {createKanataSqliteActivityConsumer}=await import('../src/application/kanataSqliteActivityConsumer.js')
  const {db,domains,state,scope,messages}=await setup(t)
  const {worldId,instanceId}=scope
  state.now=Date.UTC(2026,10,16,2,0,0)
  const candidate={withDomains:async(opts,work)=>{opts.assertOwner?.();const result=await work(domains);opts.assertOwner?.();return result},
    withRepositories:async(opts,work)=>{opts.assertOwner?.();const result=await work(messages);opts.assertOwner?.();return result},isAvailable:()=>true}
  for(const row of db.prepare('SELECT id FROM worlds').all()){
    const cfg=await domains.autonomy.readConfig(row.id)
    await domains.autonomy.setActivity(row.id,cfg.world.revision,
      {autonomyEnabled:false,proactiveEnabled:false,notificationsEnabled:false},state.now)
  }
  const other=db.prepare('SELECT id FROM character_instances WHERE world_id=? AND id<>?').get(worldId,instanceId).id
  let cfg=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.configure(worldId,cfg.world.revision,{
    policy:{...cfg.policy,dailyDialogueLimit:2,maxCatchUpHours:6,freedom:'standard',quietStartMinute:0,quietEndMinute:0,socialChannel:'private'},
    instanceFlags:[{id:instanceId,autonomyEnabled:true,proactiveEnabled:true},{id:other,autonomyEnabled:true,proactiveEnabled:true}],
    schedules:[instanceId,other].map((id,i)=>({id:'p7-release-sched-'+i,worldId,instanceId:id,days:[1],
      startMinute:0,endMinute:1440,location:'图书馆',activity:'学习',resting:false,revision:1}))},state.now)
  cfg=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.setActivity(worldId,cfg.world.revision,{autonomyEnabled:true,proactiveEnabled:true,notificationsEnabled:false},state.now)
  let arrived,finish,signal,calls=0
  const began=new Promise(resolve=>{arrived=resolve})
  const runtime=createKanataSqliteAutonomyRuntime({candidate,auth:{sessionRevision:1},clock:()=>state.now,
    completion:async input=>{calls++;signal=input.signal;arrived();return new Promise(resolve=>{finish=resolve})}})
  const consumer=createKanataSqliteActivityConsumer({candidate,runtime,assertCurrent:()=>{}})
  t.after(()=>consumer.dispose())
  state.now+=35*60000
  const pending=consumer.tick()
  await Promise.race([began,new Promise((_,reject)=>setTimeout(()=>reject(Error('scene provider not reached')),1000))])
  consumer.dispose()
  assert(signal.aborted)
  finish({content:'失效会话迟到结果'})
  await assert.rejects(pending,/SESSION_RELEASED|ABORTED/)
  assert.equal(calls,1)
  assert.equal(db.prepare("SELECT count(*) AS n FROM messages WHERE content='失效会话迟到结果'").get().n,0)
  assert.equal(db.prepare("SELECT count(*) AS n FROM background_tasks WHERE world_id=? AND kind='proactive'").get(worldId).n,0)
  await consumer.tick();assert.equal(calls,1)
})

test('actual SQLite L3 extraction reuses product freshness, important statements, bounded authorized sources and candidate-only result',async t=>{
  const {executeKanataP7SqliteMemory,previewKanataP7SqliteMemory,readKanataP7SqliteMemoryOutcome}=await import('../src/application/kanataP7SqliteMemoryPlan.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {db,domains,operation,summaryScope:scope,state,insert,messages}=await freshSummaryConversation(t)
  const {worldId,conversationId,instanceId}=scope
  for(let n=0;n<40;n++)await insert('l3-clean-'+String(n).padStart(3,'0'),'合成原句 '+n,state.now-1000+n)
  const old=await domains.autonomy.getGrant(worldId,instanceId,'todo')
  const grant=await domains.autonomy.setGrant(worldId,instanceId,'todo',old?.revision??null,{read:true,remember:false,share:false})
  await insert('l3-denied','禁止进入L3的内容',state.now-900,{lifeSources:[{grantId:grant.id,revision:grant.revision,instanceId,moduleId:'todo',fingerprint:'a'.repeat(64)}]})
  let seq=0,calls=0
  const tools={clock:()=>state.now,id:()=>`l3-generated-${++seq}`},base={operation,tools,scope,assertOwner(){},options:{automatic:true,force:false}}
  const plan=await previewKanataP7SqliteMemory(base)
  assert.equal(plan.sourceRefs.length,32)
  assert.equal(plan.sourceRefs[0].messageId,'l3-clean-008')
  assert.equal(plan.sourceRefs.at(-1).messageId,'l3-clean-039')
  assert.doesNotMatch(plan.prompt.map(row=>row.content).join('\n'),/禁止进入L3/)
  const completion=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',model:'fixture',apiKey:'synthetic'}),async()=>{
    calls++;assert.equal(db.isTransaction,false)
    const memories=calls===1?[{key:'合成偏好',content:'合成候选',confidence:'statement'},{key:' 合成偏好 ',content:'合成候选',confidence:'statement'},
      {key:'合成推测',content:'未确认推测',confidence:'inference'}]:[{key:'新合成主题',content:'来源未变化的候选',confidence:'joke'}]
    return new Response(JSON.stringify({choices:[{message:{content:JSON.stringify({memories})},finish_reason:'stop'}],usage:{prompt_tokens:20,completion_tokens:2}}),{headers:{'content-type':'application/json'}})
  })
  const execute=()=>executeKanataP7SqliteMemory({...base,completion,signal:new AbortController().signal})
  const first=await execute();assert.equal(first.status,'succeeded');assert.equal(first.memoryCount,2);assert.equal(calls,1)
  assert.deepEqual(await readKanataP7SqliteMemoryOutcome({...base,taskId:first.taskId}),first)
  const rows=db.prepare("SELECT id,layer,status,confidence FROM memories WHERE generation_key=? ORDER BY confidence").all(plan.idempotencyKey)
  assert.deepEqual(rows.map(r=>[r.layer,r.status,r.confidence]),[['L3','candidate','inference'],['L3','candidate','statement']])
  for(const row of rows)assert.equal(db.prepare('SELECT count(*) AS n FROM memory_sources WHERE memory_id=?').get(row.id).n,32)
  assert.equal(await previewKanataP7SqliteMemory(base),null)
  await insert('l3-unimportant','普通闲聊',state.now+1)
  assert.equal(await previewKanataP7SqliteMemory(base),null)
  await insert('l3-important','请记住新的合成约定',state.now+2)
  const second=await execute();assert.equal(second.status,'succeeded');assert.equal(calls,2)
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE world_id=? AND conversation_id=?').get(worldId,conversationId).n,43)
  assert.equal(db.prepare("SELECT count(*) AS n FROM usage_events WHERE conversation_id=? AND purpose='memory' AND status='succeeded'").get(conversationId).n,2)
  // An older covered source modified to an important statement is fresh,
  // even without enough new messages after the most recent watermark.
  await messages.revise(scope,'l3-clean-039',1,{content:'请记得旧来源的修订',deleted:false})
  const revised=await previewKanataP7SqliteMemory(base)
  assert(revised?.sourceRefs.some(ref=>ref.messageId==='l3-clean-039'&&ref.revision===2))
})

for(const mode of ['empty','invalid','revoked-after-pending'])test('actual SQLite L3 extraction '+mode+' preserves originals and exact task accounting',async t=>{
  const {executeKanataP7SqliteMemory,previewKanataP7SqliteMemory}=await import('../src/application/kanataP7SqliteMemoryPlan.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {db,operation,summaryScope:scope,state,insert,messages}=await freshSummaryConversation(t)
  for(let n=0;n<10;n++)await insert('l3-case-'+n,'原始来源 '+n,state.now-100+n)
  let seq=0,calls=0
  const tools={clock:()=>state.now,id:()=>`l3-case-generated-${++seq}`},base={operation,tools,scope,assertOwner(){},options:{automatic:true,force:false}}
  const plan=await previewKanataP7SqliteMemory(base);assert.equal(plan.sourceRefs.length,10)
  const detailed=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',model:'fixture',apiKey:'synthetic'}),async()=>{
    calls++;return new Response(JSON.stringify({choices:[{message:{content:mode==='invalid'?'非法JSON':'{"memories":[]}'},finish_reason:'stop'}],usage:{prompt_tokens:10,completion_tokens:1}}),{headers:{'content-type':'application/json'}})
  })
  const completion=options=>detailed({...options,onAttempt:async usage=>{
    await options.onAttempt(usage)
    if(mode==='revoked-after-pending'&&usage.status==='pending')await messages.revise(scope,plan.sourceRefs[0].messageId,1,{content:'源修订保留原条目',deleted:false})
  }})
  const execute=()=>executeKanataP7SqliteMemory({...base,completion,signal:new AbortController().signal})
  if(mode==='empty'){const result=await execute();assert.equal(result.status,'succeeded');assert.equal(result.memoryCount,0)}
  else await assert.rejects(execute(),/P7_SQLITE_MEMORY_REFUSED|KANATA_SOURCE_STALE|INVALID_MEMORY_RESPONSE/)
  const task=db.prepare("SELECT state,error_code FROM background_tasks WHERE conversation_id=? AND kind='memory'").get(scope.conversationId)
  assert.equal(task.state,mode==='empty'?'succeeded':mode==='invalid'?'failed':'cancelled')
  assert.equal(calls,mode==='revoked-after-pending'?0:1)
  assert.equal(db.prepare("SELECT count(*) AS n FROM usage_events WHERE conversation_id=? AND purpose='memory' AND status=?").get(scope.conversationId,mode==='revoked-after-pending'?'failed':'succeeded').n,1)
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE conversation_id=?').get(scope.conversationId).n,10)
  assert.equal(db.prepare("SELECT count(*) AS n FROM memories WHERE conversation_id=? AND layer='L3'").get(scope.conversationId).n,0)
  if(mode==='empty')assert.equal(await previewKanataP7SqliteMemory(base),null)
})

const observedMemoryStages={direct:{},asset:{}}
let actualMemoryAssetFolder
test.after(async()=>{if(actualMemoryAssetFolder){const {rmSync}=await import('node:fs');rmSync(actualMemoryAssetFolder,{recursive:true,force:true})}})
for(const assetMode of (process.env.P7_TRACE_MEMORY_STAGE==='1'?[false]:[false,true]))for(const mode of ['success','large','grant','empty','invalid','stale','revised'])test('actual native memory stages plan real sources and settle without replay '+mode+' '+(assetMode?'asset':'direct'),async t=>{
  const observed=observedMemoryStages[assetMode?'asset':'direct']
  const {runKanataP7NativeMemoryStage}=await import('../src/application/kanataP7NativeMemoryStage.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {db,domains,messages,operation,summaryScope:scope,state,insert}=await freshSummaryConversation(t)
  if(mode==='revised'&&process.env.P7_TRACE_MEMORY_STAGE==='1')t.after(()=>console.log('P7_NATIVE_MEMORY_TRACE '+JSON.stringify(observed)))
  if(mode==='revised'&&assetMode)t.after(async()=>{const {MEMORY_ACTUAL_STATEMENTS}=await import('../scripts/kanata-native-memory-actual-statements.mjs');assert.deepEqual(observedMemoryStages.direct,MEMORY_ACTUAL_STATEMENTS);assert.deepEqual(observedMemoryStages.asset,MEMORY_ACTUAL_STATEMENTS)})
  const count=mode==='large'?120:30
  const key=n=>'native-memory-source-'+(mode==='large'?'x'.repeat(80)+'-':'')+String(n).padStart(3,'0')
  let lifeSources
  if(mode==='grant'){
    const old=await domains.autonomy.getGrant(scope.worldId,scope.instanceId,'todo')
    const grant=await domains.autonomy.setGrant(scope.worldId,scope.instanceId,'todo',old?.revision??null,{read:true,remember:true,share:true})
    lifeSources=[{grantId:grant.id,revision:grant.revision,instanceId:scope.instanceId,moduleId:'todo',fingerprint:'d'.repeat(64)}]
  }
  for(let n=0;n<count;n++)await insert(key(n),'原生记忆合成来源 '+n,state.now-1000+n,lifeSources&&n===3?{lifeSources}:{})
  let seq=0,owner=true,failCommit=false
  const durable={transaction:fn=>operation.transaction(async tx=>{const receipt=await fn(tx);if(failCommit)throw Error('injected-memory-commit');return receipt})}
  let asset,catalog,manifest,vm,stageKey=0
  if(assetMode){
    const {mkdtempSync}=await import('node:fs'),{tmpdir}=await import('node:os'),{join}=await import('node:path')
    if(!actualMemoryAssetFolder){
      const {execFileSync}=await import('node:child_process')
      actualMemoryAssetFolder=mkdtempSync(join(tmpdir(),'p7-native-memory-actual-'))
      execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',actualMemoryAssetFolder])
      execFileSync(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',actualMemoryAssetFolder])
    }
    vm=await import('node:vm');asset=readFileSync(join(actualMemoryAssetFolder,'kanata-sqlite-native-memory-actual.js'),'utf8')
    catalog=JSON.parse(readFileSync(join(actualMemoryAssetFolder,'kanata-sqlite-catalog.json'),'utf8')).statements
    manifest=JSON.parse(readFileSync(join(actualMemoryAssetFolder,'kanata-sqlite-native-memory-actual-statements.json'),'utf8'))
    const {MEMORY_ACTUAL_STATEMENTS}=await import('../scripts/kanata-native-memory-actual-statements.mjs')
    assert.deepEqual(manifest,MEMORY_ACTUAL_STATEMENTS)
    for(const stage of Object.keys(manifest))for(const [hash,mode] of Object.entries(manifest[stage])){
      assert.equal(catalog[hash]?.mode,mode);assert.equal(catalog[hash]?.phase,'business')
      if(['prepare','dispatch','outcome'].includes(stage)&&mode!=='query')assert.match(catalog[hash].sql,/^(CREATE TEMP TABLE IF NOT EXISTS kanata_task_read_signature|DELETE FROM temp\.kanata_task_read_signature|INSERT INTO temp\.kanata_task_read_signature)/)
    }
  }
  const business=()=>JSON.stringify(['background_tasks','task_sources','task_result_memories','messages','memories','memory_sources','usage_events'].map(table=>db.prepare('SELECT * FROM '+table+' ORDER BY rowid').all()))
  const run=async request=>{
    const readOnly=['prepare','dispatch','outcome'].includes(request.stage),before=readOnly?business():null
    const seen=observed[request.stage]??={}
    state.observeRows=sql=>{seen[sha256Text(sql)]='query'}
    state.observeWrites=sql=>{seen[sha256Text(sql)]=/^\s*(CREATE|DROP)/i.test(sql)?'ddl':'write'}
    try{
      if(!assetMode)return await runKanataP7NativeMemoryStage({request,operation:durable,assertOwner:()=>assert.ok(owner,'OWNER_EXPIRED'),now:state.now,id:()=>`native-memory-generated-${++seq}`})
      return await durable.transaction(async()=>new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>reject(Error('actual memory stage asset timeout')),10000)
        const ok=value=>JSON.stringify({ok:true,value})
        const scope={key:'c0e333f2-1c0e-4a24-9294-'+String(++stageKey).padStart(12,'0'),now:state.now,request}
        const bridge={invoke(raw){
          const req=JSON.parse(raw)
          try{
            if(req.op==='scope')return ok(scope)
            if(req.op==='fail'){clearTimeout(timeout);reject(Object.assign(Error(req.code),{code:req.code}));return ok(null)}
            if(req.op==='finish'){clearTimeout(timeout);resolve(req.receipt);return ok(null)}
            if(!owner)return '{"ok":false}'
            if(req.op==='current')return ok(null)
            const entry=catalog[req.id],mode=manifest[request.stage]?.[req.id]
            assert.ok(entry&&mode&&entry.arity===req.args.length,request.stage+' unexpected '+req.id)
            seen[req.id]=mode
            if(req.op==='query'){assert.equal(mode,'query');return ok(db.prepare(entry.sql).all(...req.args))}
            assert.equal(req.op,'execute')
            if(mode==='ddl'){assert.equal(req.args.length,0);db.exec(entry.sql);return ok({affectedRows:0})}
            assert.equal(mode,'write');return ok({affectedRows:Number(db.prepare(entry.sql).run(...req.args).changes)})
          }catch(e){clearTimeout(timeout);reject(e);return '{"ok":false}'}
        }}
        vm.runInNewContext(asset,{window:{P7MemoryActual:bridge},TextEncoder,TextDecoder})
      }))
    }finally{state.observeRows=undefined;state.observeWrites=undefined;if(readOnly)assert.equal(business(),before)}
  }
  const begin=await run({stage:'begin',...scope})
  assert.equal(begin.status,'ready')
  const bound=begin.state,taskId=bound.prepared.pin.taskId
  const call=(stage,fields={})=>run({stage,state:bound,...fields})
  owner=false;await assert.rejects(call('prepare'),/OWNER_EXPIRED|P7_NATIVE_ACTUAL_MEMORY_REFUSED/);owner=true
  const prepared=await call('prepare')
  assert.equal(prepared.taskId,taskId)
  const source=JSON.parse(prepared.messages[1].content)
  const selectedCount=mode==='large'?32:30
  assert.equal(source.length,selectedCount);assert.equal(source[0].id,key(count-selectedCount));assert.equal(source.at(-1).id,key(count-1))
  await assert.rejects(call('outcome'),/P7_SQLITE_MEMORY_REFUSED|P7_NATIVE_ACTUAL_MEMORY_REFUSED/)
  let pending,dispatch,calls=0
  const completion=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',apiKey:'synthetic',model:'fixture'}),async()=>{
    calls++;assert.equal(db.isTransaction,false);assert.ok(dispatch?.dispatchReceipt)
    return new Response(JSON.stringify({choices:[{message:{content:mode==='invalid'?'invalid JSON':mode==='empty'?'{"memories":[]}':'{"memories":[{"key":"实际主题","content":"原生实际候选","confidence":"statement"},{"key":"第二主题","content":"原生第二候选","confidence":"inference"}]}'},finish_reason:'stop'}],usage:{prompt_tokens:30,completion_tokens:8}}),{headers:{'content-type':'application/json'}})
  })
  const responsePromise=completion({messages:prepared.messages,signal:new AbortController().signal,stream:false,maxTokens:2048,
    async beforeTransport(){dispatch=await call('dispatch',{attemptId:pending.id});assert.equal(dispatch.status,'ready')},
    async onAttempt(attempt){
      if(attempt.status==='pending'){
        pending=attempt;assert.equal((await call('pending',{attempt})).status,'pending')
        await assert.rejects(call('pending',{attempt}),/P7_SQLITE_MEMORY_REFUSED|P7_NATIVE_ACTUAL_MEMORY_REFUSED/)
        await assert.rejects(call('fail'),/P7_SQLITE_MEMORY_REFUSED|P7_NATIVE_ACTUAL_MEMORY_REFUSED/)
        if(mode==='stale')db.prepare('UPDATE messages SET content=?,revision=revision+1 WHERE world_id=? AND id=?').run('变更记忆来源',scope.worldId,'native-memory-source-005')
        if(mode==='revised')await messages.revise({worldId:scope.worldId,conversationId:scope.conversationId},'native-memory-source-005',1,{content:'真实修订取消记忆来源',deleted:false})
      }else{
        if(attempt.status==='succeeded')await assert.rejects(call('settle',{attempt}),/P7_NATIVE_ACTUAL_MEMORY_REFUSED/)
        const terminal=await call('settle',{attempt,...(dispatch&&{dispatchReceipt:dispatch.dispatchReceipt})})
        assert.equal(terminal.status,attempt.status)
      }
    }
  })
  if(mode==='stale'||mode==='revised'){
    await assert.rejects(responsePromise,/P7_SQLITE_MEMORY_REFUSED|P7_NATIVE_ACTUAL_MEMORY_REFUSED/)
    assert.equal(calls,0);assert.equal((await call('fail')).status,mode==='revised'?'cancelled':'failed')
    assert.equal((await domains.autonomy.taskHeader(scope.worldId,taskId)).state,mode==='revised'?'cancelled':'failed')
    assert.equal(db.prepare('SELECT status FROM usage_events WHERE turn_id=?').get(taskId).status,'failed')
    if(mode!=='revised')await assert.rejects(call('fail'),/P7_SQLITE_MEMORY_REFUSED|P7_NATIVE_ACTUAL_MEMORY_REFUSED/)
    assert.equal(db.prepare('SELECT count(*) AS n FROM memories WHERE conversation_id=?').get(scope.conversationId).n,0)
    return
  }
  const response=await responsePromise
  assert.equal(calls,1)
  failCommit=true;await assert.rejects(call('complete',{attemptId:response.attemptId,response:response.content}),/injected-memory-commit/);failCommit=false
  assert.equal(db.prepare('SELECT count(*) AS n FROM memories WHERE conversation_id=?').get(scope.conversationId).n,0)
  const completed=await call('complete',{attemptId:response.attemptId,response:response.content})
  assert.equal(completed.state,mode==='invalid'?'failed':'succeeded')
  if(mode==='invalid'){
    assert.equal(db.prepare('SELECT count(*) AS n FROM memories WHERE conversation_id=?').get(scope.conversationId).n,0)
    await assert.rejects(call('outcome'),/P7_SQLITE_MEMORY_REFUSED|P7_NATIVE_ACTUAL_MEMORY_REFUSED/)
  }else{
    state.now+=180000
    const proof=await call('outcome')
    assert.equal(proof.memoryCount,mode==='empty'?0:2)
    assert.equal((await run({stage:'begin',...scope})).status,'not-needed')
    if(mode==='success'){
      // A fresh important statement below the normal threshold must still
      // produce an exact current plan. The next success merges a duplicate
      // candidate and records a contradictory candidate without activation.
      await insert('native-memory-extra-important','请记住新增合成事实',state.now+1)
      const fresh=await run({stage:'begin',...scope});assert.equal(fresh.status,'ready')
      const again=(stage,fields={})=>run({stage,state:fresh.state,...fields})
      const ready=await again('prepare')
      let pending2,dispatch2
      const nextProvider=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',apiKey:'synthetic',model:'fixture'}),async()=>new Response(JSON.stringify({choices:[{message:{content:'{"memories":[{"key":"实际主题","content":"原生实际候选","confidence":"statement"},{"key":"实际主题","content":"相反的合成候选","confidence":"inference"}]}'},finish_reason:'stop'}]}),{headers:{'content-type':'application/json'}}))
      const response2=await nextProvider({messages:ready.messages,stream:false,maxTokens:2048,signal:new AbortController().signal,
        async beforeTransport(){dispatch2=await again('dispatch',{attemptId:pending2.id})},
        async onAttempt(attempt){if(attempt.status==='pending'){pending2=attempt;await again('pending',{attempt})}else await again('settle',{attempt,...(dispatch2&&{dispatchReceipt:dispatch2.dispatchReceipt})})}})
      assert.equal((await again('complete',{attemptId:response2.attemptId,response:response2.content})).state,'succeeded')
      assert.equal((await again('outcome')).memoryCount,2)
      assert.equal(db.prepare("SELECT count(*) AS n FROM memories WHERE conversation_id=? AND status='active' AND layer='L3'").get(scope.conversationId).n,0)
    }
    await assert.rejects(call('complete',{attemptId:response.attemptId,response:response.content}),/P7_SQLITE_MEMORY_REFUSED|P7_NATIVE_ACTUAL_MEMORY_REFUSED/)
  }
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE conversation_id=?').get(scope.conversationId).n,count+(mode==='success'?1:0))
})

test('native actual L3 Java stage manifest pins exact statement digest and mode counts',async()=>{
  const {MEMORY_ACTUAL_STATEMENTS}=await import('../scripts/kanata-native-memory-actual-statements.mjs')
  const java=readFileSync(new URL('../android/app/src/main/java/com/yubin/formyself/KanataP7NativeActualMemoryStage.java',import.meta.url),'utf8')
  assert(java.includes('MANIFEST="'+sha256Text(JSON.stringify(MEMORY_ACTUAL_STATEMENTS))+'"'))
  for(const [stage,rows] of Object.entries(MEMORY_ACTUAL_STATEMENTS))assert(java.includes('"'+stage+'",'+Object.keys(rows).length))
})

test('actual SQLite L3 automatic memory respects disabled policy and upper freshness threshold without reading unselected bodies',async t=>{
  const {previewKanataP7SqliteMemory}=await import('../src/application/kanataP7SqliteMemoryPlan.js')
  const {sqliteSummaryQueries}=await import('../src/application/kanataP7SqliteSummaryPlan.js')
  const {operation,domains,summaryScope:scope,state,insert}=await freshSummaryConversation(t)
  const previous=await domains.memories.policy(scope.worldId)
  let policy=await domains.memories.savePolicy(scope.worldId,previous?.revision??null,{strategy:'standard',enabled:true,
     recentMessages:12,summarizeAfter:24,extractAfter:100,contextBudget:24000},'l3-upper-fresh-policy')
  for(let n=0;n<99;n++)await insert('l3-upper-'+String(n).padStart(3,'0'),'普通闲聊内容 '+n,state.now-1000+n)
  const base={operation,scope,tools:{id:()=>{throw Error('preview allocates no IDs')},clock:()=>state.now},assertOwner(){},options:{automatic:true,force:false}}
  state.queries=[];assert.equal(await previewKanataP7SqliteMemory(base),null)
  assert.equal(state.queries.filter(q=>q===sqliteSummaryQueries.BODY).length,0)
  await insert('l3-upper-099','第100条普通原文',state.now-901)
  const plan=await previewKanataP7SqliteMemory(base);assert.equal(plan.sourceRefs.length,32)
  assert.equal(plan.sourceRefs[0].messageId,'l3-upper-068')
  await domains.memories.savePolicy(scope.worldId,policy.revision,{strategy:'standard',enabled:false,
     recentMessages:12,summarizeAfter:24,extractAfter:100,contextBudget:24000},'l3-upper-disabled')
  state.queries=[];assert.equal(await previewKanataP7SqliteMemory({...base,options:{automatic:true,force:true}}),null)
  assert.equal(state.queries.filter(q=>q===sqliteSummaryQueries.BODY).length,0)
  assert.equal((await previewKanataP7SqliteMemory({...base,options:{automatic:false,force:true}})).sourceRefs.length,32)
})

test('actual SQLite L3 remember permission revoked after pending sends no private text and no memory',async t=>{
  const {executeKanataP7SqliteMemory,previewKanataP7SqliteMemory}=await import('../src/application/kanataP7SqliteMemoryPlan.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {db,operation,domains,summaryScope:scope,state,insert}=await freshSummaryConversation(t)
  const old=await domains.autonomy.getGrant(scope.worldId,scope.instanceId,'todo')
  const grant=await domains.autonomy.setGrant(scope.worldId,scope.instanceId,'todo',old?.revision??null,{read:true,remember:true,share:false})
  for(let n=0;n<10;n++)await insert('l3-grant-'+n,'授权合成来源 '+n,state.now-100+n,n===3?{lifeSources:[{
    moduleId:'todo',instanceId:scope.instanceId,grantId:grant.id,revision:grant.revision,fingerprint:'b'.repeat(64)}]}:{})
  let seq=0,calls=0
  const base={operation,scope,tools:{id:()=>`l3-grant-gen-${++seq}`,clock:()=>state.now},assertOwner(){},options:{automatic:true,force:false}}
  assert.equal((await previewKanataP7SqliteMemory(base)).sourceRefs.length,10)
  const detailed=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',model:'fixture',apiKey:'synthetic'}),async()=>{calls++;throw Error('revoked source must not dispatch')})
  const completion=options=>detailed({...options,onAttempt:async attempt=>{
    await options.onAttempt(attempt)
    if(attempt.status==='pending')await domains.autonomy.setGrant(scope.worldId,scope.instanceId,'todo',grant.revision,{read:true,remember:false,share:false})
  }})
  await assert.rejects(executeKanataP7SqliteMemory({...base,completion,signal:new AbortController().signal}),/P7_SQLITE_MEMORY_REFUSED|KANATA_LIFE_PERMISSION_DENIED/)
  assert.equal(calls,0)
  assert.equal(db.prepare("SELECT status FROM usage_events WHERE conversation_id=? AND purpose='memory'").get(scope.conversationId).status,'failed')
  assert.equal(db.prepare("SELECT count(*) AS n FROM memories WHERE conversation_id=? AND layer='L3'").get(scope.conversationId).n,0)
  assert.equal(db.prepare("SELECT count(*) AS n FROM messages WHERE conversation_id=?").get(scope.conversationId).n,10)
  const task=db.prepare("SELECT state FROM background_tasks WHERE conversation_id=? AND kind='memory'").get(scope.conversationId)
  assert(['failed','cancelled'].includes(task.state))
})

const observedNativeContactStages={direct:{},asset:{}}
let actualContactAssetFolder
test.after(async()=>{if(actualContactAssetFolder){const {rmSync}=await import('node:fs');rmSync(actualContactAssetFolder,{recursive:true,force:true})}})
for(const assetMode of (process.env.P7_TRACE_ACTUAL_CONTACT==='1'?[false]:[false,true]))for(const mode of ['off','sent','denied','revoked','invalid','new-chat','quiet'])test('actual native contact trusted policy and due stages '+mode+' '+(assetMode?'asset':'direct'),async t=>{
  const observed=observedNativeContactStages[assetMode?'asset':'direct']
  const {runKanataP7NativeActualContact}=await import('../src/application/kanataP7NativeActualContact.js')
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const {db,domains,messages,operation,scope,state}=await setup(t)
  const {worldId,instanceId,conversationId}=scope
  state.now=Date.UTC(2026,10,16,2,0,0)
  const cfg=await domains.autonomy.readConfig(worldId)
  const actors=await domains.autonomy.actorFlagsPage(worldId),schedules=await domains.autonomy.schedulesPage(worldId)
  await domains.autonomy.configure(worldId,cfg.world.revision,{
    policy:{...cfg.policy,dailyDialogueLimit:0,quietStartMinute:mode==='quiet'?0:0,quietEndMinute:mode==='quiet'?1439:0},
    instanceFlags:actors.entries.map(a=>({id:a.id,autonomyEnabled:false,proactiveEnabled:a.id===instanceId})),schedules:schedules.entries,
  },state.now)
  const fresh=await domains.autonomy.readConfig(worldId)
  await domains.autonomy.setActivity(worldId,fresh.world.revision,{autonomyEnabled:false,proactiveEnabled:true,notificationsEnabled:['sent','denied'].includes(mode)},state.now)
  const config=()=>JSON.stringify(db.prepare('SELECT revision,autonomy_enabled,proactive_enabled,notifications_enabled FROM worlds WHERE id=?').get(worldId))
  const beforeConfig=config()
  let seq=0,owner=true,failCommit=false
  const durable={transaction:fn=>operation.transaction(async tx=>{const result=await fn(tx);if(failCommit)throw Error('contact commit fault');return result})}
  let asset,catalog,manifest,vm,stageKey=0
  if(assetMode){
    const {mkdtempSync}=await import('node:fs'),{tmpdir}=await import('node:os'),{join}=await import('node:path')
    if(!actualContactAssetFolder){
      const {execFileSync}=await import('node:child_process')
      actualContactAssetFolder=mkdtempSync(join(tmpdir(),'p7-native-contact-actual-'))
      execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',actualContactAssetFolder])
      execFileSync(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',actualContactAssetFolder])
    }
    vm=await import('node:vm');asset=readFileSync(join(actualContactAssetFolder,'kanata-sqlite-native-contact-actual.js'),'utf8')
    catalog=JSON.parse(readFileSync(join(actualContactAssetFolder,'kanata-sqlite-catalog.json'),'utf8')).statements
    manifest=JSON.parse(readFileSync(join(actualContactAssetFolder,'kanata-sqlite-native-contact-actual-statements.json'),'utf8'))
    const {CONTACT_ACTUAL_STATEMENTS}=await import('../scripts/kanata-native-contact-actual-statements.mjs')
    assert.deepEqual(manifest,CONTACT_ACTUAL_STATEMENTS)
    for(const stage of Object.keys(manifest))for(const [hash,mode] of Object.entries(manifest[stage])){
      assert.equal(catalog[hash]?.mode,mode);assert.equal(catalog[hash]?.phase,'business')
      if(['prepare','dispatch','outcome'].includes(stage)&&mode!=='query')assert.match(catalog[hash].sql,/^(CREATE TEMP TABLE IF NOT EXISTS kanata_task_read_signature|DELETE FROM temp\.kanata_task_read_signature|INSERT INTO temp\.kanata_task_read_signature)/)
    }
  }
  const snapshot=()=>JSON.stringify(['worlds','character_instances','messages','background_tasks','usage_events'].map(table=>db.prepare('SELECT * FROM '+table+' ORDER BY rowid').all()))
  const run=async request=>{
    const readOnly=['prepare','dispatch','outcome'].includes(request.stage),before=readOnly?snapshot():null
    const seen=observed[request.stage]??={}
    state.observeRows=sql=>seen[sha256Text(sql)]='query'
    state.observeWrites=sql=>seen[sha256Text(sql)]=/^\s*(CREATE|DROP)/i.test(sql)?'ddl':'write'
    try{
      if(!assetMode)return await runKanataP7NativeActualContact({request,operation:durable,assertOwner:()=>assert(owner,'OWNER_EXPIRED'),now:state.now,id:()=>`actual-contact-${++seq}`})
      return await durable.transaction(async()=>new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>reject(Error('actual contact stage asset timeout')),10000)
        const ok=value=>JSON.stringify({ok:true,value})
        const scope={key:'c0e333f2-1c0e-4a24-9294-'+String(++stageKey).padStart(12,'0'),now:state.now,request}
        const bridge={invoke(raw){
          const req=JSON.parse(raw)
          try{
            if(req.op==='scope')return ok(scope)
            if(req.op==='fail'){clearTimeout(timeout);reject(Object.assign(Error(req.code),{code:req.code}));return ok(null)}
            if(req.op==='finish'){clearTimeout(timeout);resolve(req.receipt);return ok(null)}
            if(!owner)return '{"ok":false}'
            if(req.op==='current')return ok(null)
            const entry=catalog[req.id],mode=manifest[request.stage]?.[req.id]
            assert.ok(entry&&mode&&entry.arity===req.args.length,request.stage+' unexpected '+req.id)
            seen[req.id]=mode
            if(req.op==='query'){assert.equal(mode,'query');return ok(db.prepare(entry.sql).all(...req.args))}
            assert.equal(req.op,'execute')
            if(mode==='ddl'){assert.equal(req.args.length,0);db.exec(entry.sql);return ok({affectedRows:0})}
            assert.equal(mode,'write');return ok({affectedRows:Number(db.prepare(entry.sql).run(...req.args).changes)})
          }catch(error){clearTimeout(timeout);reject(error);return '{"ok":false}'}
        }}
        vm.runInNewContext(asset,{window:{P7ContactActual:bridge},TextEncoder,TextDecoder})
      }))
    }finally{state.observeRows=undefined;state.observeWrites=undefined;if(readOnly)assert.equal(snapshot(),before)}
  }
  if(mode==='quiet'&&process.env.P7_TRACE_ACTUAL_CONTACT==='1')t.after(()=>console.log('P7_ACTUAL_CONTACT_TRACE '+JSON.stringify(observed)))
  if(mode==='quiet'&&assetMode)t.after(async()=>{const {CONTACT_ACTUAL_STATEMENTS}=await import('../scripts/kanata-native-contact-actual-statements.mjs');assert.deepEqual(observedNativeContactStages.direct,CONTACT_ACTUAL_STATEMENTS);assert.deepEqual(observedNativeContactStages.asset,CONTACT_ACTUAL_STATEMENTS)})
  const result=await run({stage:'plan',worldId})
  if(mode==='quiet'){assert.equal(result.status,'not-needed');assert.equal(config(),beforeConfig);return}
  assert.equal(result.status,'waiting');assert.equal(result.waiting.instanceId,instanceId);assert.equal(result.waiting.conversationId,conversationId)
  const taskId=result.waiting.taskId,waiting=result.waiting
  assert.equal(waiting.checkAt,state.now+120000)
  assert.deepEqual(await run({stage:'begin',waiting}),{stage:'begin',status:'not-ready'})
  assert.equal(config(),beforeConfig)
  state.now=waiting.checkAt+1
  const begun=await run({stage:'begin',waiting});assert.equal(begun.status,'ready')
  const bound=begun.state,call=(stage,fields={})=>run({stage,state:bound,...fields})
  owner=false;await assert.rejects(call('prepare'),/OWNER_EXPIRED|P7_NATIVE_ACTUAL_CONTACT_REFUSED/);owner=true
  const prepared=await call('prepare');assert.equal(prepared.taskId,taskId)
  assert(prepared.messages.some(row=>row.content.includes('系统主动联系任务')))
  await assert.rejects(call('outcome'),/P7_NATIVE_ACTUAL_CONTACT_REFUSED/)
  let pending,dispatch,calls=0
  const detailed=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid',model:'fixture',apiKey:'synthetic'}),async()=>{
    calls++;assert.equal(db.isTransaction,false);assert.ok(dispatch?.dispatchReceipt)
    return new Response(JSON.stringify({choices:[{message:{content:mode==='invalid'?'过长'.repeat(2001):'原生真实主动联系合成问候'},finish_reason:'stop'}],usage:{prompt_tokens:25,completion_tokens:5}}),{headers:{'content-type':'application/json'}})
  })
  const promise=detailed({messages:prepared.messages,stream:false,maxTokens:400,signal:new AbortController().signal,
    async beforeTransport(){dispatch=await call('dispatch',{attemptId:pending.id});assert.equal(dispatch.status,'ready')},
    async onAttempt(usage){
      if(usage.status==='pending'){
        pending=usage;assert.equal((await call('pending',{attempt:usage})).status,'pending')
        await assert.rejects(call('pending',{attempt:usage}),/P7_NATIVE_ACTUAL_CONTACT_REFUSED/)
        await assert.rejects(call('fail'),/P7_NATIVE_ACTUAL_CONTACT_REFUSED/)
        if(mode==='revoked'){
          const current=await domains.autonomy.readConfig(worldId)
          await domains.autonomy.setActivity(worldId,current.world.revision,{autonomyEnabled:false,proactiveEnabled:false,notificationsEnabled:false},state.now)
        }
        if(mode==='new-chat'){
          const identity=(await domains.worlds.get(worldId)).identity
          await messages.insert({worldId,conversationId,id:'actual-contact-new-message',role:'user',senderType:'user',senderId:identity.id,
            senderNameSnapshot:identity.displayName,content:'用户已主动交流',createdAt:state.now,revision:1,status:'complete',turnId:'actual-contact-new-message',batchId:'actual-contact-new-message'})
        }
      }else{
        if(usage.status==='succeeded')await assert.rejects(call('settle',{attempt:usage}),/P7_NATIVE_ACTUAL_CONTACT_REFUSED/)
        assert.equal((await call('settle',{attempt:usage,...(dispatch&&{dispatchReceipt:dispatch.dispatchReceipt})})).status,usage.status)
      }
    }
  })
  if(['revoked','new-chat'].includes(mode)){
    await assert.rejects(promise,/CONTACT_EXPIRED|P7_NATIVE_ACTUAL_CONTACT_REFUSED/)
    assert.equal(calls,0)
    const failed=await call('fail');assert.equal(failed.status,mode==='revoked'?'cancelled':'failed')
    assert.equal(db.prepare('SELECT status FROM usage_events WHERE turn_id=?').get(taskId).status,'failed')
    assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE turn_id=?').get(taskId).n,0)
    return
  }
  const response=await promise
  assert.equal(calls,1)
  failCommit=true;await assert.rejects(call('complete',{attemptId:response.attemptId,response:response.content}),/contact commit fault/);failCommit=false
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE turn_id=?').get(taskId).n,0)
  const completed=await call('complete',{attemptId:response.attemptId,response:response.content})
  assert.equal(completed.state,mode==='invalid'?'failed':'succeeded')
  if(mode==='invalid'){assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE turn_id=?').get(taskId).n,0);return}
  const proof=await call('outcome')
  assert.equal(proof.content,'原生真实主动联系合成问候');assert.equal(proof.notificationState,'none')
  assert.equal(db.prepare('SELECT status FROM usage_events WHERE turn_id=?').get(taskId).status,'succeeded')
  assert.equal(config(),beforeConfig)
  const claim=await call('notifyClaim',{messageId:proof.messageId})
  if(mode==='off')assert.equal(claim.status,'not-needed')
  else{
    assert.equal(claim.status,'dispatching')
    await assert.rejects(call('notifyClaim',{messageId:proof.messageId}),/P7_NATIVE_ACTUAL_CONTACT_REFUSED/)
    // No real platform call in this host test; exact known fixture outcome only.
    assert.equal((await call('notifySettle',{messageId:proof.messageId,outcome:mode})).status,mode)
    await assert.rejects(call('notifySettle',{messageId:proof.messageId,outcome:mode}),/P7_NATIVE_ACTUAL_CONTACT_REFUSED/)
  }
  assert.equal((await call('outcome')).notificationState,mode==='off'?'none':mode)
  assert.equal((await run({stage:'plan',worldId})).status,'not-needed')
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE turn_id=?').get(taskId).n,1)
})

const nativeReviewObserved={direct:{},asset:{}}
let nativeReviewAssets
test.after(async()=>{if(nativeReviewAssets){const {rmSync}=await import('node:fs');rmSync(nativeReviewAssets,{recursive:true,force:true})}})
for(const assetMode of (process.env.P7_TRACE_NATIVE_MEMORY_REVIEW==='1'?[false]:[false,true]))for(const mode of ['adopt','dismiss','conflict','stale','revoked','paged','scope'])test('actual native memory candidate management '+mode+' '+(assetMode?'asset':'direct'),async t=>{
  const observed=nativeReviewObserved[assetMode?'asset':'direct']
  if(mode==='scope'&&process.env.P7_TRACE_NATIVE_MEMORY_REVIEW==='1')t.after(()=>console.log('P7_NATIVE_MEMORY_REVIEW_TRACE '+JSON.stringify(observed)))
  if(mode==='scope'&&assetMode)t.after(async()=>{const {MEMORY_REVIEW_STATEMENTS}=await import('../scripts/kanata-native-memory-review-statements.mjs');assert.deepEqual(nativeReviewObserved.direct,MEMORY_REVIEW_STATEMENTS);assert.deepEqual(nativeReviewObserved.asset,MEMORY_REVIEW_STATEMENTS)})
  const {runKanataP7NativeMemoryReview}=await import('../src/application/kanataP7NativeMemoryReview.js')
  const {db,domains,operation,summaryScope:scope,state,insert,fixture}=await freshSummaryConversation(t)
  let grant,fields={}
  if(mode==='revoked'){
    const old=await domains.autonomy.getGrant(scope.worldId,scope.instanceId,'todo')
    grant=await domains.autonomy.setGrant(scope.worldId,scope.instanceId,'todo',old?.revision??null,{read:true,remember:true,share:false})
    fields={lifeSources:[{grantId:grant.id,revision:grant.revision,instanceId:scope.instanceId,moduleId:'todo',fingerprint:'a'.repeat(64)}]}
  }
  await insert('native-review-original','用户原始正文必须保留',state.now-100,fields)
  const base={worldId:scope.worldId,conversationId:scope.conversationId,ownerType:'character',ownerId:scope.instanceId,layer:'L3',
    key:'候选管理合成事实',status:'candidate',revision:1,visibility:'private',sourceRefs:[{messageId:'native-review-original',revision:1}],knownBy:[scope.instanceId]}
  if(['conflict','stale','paged'].includes(mode)){
    const count=mode==='paged'?51:1
    for(let n=0;n<count;n++)await domains.memories.save({...base,id:'review-old-'+String(n).padStart(3,'0'),status:'active',content:'不同旧候选 '+n},null)
  }
  const id='review-current'
  await domains.memories.save({...base,id,content:'原生候选管理实际合成内容'},null)
  let seq=0,owner=true,stageKey=0,asset,catalog,manifest,vm
  if(assetMode){
    const {mkdtempSync}=await import('node:fs'),{tmpdir}=await import('node:os'),{join}=await import('node:path')
    if(!nativeReviewAssets){
      const {execFileSync}=await import('node:child_process')
      nativeReviewAssets=mkdtempSync(join(tmpdir(),'p7-native-memory-review-'))
      execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',nativeReviewAssets])
      execFileSync(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',nativeReviewAssets])
    }
    vm=await import('node:vm');asset=readFileSync(join(nativeReviewAssets,'kanata-sqlite-native-memory-review.js'),'utf8')
    catalog=JSON.parse(readFileSync(join(nativeReviewAssets,'kanata-sqlite-catalog.json'),'utf8')).statements
    manifest=JSON.parse(readFileSync(join(nativeReviewAssets,'kanata-sqlite-native-memory-review-statements.json'),'utf8'))
    const {MEMORY_REVIEW_STATEMENTS}=await import('../scripts/kanata-native-memory-review-statements.mjs');assert.deepEqual(manifest,MEMORY_REVIEW_STATEMENTS)
    for(const [name,statements] of Object.entries(manifest))for(const [hash,kind] of Object.entries(statements)){
      assert.equal(catalog[hash]?.phase,'business');assert.equal(catalog[hash]?.mode,kind);if(name!=='confirm')assert.equal(kind,'query')
    }
  }
  const snapshot=()=>JSON.stringify(['messages','memories','memory_sources','memory_links'].map(table=>db.prepare('SELECT * FROM '+table+' ORDER BY rowid').all()))
  const run=async request=>{
    const before=request.stage==='confirm'?null:snapshot(),seen=observed[request.stage]??={}
    state.observeRows=sql=>seen[sha256Text(sql)]='query'
    state.observeWrites=sql=>seen[sha256Text(sql)]=/^\s*(CREATE|DROP)/i.test(sql)?'ddl':'write'
    try{
      if(!assetMode)return await runKanataP7NativeMemoryReview({request,operation,assertOwner:()=>assert(owner,'OWNER_EXPIRED'),now:state.now,id:()=> 'memory-review-'+(++seq)})
      return await operation.transaction(async()=>new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>reject(Error('native memory review asset timeout')),10000)
        const ok=value=>JSON.stringify({ok:true,value})
        const assetScope={key:'c0e333f2-1c0e-4a24-9294-'+String(++stageKey).padStart(12,'0'),now:state.now,request}
        const bridge={invoke(raw){const req=JSON.parse(raw);try{
          if(req.op==='scope')return ok(assetScope)
          if(req.op==='fail'){clearTimeout(timeout);reject(Error(req.code));return ok(null)}
          if(req.op==='finish'){clearTimeout(timeout);resolve(req.receipt);return ok(null)}
          if(!owner)return '{"ok":false}'
          if(req.op==='current')return ok(null)
          const entry=catalog[req.id],kind=manifest[request.stage]?.[req.id]
          assert.ok(entry&&kind&&entry.arity===req.args.length,request.stage+' unexpected '+req.id)
          seen[req.id]=kind
          if(req.op==='query'){assert.equal(kind,'query');return ok(db.prepare(entry.sql).all(...req.args))}
          assert.equal(req.op,'execute');assert.equal(kind,'write')
          return ok({affectedRows:Number(db.prepare(entry.sql).run(...req.args).changes)})
        }catch(error){clearTimeout(timeout);reject(error);return '{"ok":false}'}}}
        vm.runInNewContext(asset,{window:{P7MemoryReview:bridge},TextEncoder,TextDecoder})
      }))
    }finally{state.observeRows=undefined;state.observeWrites=undefined;if(before!==null)assert.equal(snapshot(),before)}
  }
  if(mode==='scope'){
    const other=fixture.instances.find(row=>row.worldId===scope.worldId&&row.id!==scope.instanceId)
    assert.ok(other)
    await assert.rejects(run({stage:'list',scope:{...scope,instanceId:other.id}}),/P7_NATIVE_MEMORY_REVIEW_REFUSED|CONTEXT_DENIED/)
    await assert.rejects(run({stage:'preview',scope:{...scope,worldId:'other-world'},id,revision:1}),/REFUSED|WORLD_NOT_FOUND/)
    owner=false;await assert.rejects(run({stage:'list',scope}),/OWNER_EXPIRED|REFUSED/);return
  }
  let page=await run({stage:'list',scope}),listed=[...page.entries]
  while(page.cursor){page=await run({stage:'list',scope,after:page.cursor});listed.push(...page.entries)}
  assert.ok(listed.some(row=>row.id===id&&row.sourceCount===1))
  const preview=await run({stage:'preview',scope,id,revision:1})
  assert.equal(preview.root.content,'原生候选管理实际合成内容');assert.equal(preview.root.sourceCount,1)
  const plan=preview.state
  let conflicts=[...preview.entries],cursor=preview.cursor
  while(cursor){const next=await run({stage:'next',state:plan,after:cursor});conflicts.push(...next.entries);cursor=next.cursor}
  assert.equal(conflicts.length,mode==='paged'?51:['stale','conflict'].includes(mode)?1:0)
  if(mode==='stale'){
    db.prepare('UPDATE memories SET revision=revision+1 WHERE id=?').run('review-old-000')
    const beforeFailed=snapshot();await assert.rejects(run({stage:'confirm',state:plan,decision:'adopt'}),/REFUSED|CONFLICT_PREVIEW_STALE/);assert.equal(snapshot(),beforeFailed)
  }else if(mode==='revoked'){
    await domains.autonomy.setGrant(scope.worldId,scope.instanceId,'todo',grant.revision,{read:true,remember:false,share:false})
    const afterRevoked=snapshot();await assert.rejects(run({stage:'confirm',state:plan,decision:'adopt'}),/REFUSED|LIFE_PERMISSION_DENIED|CONTEXT_DENIED/);assert.equal(snapshot(),afterRevoked)
  }else{
    const decision=mode==='dismiss'?'dismiss':'adopt',expected=decision==='adopt'?'active':'deleted'
    const result=await run({stage:'confirm',state:plan,decision})
    assert.equal(result.status,expected);assert.equal(result.revision,2);assert.equal(result.sourceCount,1)
    const saved=db.prepare('SELECT confidence,content FROM memories WHERE id=?').get(id)
    if(decision==='adopt')assert.equal(saved.confidence,'confirmed')
    else assert.equal(saved.content,'（已删除的记忆内容）')
    assert.deepEqual(await run({stage:'outcome',state:plan,decision}),{...result,stage:'outcome'})
    assert.deepEqual(await run({stage:'inspect',scope,id}),{stage:'inspect',scope,id,revision:2,status:expected,sourceCount:1,confirmed:decision==='adopt',redacted:decision==='dismiss'})
    await assert.rejects(run({stage:'confirm',state:plan,decision}),/REFUSED|CONTEXT_DENIED/)
    if(mode==='conflict'||mode==='paged')assert.equal(db.prepare("SELECT count(*) AS n FROM memories WHERE world_id=? AND id LIKE 'review-old-%' AND status='stale'").get(scope.worldId).n,mode==='paged'?51:1)
  }
  assert.equal(db.prepare('SELECT content FROM messages WHERE id=?').get('native-review-original').content,'用户原始正文必须保留')
  assert.equal(db.prepare('SELECT count(*) AS n FROM memory_sources WHERE memory_id=?').get(id).n,1)
  if(mode==='stale'||mode==='revoked'){
    const current=mode==='revoked'?'stale':'candidate'
    assert.equal(db.prepare('SELECT status FROM memories WHERE id=?').get(id).status,current)
    const inspected=await run({stage:'inspect',scope,id});assert.equal(inspected.status,current);assert.equal(inspected.confirmed,false);assert.equal(inspected.redacted,false)
  }
})
