import assert from 'node:assert/strict'
import test from 'node:test'
import { DatabaseSync } from 'node:sqlite'
import { mkdtempSync, readFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createHash } from 'node:crypto'
import { shallowRef } from 'vue'
import { createKanataSqliteChatRuntime } from '../src/application/kanataSqliteChatRuntime.js'
import { createAIClient } from '../src/platform/ai/client.js'
import { readKanataSqliteReplyContext } from '../src/application/kanataSqliteReplyContext.js'
import { commitKanataSqlitePreparedReply } from '../src/application/kanataSqliteReplyCommit.js'
import { createKanataSqliteDomains } from '../src/features/chat/storage/sqlite/kanataSqliteDomains.js'
import { createKanataConversationRepository } from '../src/features/chat/storage/sqlite/kanataConversationRepository.js'
import { createKanataMessageRepository } from '../src/features/chat/storage/sqlite/kanataMessageRepository.js'
import { createKanataDeferredReplyRepository } from '../src/features/chat/storage/sqlite/kanataDeferredReplyRepository.js'
import { deferredReplyWrites } from '../src/features/chat/storage/sqlite/kanataDeferredReplySql.js'
import { activityTimingWorld,busyActor,autonomyQueries } from '../src/features/chat/storage/sqlite/kanataAutonomyRepository.js'
import { kanataLocalTime } from '../src/features/chat/autonomy/kanataAutonomy.js'
import { selectKanataWindowActors } from '../src/features/chat/storage/sqlite/kanataWindowActors.js'
import { createKanataBudgetSelection } from '../src/features/chat/domain/kanataBudgetSelection.js'
import { createKanataChatViewRepository } from '../src/features/chat/storage/sqlite/kanataChatViewRepository.js'
import { migrateKanataSchema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { kanataSchemaAdapter } from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import { m2Fixture, m2FixtureCommands } from './helpers/kanataSqliteM2Fixture.js'
import { resolveKanataCharacter } from '../src/features/chat/domain/kanataManagementCore.js'
import {messageQueries} from '../src/features/chat/storage/sqlite/kanataRepositorySql.js'

async function setup(t) {
  const db = new DatabaseSync(':memory:')
  t.after(() => db.close())
  db.exec('PRAGMA foreign_keys=ON')
  const reads = []
  let failingSql = ''
  const operation = { async transaction(work) {
    db.exec('BEGIN IMMEDIATE')
    try {
      const result = await work({
        async query(sql, parameters = []) {
          const rows = db.prepare(sql).all(...parameters)
          reads.push({ sql, parameters, rows: rows.length, keys: Object.keys(rows[0] ?? {}) })
          return rows
        },
        async execute(sql, parameters = []) {
          if (failingSql && sql.includes(failingSql)) throw new Error('INJECTED_WRITE_FAILURE')
          return { affectedRows: Number(db.prepare(sql).run(...parameters).changes) }
        },
      })
      db.exec('COMMIT')
      return result
    } catch (error) {
      db.exec('ROLLBACK')
      throw error
    }
  } }
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture = m2Fixture()
  await operation.transaction(async tx => {
    for (const { sql, parameters } of m2FixtureCommands(fixture)) await tx.execute(sql, parameters)
  })
  return { db, reads, operation, fixture, failOn: text => { failingSql = text } }
}

test('M4 chat metadata reads a scoped light projection without projecting cards or history', async t => {
  const { operation, fixture, reads } = await setup(t)
  const { worldId, id: conversationId, title, participantIds } = fixture.conversations[0]
  const scope = { worldId, conversationId }
  const alternate = fixture.worlds.find(world => world.id !== worldId)
  const repository = createKanataChatViewRepository(operation)
  reads.length = 0
  const view = await repository.load(scope)
  assert.equal(view.conversation.title, title)
  assert.equal(view.world.id, worldId)
  assert.equal(view.members.entries.length, 1)
  assert.ok(participantIds.includes(view.members.entries[0].id))
  assert.equal(view.members.entries[0].name, resolveKanataCharacter(fixture, view.members.entries[0].id).name)
  assert.equal(view.members.cursor, null)
  assert.deepEqual(reads.map(read => read.parameters.slice(0, 2)), [[worldId, conversationId], [worldId, conversationId]])
  assert.ok(reads.every(read => read.rows <= 51))
  assert.ok(reads.every(read => !/\b(messages|raw_data_json|imported_json)\b/i.test(read.sql)))
  assert.ok(reads.every(read => !read.keys.some(key => /json|extensions/.test(key))))
  assert.equal(await repository.load({ ...scope, worldId: alternate.id }), null)
  await assert.rejects(repository.members(scope, -2), /CURSOR_INVALID/)
})

test('shared reply context binds actual scoped prompt, life grant, provenance, and owner without writing', async t => {
  const { db, reads, operation, fixture } = await setup(t)
  let sequence = 0
  const tools = { id: () => `context-proof-${++sequence}`, clock: () => 90000 }
  const domains = createKanataSqliteDomains(operation, tools)
  const messages = createKanataMessageRepository(operation, tools)
  const conversation = fixture.conversations[0]
  const scope = { worldId: conversation.worldId, conversationId: conversation.id }
  const identity = fixture.identities.find(row => row.worldId === scope.worldId)
  const speaker = fixture.instances.find(row => row.worldId === scope.worldId && conversation.participantIds.includes(row.id))
  const source = { ...scope, id: 'context-proof-source', role: 'user', senderType: 'user', senderId: identity.id,
    senderNameSnapshot: identity.displayName, content: '专项目标词', createdAt: 90000,
    revision: 1, status: 'complete', turnId: 'context-proof-turn', batchId: 'context-proof-turn' }
  await messages.insert(source)
  await domains.lorebook.save({ id: 'context-proof-lore', worldId: scope.worldId, scope: 'world', ownerId: scope.worldId,
    keys: ['专项目标词'], content: '专项目标词命中许可设定', priority: 20, activationRule: 'keyword', visibility: 'public',
    sourceTag: 'synthetic', revision: 1, enabled: true, knownBy: [] }, null)
  const alternate = fixture.worlds.find(row => row.id !== scope.worldId)
  await domains.lorebook.save({ id: 'context-proof-private-other', worldId: alternate.id, scope: 'world', ownerId: alternate.id,
    keys: ['专项目标词'], content: '禁止跨世界的合成秘密', priority: 20, activationRule: 'keyword', visibility: 'public',
    sourceTag: 'synthetic', revision: 1, enabled: true, knownBy: [] }, null)
  let life = '许可待办版本一'
  const input = { scope, source, conversationRevision: conversation.revision, instanceId: speaker.id,
    messages, domains, lifeReaders: { todo: async () => life, weight: async () => assert.fail('no permission to read') },
    assertOwner() {} }
  const rowsBefore = db.prepare('SELECT count(*) AS n FROM messages').get().n
  const a = await readKanataSqliteReplyContext(input)
  const b = await readKanataSqliteReplyContext(input)
  assert.equal(a.fingerprint, b.fingerprint)
  assert.match(a.fingerprint, /^[a-f0-9]{64}$/)
  assert(a.prompt.messages[0].content.includes('专项目标词命中许可设定'))
  assert(a.prompt.messages.some(row => row.role === 'user' && row.content.includes('专项目标词')))
  assert(!JSON.stringify(a.prompt.messages).includes('禁止跨世界的合成秘密'))
  assert(a.provenance.history.some(row => row.id === source.id && row.revision === source.revision))
  assert(a.provenance.life.some(item => item.moduleId === 'todo'))
  life = '许可待办版本二'
  const changed = await readKanataSqliteReplyContext(input)
  assert.notEqual(changed.fingerprint, a.fingerprint)
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages').get().n, rowsBefore)
  await assert.rejects(readKanataSqliteReplyContext({ ...input, scope: { ...scope, worldId: alternate.id } }), /SPEAKER_ACCESS_DENIED/)
  await assert.rejects(readKanataSqliteReplyContext({ ...input, source: { ...source, revision: 2 } }), /STALE_TURN/)
  db.prepare('INSERT INTO archived_message_marks(world_id,conversation_id,message_id) VALUES(?,?,?)')
    .run(scope.worldId, scope.conversationId, source.id)
  await assert.rejects(readKanataSqliteReplyContext(input), /STALE_TURN/)
  db.prepare('DELETE FROM archived_message_marks WHERE message_id=?').run(source.id)
  reads.length = 0
  let guard = 0
  await assert.rejects(readKanataSqliteReplyContext({ ...input,
    assertOwner() { if (++guard > 1) throw Error('OWNER_REVOKED') } }), /OWNER_REVOKED/)
  assert.equal(reads.length, 1)
  const dir = mkdtempSync(join(tmpdir(),'kanata-context-readonly-'))
  const file = join(dir,'snapshot.db')
  db.prepare('VACUUM INTO ?').run(file)
  const hash = () => createHash('sha256').update(readFileSync(file)).digest('hex')
  const original = hash()
  const readonly = new DatabaseSync(file,{readOnly:true})
  try {
    // The same existing context engine must work with a truly read-only
    // connection and no execute permission. It is a prerequisite for the
    // native signed-asset read path, not a production authorization check.
    const readOperation = {
      async transaction(work) {
        readonly.exec('BEGIN')
        try {
          const result = await work({
            async query(sql, parameters=[]) { return readonly.prepare(sql).all(...parameters) },
            async execute() { assert.fail('context attempted a write') },
          })
          readonly.exec('COMMIT')
          return result
        } catch (failure) {
          readonly.exec('ROLLBACK')
          throw failure
        }
      },
    }
    const fromReadOnly = await readKanataSqliteReplyContext({ ...input,
      messages: createKanataMessageRepository(readOperation,tools),
      domains: createKanataSqliteDomains(readOperation,tools) })
    assert.equal(fromReadOnly.fingerprint, changed.fingerprint)
    assert.equal(hash(),original)
  } finally { readonly.close(); rmSync(dir,{recursive:true,force:true}) }
  const commit = {
    scope, source, conversationRevision: conversation.revision, instanceId: speaker.id,
    readCurrent: () => readKanataSqliteReplyContext(input), messages,
    responseContent: '合成完整上下文回复', bubbleLimit: 1, ...tools, assertOwner() {},
  }
  await assert.rejects(commitKanataSqlitePreparedReply({ ...commit, expectedFingerprint: a.fingerprint }), /STALE_CONTEXT/)
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages').get().n, rowsBefore)
  const saved = await commitKanataSqlitePreparedReply({ ...commit, expectedFingerprint: changed.fingerprint })
  assert.equal(saved.sourceId, source.id)
  const reply = db.prepare('SELECT role,sender_id,reply_to_message_id,reply_to_revision,turn_id,content FROM messages WHERE id=?')
    .get(saved.messageIds[0])
  assert.deepEqual({ ...reply }, { role: 'assistant', sender_id: speaker.id,
    reply_to_message_id: source.id, reply_to_revision: 1, turn_id: source.turnId, content: '合成完整上下文回复' })
  assert.equal(db.prepare('SELECT count(*) AS n FROM message_life_sources WHERE message_id=? AND module_id=?')
    .get(saved.messageIds[0],'todo').n,1)
  await assert.rejects(commitKanataSqlitePreparedReply({ ...commit, expectedFingerprint: changed.fingerprint }), /STALE_CONTEXT/)
  assert.equal(db.prepare('SELECT count(*) AS n FROM messages').get().n, rowsBefore+1)
})

test('G4 long prompt history activates tail keywords unchanged and reply CAS projects only identities',async t=>{
  const {operation,fixture,reads}=await setup(t)
  let sequence=0,maxRows=0,maxText=0,calls=0
  const tools={id:()=>`long-prompt-${++sequence}`,clock:()=>1800000}
  const observed={transaction:action=>operation.transaction(tx=>action({execute:tx.execute,query:async(sql,args)=>{
    const rows=await tx.query(sql,args);maxRows=Math.max(maxRows,rows.length)
    for(const row of rows)for(const value of Object.values(row))if(typeof value==='string')maxText=Math.max(maxText,Array.from(value).length)
    return rows
  }}))}
  const domains=createKanataSqliteDomains(observed,tools),messages=createKanataMessageRepository(observed,tools)
  const conversations=createKanataConversationRepository(observed),deferred=createKanataDeferredReplyRepository(observed)
  const scope={worldId:fixture.messages[0].worldId,conversationId:fixture.messages[0].conversationId}
  const {replyToMessageId:_reply,replyToRevision:_revision,...base}=fixture.messages[1]
  const long={...base,id:'long-prompt-history',revision:1,createdAt:80000,lifeSources:[],
    content:'甲'.repeat(63994)+'尾部激活词',senderNameSnapshot:'名'.repeat(6000)}
  await messages.insert(long)
  await domains.lorebook.save({id:'long-prompt-lore',worldId:scope.worldId,scope:'world',ownerId:scope.worldId,
    keys:['尾部激活词'],content:'长消息尾部世界书命中',priority:20,activationRule:'keyword',visibility:'public',
    sourceTag:'synthetic',revision:1,enabled:true,knownBy:[]},null)
  let tail=Promise.resolve()
  const run=(request,action)=>{
    const result=tail.then(async()=>{request.assertOwner?.();const value=await action();request.assertOwner?.();return value})
    tail=result.catch(()=>{});return result
  }
  const generation=shallowRef(0)
  const candidate={generation,isAvailable:()=>true,release:async()=>{generation.value++},
    withRepositories:(request,work)=>run(request,()=>work(messages,conversations,deferred,domains)),
    withDomains:(request,work)=>run(request,()=>work(domains))}
  const runtime=createKanataSqliteChatRuntime({candidate,auth:{sessionRevision:1,isLocked:false},...tools,
    completion:async options=>{
      calls++;assert(options.messages[0].content.includes('长消息尾部世界书命中'))
      assert(options.messages.some(row=>row.content.includes('普通继续')))
      assert(!options.messages.some(row=>row.content===long.content));return {content:'合成回复'}
    }})
  try{
    runtime.activate(scope);reads.length=0;maxRows=maxText=0
    await runtime.send(scope.conversationId,{text:'普通继续',timing:'immediate'})
    assert.equal(calls,1);assert(maxRows<=51&&maxText<=4097)
    const writes=reads.filter(row=>row.sql===messageQueries.transcriptForAppend)
    assert(writes.length>0);assert(writes.every(row=>row.keys.join() === 'id,revision'))
    reads.length=0
    await assert.rejects(runtime.send(scope.conversationId,{retryMessageId:long.id,timing:'immediate'}),/RETRY_SOURCE_UNAVAILABLE/)
    assert(reads.filter(row=>row.parameters.includes(long.id)).every(row=>!row.keys.some(key=>/content|part/.test(key))))
    assert.equal(calls,1)
  }finally{await runtime.dispose()}
})

test('M4 cost buckets match exact ranked greedy selection across mixed costs and ties', () => {
  for (let seed = 0; seed < 20; seed++) {
    const entries = Array.from({ length: 1700 }, (_, id) => ({
      id, score: (seed + id * 2) % 19, cost: 9 + (id * 179 + seed * 13) % 220,
    }))
    const compare = (a, b) => b.score - a.score || b.id - a.id
    const selection = createKanataBudgetSelection(4000, compare)
    for (const row of entries) selection.offer(row, row.cost)
    let remaining = 4000
    const expected = entries.sort(compare).filter(entry => {
      if (entry.cost > remaining) return false
      remaining -= entry.cost
      return true
    })
    assert.deepEqual(selection.finish(), expected)
  }
})

test('M4 reply-timing CAS and pending activity acceleration roll back together', async t => {
  const { operation, fixture, failOn } = await setup(t)
  const { worldId, id: conversationId } = fixture.conversations[0]
  const scope = { worldId, conversationId }
  const repository = createKanataConversationRepository(operation)
  const previous = await repository.get(scope)
  await repository.updateChatSettings(scope, previous.revision, { replyTiming: { enabled: true, waitMs: 5000 } }, 2000)
  await assert.rejects(repository.updateChatSettings(scope, previous.revision, { mode: 'roleplay' }, 2000), /REVISION_CONFLICT/)
  const before = await repository.get(scope)
  failOn('not_before=min')
  await assert.rejects(repository.updateChatSettings(scope, before.revision, { replyTiming: { enabled: false, waitMs: 5000 } }, 2000),
    /INJECTED_WRITE_FAILURE/)
  assert.deepEqual(await repository.get(scope), before)
})

test('M4 real SQLite runtime keeps identical access shape from 1k to 10k messages', async t => {
  const counts = []
  for (const size of [1000, 10000]) {
    const { db, reads, operation, fixture } = await setup(t)
    const { worldId, id: conversationId } = fixture.conversations[0]
    const { id: senderId } = fixture.identities.find(row => row.worldId === worldId)
    const scope = { worldId, conversationId }
    db.prepare(`WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<?)
      INSERT INTO messages(id,world_id,conversation_id,role,sender_type,sender_id,sender_name_snapshot,
        content,created_at,revision,status,turn_id,batch_id,extensions_json)
      SELECT 'm4-load-'||n,?,?,'user','user',?,'合成','合成历史',n+2000,1,'complete','load-turn','load-batch','{}' FROM seq`)
      .run(size, worldId, conversationId, senderId)
    let sequence = 0
    const tools = { id: () => 'qa-' + size + '-' + (++sequence), clock: () => 90000 }
    const domains = createKanataSqliteDomains(operation, tools)
    const messages = createKanataMessageRepository(operation, tools)
    const conversations = createKanataConversationRepository(operation)
    const deferred = createKanataDeferredReplyRepository(operation)
    const generation = shallowRef(0)
    let calls = 0
    let lastSystem
    let tail = Promise.resolve()
    function run(request, task) {
      const result = tail.then(async () => {
        request.assertOwner?.()
        const value = await task()
        request.assertOwner?.()
        return value
      })
      tail = result.catch(() => {})
      return result
    }
    const candidate = {
      generation, isAvailable: () => true, release: async () => { generation.value++ },
      withRepositories: (request, work) => run(request, () => work(messages, conversations, deferred, domains)),
      withDomains: (request, work) => run(request, () => work(domains)),
      loadConversationView: request => run(request, () => domains.chatView.load(request)),
      readConversationMembers: (request, cursor) => run(request, () => domains.chatView.members(request, cursor)),
    }
    const runtime = createKanataSqliteChatRuntime({
      candidate, auth: { sessionRevision: 1, isLocked: false }, clock: tools.clock, id: tools.id,
      completion: async options => {
        calls++
        lastSystem = options.messages[0].content
        assert.ok(options.messages.length <= 41)
        options.onDelta?.('合成')
        return { content: '一段合成回复\n\n二段合成回复' }
      },
    })
    const view = runtime.createViewModel()
    reads.length = 0
    const originalStringify = JSON.stringify
    const originalClone = globalThis.structuredClone
    const fullGraphs = []
    let serializedSourceObjects = 0
    let singleSourceWrites = 0
    let highHeapSample = 0
    const observe = value => {
      if (value && Object.hasOwn(value, 'messageId') && Object.hasOwn(value, 'revision') && Object.keys(value).length === 2) {
        singleSourceWrites++
        if (singleSourceWrites % 50 === 0) highHeapSample = Math.max(highHeapSample, process.memoryUsage().heapUsed)
      }
      if (Array.isArray(value)) {
        for (const entry of value) serializedSourceObjects += entry?.sourceRefs?.length ?? 0
      }
      if (value && typeof value === 'object' && ['worlds', 'conversations', 'messages', 'cards'].every(key => Object.hasOwn(value, key))) {
        fullGraphs.push(Object.keys(value))
      }
    }
    JSON.stringify = (value, ...args) => { observe(value); return originalStringify(value, ...args) }
    globalThis.structuredClone = (...args) => { observe(args[0]); return originalClone(...args) }
    try {
      runtime.activate(scope)
      await view.open(conversationId)
      assert.equal(view.window.messages.value.length, 50)
      assert.equal(await view.window.older(), true)
      assert.equal(view.window.messages.value.length, 100)
      const onDelta = value => assert.equal(value.content, '合成')
      const result = await runtime.send(conversationId, { text: '合成 M4 请求', onDelta, timing: 'immediate' })
      assert.equal(calls, 1)
      assert.equal((await messages.replies(scope, result.messageId)).messages.length, 2)
      await runtime.reviseMessage(result.messageId, 1, { content: '合成修订', deleted: false })
      assert.equal((await messages.get(scope, result.messageId)).revision, 2)
      assert.deepEqual(fullGraphs, [])
      assert.ok(reads.every(read => read.rows <= 51))
      counts.push(reads.length)

      const instanceId = fixture.instances.find(row => row.worldId === worldId && fixture.conversations[0].participantIds.includes(row.id)).id
      db.prepare(`INSERT INTO memories(id,world_id,owner_type,owner_id,owner_instance_id,layer,memory_key,content,status,revision,visibility)
        VALUES('wide-prompt-memory',?,'character',?,?,'L3','合成来源','合成待引用记忆','active',1,'private')`).run(worldId, instanceId, instanceId)
      db.prepare(`INSERT INTO memory_sources(world_id,memory_id,message_id,message_revision)
        SELECT world_id,'wide-prompt-memory',id,revision FROM messages WHERE world_id=? AND conversation_id=? AND id GLOB 'm4-load-*'`)
        .run(worldId, conversationId)
      reads.length = 0
      const heapAtStart = process.memoryUsage().heapUsed
      await assert.rejects(runtime.send(conversationId, { text: '合成宽来源', timing: 'immediate' }), { code: 'CONTEXT_BUDGET_EXCEEDED', sourceSaved: true })
      assert.equal(calls, 1)
      assert.equal(serializedSourceObjects, 0, 'ordinary send must not assemble or serialize a source-reference array')
      const sourcePages = reads.filter(read => read.keys.join() === 'message_id,message_revision')
      assert.ok(sourcePages.length > 1 && sourcePages.reduce((total, page) => total + page.rows, 0) < size)
      assert.ok(singleSourceWrites < size)
      assert.ok(!reads.some(read => /SELECT (?:instance_id|kind,target_memory_id|event_id) FROM memory_/.test(read.sql)))
      t.diagnostic(JSON.stringify({size, sourcePages:sourcePages.length, sourcePageMax:Math.max(...sourcePages.map(page=>page.rows)),
        serializedSourceObjects,singleSourceWrites, heapAtStart, highHeapSample, retainedWindow:view.window.messages.value.length}))

      db.prepare(`DELETE FROM memory_sources WHERE world_id=? AND memory_id='wide-prompt-memory'
        AND cast(substr(message_id,9) AS INTEGER)>55`).run(worldId)
      await domains.memories.archiveSource(worldId, { messageId: 'm4-load-1', revision: 1 })
      const sent = await runtime.send(conversationId, { text: '合成可引用来源', timing: 'immediate' })
      assert.equal(calls, 2)
      assert.equal((await messages.replies(scope, sent.messageId)).messages.length, 2)
      const expectedRefs = db.prepare(`SELECT message_id AS messageId,message_revision AS revision FROM memory_sources
        WHERE world_id=? AND memory_id='wide-prompt-memory' ORDER BY message_id`).all(worldId).map(row => ({ ...row }))
      assert.equal(expectedRefs.length, 55)
      const json = lastSystem.split('\n').find(line => line.startsWith('可追溯的动态记忆')).split('：')[1]
      assert.deepEqual(JSON.parse(json).find(row => row.id === 'wide-prompt-memory'), {
        id: 'wide-prompt-memory', layer: 'L3', content: '合成待引用记忆', confidence: 'statement', sourceRefs: expectedRefs,
      })
      assert.equal(serializedSourceObjects, 0)
    } finally {
      JSON.stringify = originalStringify
      globalThis.structuredClone = originalClone
      view.dispose()
      await runtime.dispose()
      await tail
    }
  }
  assert.equal(counts[0], counts[1])
  t.diagnostic(JSON.stringify({ seeds: [1000, 10000], queryCounts: counts, recent: 50, window: 100, fullGraphCalls: 0 }))
})
test('M4 turn source and deferred task roll back on a failed link write and retry exactly once', async t => {
  const { operation, fixture, failOn } = await setup(t)
  const scope = { worldId: fixture.conversations[0].worldId, conversationId: fixture.conversations[0].id }
  const tools = { clock: () => 2000, id: () => 'm4-unused' }
  const { turns } = createKanataSqliteDomains(operation, tools)
  const repository = createKanataMessageRepository(operation, tools)
  const source = { ...fixture.messages[0], ...scope, id: 'm4-source-atomic', revision: 1, createdAt: 2000, lifeSources: [] }
  const deferred = { id: 'm4-task-atomic', sourceId: source.id, sourceRevision: 1, notBefore: 3000, expiresAt: 9000, activityDelay: false }
  failOn('INSERT INTO task_sources')
  await assert.rejects(turns.save(scope, { source, retry: false, conversationRevision: fixture.conversations[0].revision, deferred }), /INJECTED_WRITE_FAILURE/)
  assert.equal(await repository.get(scope, source.id), null)
  failOn('')
  assert.equal((await turns.save(scope, { source, retry: false, conversationRevision: fixture.conversations[0].revision, deferred })).id, deferred.id)
  assert.equal((await turns.save(scope, { source, retry: false, conversationRevision: fixture.conversations[0].revision, deferred })).id, deferred.id)
  assert.equal((await repository.get(scope, source.id)).revision, 1)
  await repository.insert({ ...source, id: 'm4-newer-source', createdAt: 2001 })
  await assert.rejects(turns.save(scope, { source, retry: true, conversationRevision: fixture.conversations[0].revision, deferred }), /STALE_TURN/)
})

test('M4 candidate history archive freezes protected components and keeps archived messages addressable',async t=>{
  const {operation,fixture,db,failOn,reads}=await setup(t)
  const {worldId,id:conversationId,participantIds}=fixture.conversations[0]
  const scope={worldId,conversationId}
  const senderId=fixture.identities.find(identity=>identity.worldId===worldId).id
  const instanceId=fixture.instances.find(actor=>participantIds.includes(actor.id)).id
  const tools={clock:()=>90000,id:()=> 'archive-id'}
  const messages=createKanataMessageRepository(operation,tools)
  const domains=createKanataSqliteDomains(operation,tools)
  db.prepare(`WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<250)
    INSERT INTO messages(id,world_id,conversation_id,role,sender_type,sender_id,sender_name_snapshot,
      content,created_at,revision,status,turn_id,batch_id,extensions_json)
    SELECT 'archive-'||n,?,?,'user','user',?,'合成','合成归档',n+5000,1,'complete','archive-turn','archive-batch','{}' FROM seq`)
    .run(worldId,conversationId,senderId)
  db.prepare("UPDATE messages SET reply_to_message_id='archive-2',reply_to_revision=1 WHERE id='archive-250'").run()
  const before=await messages.previewArchive(scope)
  await domains.memories.save({id:'archive-source-memory',worldId,ownerType:'character',ownerId:instanceId,layer:'L3',
    key:'合成引用保护',content:'合成',status:'active',visibility:'private',revision:1,sourceRefs:[{messageId:'archive-1',revision:1}]},null)
  await assert.rejects(messages.confirmArchive(scope,before,'archive-first'),/ARCHIVE_PREVIEW_STALE/)
  db.prepare("UPDATE worlds SET extensions_json=json_set(extensions_json,'$.legacyNested',json(?)) WHERE id=?")
    .run(JSON.stringify([{ arbitrary:'archive-3' }]), worldId)
  const plan=await messages.previewArchive(scope)
  assert.equal(plan.count,before.count-2)
  failOn('INSERT INTO archived_message_marks')
  await assert.rejects(messages.confirmArchive(scope,plan,'archive-first'),/INJECTED_WRITE_FAILURE/)
  failOn('')
  assert.deepEqual(await messages.previewArchive(scope),plan)
  reads.length=0
  const receipt=await messages.confirmArchive(scope,plan,'archive-first')
  assert.deepEqual(await messages.confirmArchive(scope,plan,'archive-first'),receipt)
  assert.equal(receipt.archivedCount,plan.count)
  assert.ok(reads.every(query=>query.rows<=128))
  const marked=db.prepare('SELECT message_id FROM archived_message_marks WHERE world_id=? AND conversation_id=?').all(worldId,conversationId)
    .map(row=>row.message_id)
  assert.equal(marked.length,plan.count)
  assert.ok(marked.includes('archive-4') && !marked.includes('archive-3'))
  assert.ok(!marked.includes('archive-1')&&!marked.includes('archive-2')&&!marked.includes('archive-250'))
  assert.equal((await messages.quote(scope,'archive-3')).content,'合成归档')
  assert.equal((await messages.locate(scope,'archive-3',10)).messages[0].id,'archive-3')
  assert.equal((await messages.previewArchive(scope)).count,0)
})

test('M4 history handles Unicode normalization and scope-bound continuations after a sparse scan', async t => {
  const { operation, fixture, db, reads } = await setup(t)
  const scope = { worldId: fixture.conversations[0].worldId, conversationId: fixture.conversations[0].id }
  const tools = { clock: () => 2000, id: () => 'm4-unused' }
  const repository = createKanataMessageRepository(operation, tools)
  const source = { ...fixture.messages[0], ...scope, id: 'm4-history-match', revision: 1, createdAt: 2000, lifeSources: [], content: 'ＨＥＬＬＯ 世界' }
  await repository.insert(source)
  db.prepare(`WITH RECURSIVE seq(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM seq WHERE n<1601)
    INSERT INTO messages(id,world_id,conversation_id,role,sender_type,sender_id,sender_name_snapshot,
      content,created_at,revision,status,turn_id,batch_id,extensions_json)
    SELECT 'm4-search-'||n,?,?,'user','user',?,'合成','不匹配',n+2000,1,'complete','search-turn','search-batch','{}' FROM seq`)
    .run(scope.worldId, scope.conversationId, source.senderId)
  reads.length = 0
  const first = await repository.searchHistory(scope, 'hello')
  assert.deepEqual(first.messages, [])
  assert.ok(first.cursor)
  assert.equal(reads.length, 32)
  assert.ok(reads.every(read => read.rows <= 51))
  await assert.rejects(repository.searchHistory(scope, 'different', first.cursor), /CURSOR_INVALID/)
  const other = fixture.worlds.find(world => world.id !== scope.worldId)
  await assert.rejects(repository.searchHistory({ ...scope, worldId: other.id }, 'hello', first.cursor), /CURSOR_INVALID/)
  const next = await repository.searchHistory(scope, 'hello', first.cursor)
  assert.deepEqual(next.messages.map(row => row.id), [source.id])
  assert.equal(next.cursor, null)
})
test('M4 autonomy rotates the exact legacy locale order across actor batches and wraps', async () => {
  const ids = Array.from({ length: 321 }, (_, index) => 'actor' + ['.', '_', '-', ':'][index % 4] +
    ['a', 'A', 'z', 'Z'][index % 4] + (321 - index)).sort()
  for (const group of [ids, ids.slice(0, 6)]) {
    const order = [...group].sort((a, b) => a.localeCompare(b, 'en'))
    for (const offset of [0, 1, Math.floor(group.length / 2), group.length - 1]) {
      const visit = async function* () { yield* group }
      assert.deepEqual(await selectKanataWindowActors(visit, offset, group.length),
        [...order.slice(offset), ...order.slice(0, offset)].slice(0, 8))
    }
  }
})
test('MR2 wide chat keeps ordered legacy tags and rolls back its SQL work set', async t => {
  const { seedWideChatSources, chatReplyTagCheck } = await import('../docs/qa/kanata-sqlite-m4/completion/fixture.mjs')
  for (const size of [1000, 10000]) {
    const { db, reads, operation, fixture, failOn } = await setup(t)
    const { worldId, id: conversationId, participantIds, revision } = fixture.conversations[0]
    const instanceId = fixture.instances.find(actor => participantIds.includes(actor.id)).id
    const scope = { worldId, conversationId, instanceId }
    let nextId = 0
    const tools = { id: () => 'g4-test-' + (++nextId), clock: () => 60000 }
    const domains = createKanataSqliteDomains(operation, tools)
    const messages = createKanataMessageRepository(operation, tools)
    await domains.autonomy.setGrant(worldId, instanceId, 'todo', 2, { read:true, remember:true, share:true })
    const { lifeSources: _oldTags, ...sample } = fixture.messages[0]
    const source = { ...sample, id: 'wide-user', createdAt: 50000, revision: 1 }
    await messages.insert(source)
    const seeds = await operation.transaction(tx => seedWideChatSources(tx, scope, source.id, size))
    reads.length = 0
    const history = [...await messages.historyForSpeaker(scope, instanceId, 12)].reverse()
    assert.ok(history.some(row => row.id === source.id))
    assert.ok(history.every(row => row.lifeSources === undefined))
    const memory = await domains.memories.readPrompt(scope, seeds.memoryId, 4000)
    const context = await domains.events.context(worldId, { instanceId, group: false }, [instanceId])
    assert.ok(context.events.some(row => row.id === seeds.eventId))
    assert.equal(memory.lifeSources, undefined)
    const expected = { sourceId:source.id, sourceRevision:1, conversationRevision:revision, speakerId:instanceId,
      speakerRevision:(await domains.characters.getInstance(worldId, instanceId)).revision }
    const reply = { ...sample, id:'wide-reply', role:'assistant', senderType:'character', senderId:instanceId,
      senderNameSnapshot:'合成', createdAt:50001, revision:1, replyToMessageId:source.id, replyToRevision:1 }
    const ref = ({ id, revision }) => ({ id, revision })
    const proof = { history:history.map(ref), recentMessages:12, memories:[ref(memory)], events:context.events.map(ref), life:[] }
    const append = () => messages.insertReplyBatch(scope, expected, [reply], proof)
    failOn('SELECT DISTINCT ?,?,json_extract(tag')
    await assert.rejects(append(), /INJECTED_WRITE_FAILURE/)
    assert.equal(db.prepare('SELECT count(*) AS n FROM messages WHERE id=?').get(reply.id).n, 0)
    assert.equal(db.prepare("SELECT count(*) AS n FROM sqlite_temp_master WHERE name='kanata_reply_proof'").get().n, 0)
    failOn('')
    await append()
    await append()
    const order = db.prepare(chatReplyTagCheck).get(worldId, source.id, reply.id, instanceId)
    assert.deepEqual({...order}, { tags:2*size+2,links:size+1,ordered_matches:2*size+2 })
    assert.ok(reads.every(row => row.rows<=51))
    await domains.autonomy.setGrant(worldId, seeds.deniedActor, 'todo', 1, { read:false, remember:false, share:false })
    const current = await messages.historyForSpeaker(scope, instanceId, 12)
    assert.ok(current.every(row => row.id !== reply.id && row.id !== source.id))
    await assert.rejects(append(), /KANATA_MESSAGE_REPLY_STALE/)
    t.diagnostic(JSON.stringify({ size, tags:order.tags, normalized:order.links, rollback:true, afterRevocation:'excluded' }))
  }
})

test('actual SQLite chat uses the real completion pipeline outside transactions with durable usage and stale-context refusal', async t => {
  for (const mode of ['success', 'context-changed', 'usage-refused', 'provider-incomplete']) {
    const { db, operation, fixture, failOn } = await setup(t)
    const conversation = fixture.conversations[0]
    const scope = { worldId: conversation.worldId, conversationId: conversation.id }
    const speaker = fixture.instances.find(row => row.worldId === scope.worldId && conversation.participantIds.includes(row.id))
    const alternate = fixture.worlds.find(row => row.id !== scope.worldId)
    let seq = 0, calls = 0, tail = Promise.resolve(), active = 0
    const tools = { id: () => `provider-proof-${mode}-${++seq}`, clock: () => 1800000 }
    const observed = { transaction: action => operation.transaction(async tx => {
      active++
      try { return await action(tx) } finally { active-- }
    }) }
    const domains = createKanataSqliteDomains(observed, tools)
    const messages = createKanataMessageRepository(observed, tools)
    const conversations = createKanataConversationRepository(observed)
    const deferred = createKanataDeferredReplyRepository(observed)
    const lore = { id: 'provider-proof-lore', worldId: scope.worldId, scope: 'world', ownerId: scope.worldId,
      keys: ['专项目标词'], content: '许可的角色背景', priority: 20, activationRule: 'keyword', visibility: 'public',
      sourceTag: 'synthetic', revision: 1, enabled: true, knownBy: [] }
    await domains.lorebook.save(lore, null)
    await domains.lorebook.save({ ...lore, id: 'provider-proof-other', worldId: alternate.id, ownerId: alternate.id,
      content: '不应发送的隔离世界背景' }, null)
    const run = (request, action) => {
      const result = tail.then(async () => { request.assertOwner(); const value = await action(); request.assertOwner(); return value })
      tail = result.catch(() => {})
      return result
    }
    const generation = shallowRef(0)
    const candidate = { generation, isAvailable: () => true, release: async () => { generation.value++ },
      withRepositories: (request, work) => run(request, () => work(messages, conversations, deferred, domains)),
      withDomains: (request, work) => run(request, () => work(domains)) }
    const { completeChat } = createAIClient(() => ({ aiProviderUrl: 'https://provider.invalid', aiApiKey: 'synthetic-only', aiModel: 'offline-test-model' }))
    const runtime = createKanataSqliteChatRuntime({ candidate, auth: { sessionRevision: 1, isLocked: false }, ...tools, completion: completeChat })
    const sourceContent = '专项目标词：真实调用链测试'
    const beforeFetch = globalThis.fetch
    globalThis.fetch = async (url, request) => {
      calls++
      assert.equal(active, 0, 'the provider runs outside database transactions')
      assert.equal(db.isTransaction, false)
      assert.equal(url, 'https://provider.invalid/v1/chat/completions')
      const payload = JSON.parse(request.body)
      assert.equal(payload.model, 'offline-test-model')
      assert.equal(payload.stream, true)
      assert.ok(payload.messages.some(row => row.role === 'user' && row.content.includes(sourceContent)))
      assert.ok(payload.messages.some(row => row.role === 'system' && row.content.includes('许可的角色背景')))
      assert.ok(!JSON.stringify(payload).includes('不应发送的隔离世界背景'))
      const source = db.prepare('SELECT turn_id FROM messages WHERE world_id=? AND conversation_id=? AND content=?')
        .get(scope.worldId, scope.conversationId, sourceContent)
      assert.ok(source)
      const pending = db.prepare('SELECT status,instance_id,model FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?')
        .get(scope.worldId, scope.conversationId, source.turn_id)
      assert.equal(pending.status, 'pending', 'usage must exist before chargeable work')
      assert.equal(pending.instance_id, speaker.id)
      assert.equal(pending.model, 'offline-test-model')
      if (mode === 'context-changed') await domains.lorebook.save({ ...lore, revision: 2, content: '模型执行期间已修改的背景' }, 1)
      return new Response([
        'data: '+JSON.stringify({ choices: [{ delta: { content: '实际解析的' } }] }),
        'data: '+JSON.stringify({ choices: [{ delta: { content: '合成回复' }, finish_reason: mode === 'provider-incomplete' ? 'content_filter' : 'stop' }], usage: { prompt_tokens: 12, completion_tokens: 4 } }),
        'data: [DONE]',
      ].join('\n\n')+'\n\n', { headers: { 'content-type': 'text/event-stream' } })
    }
    try {
      runtime.activate(scope)
      if (mode === 'usage-refused') failOn('INSERT INTO usage_events')
      if (mode === 'success') {
        const result = await runtime.send(scope.conversationId, { text: sourceContent, timing: 'immediate' })
        const replies = (await messages.replies(scope, result.messageId)).messages
        assert.equal(replies.length, 1)
        assert.equal(replies[0].content, '实际解析的合成回复')
        assert.equal(replies[0].senderId, speaker.id)
        assert.equal(replies[0].replyToMessageId, result.messageId)
      } else await assert.rejects(runtime.send(scope.conversationId, { text: sourceContent, timing: 'immediate' }),
        { code: mode === 'context-changed' ? 'STALE_CONTEXT' : mode === 'provider-incomplete' ? 'OUTPUT_INCOMPLETE' : 'INJECTED_WRITE_FAILURE', sourceSaved: true })
      const source = db.prepare('SELECT id,turn_id FROM messages WHERE world_id=? AND conversation_id=? AND content=?')
        .get(scope.worldId, scope.conversationId, sourceContent)
      assert.ok(source, 'source survives provider/usage or stale-context refusal')
      const rows = db.prepare('SELECT status,prompt_tokens,completion_tokens FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?')
        .all(scope.worldId, scope.conversationId, source.turn_id)
      if (mode === 'usage-refused') {
        assert.equal(calls, 0)
        assert.deepEqual(rows, [])
      } else {
        assert.equal(calls, 1)
        assert.deepEqual(rows.map(row => ({ ...row })), [{ status: mode === 'provider-incomplete' ? 'failed' : 'succeeded', prompt_tokens: 12, completion_tokens: 4 }])
      }
      if (mode !== 'success') assert.equal((await messages.replies(scope, source.id)).messages.length, 0)
    } finally {
      globalThis.fetch = beforeFetch
      await runtime.dispose()
      await tail
    }
  }
})

test('P7 live chat context stops before a later reader when actual SQLite grant is revoked during the first reader',async t=>{
  const {operation,fixture}=await setup(t)
  let sequence=0
  const tools={id:()=>`live-life-reader-${++sequence}`,clock:()=>90000}
  const domains=createKanataSqliteDomains(operation,tools),messages=createKanataMessageRepository(operation,tools)
  const conversation=fixture.conversations[0],scope={worldId:conversation.worldId,conversationId:conversation.id}
  const identity=fixture.identities.find(row=>row.worldId===scope.worldId)
  const speaker=fixture.instances.find(row=>row.worldId===scope.worldId&&conversation.participantIds.includes(row.id))
  const source={...scope,id:'live-life-reader-source',role:'user',senderType:'user',senderId:identity.id,
    senderNameSnapshot:identity.displayName,content:'合成权限检查',createdAt:90000,revision:1,status:'complete',
    turnId:'live-life-reader-turn',batchId:'live-life-reader-turn'}
  await messages.insert(source)
  const grant=async(module,read)=>domains.autonomy.setGrant(scope.worldId,speaker.id,module,
    (await domains.autonomy.getGrant(scope.worldId,speaker.id,module))?.revision??null,{read,remember:false,share:false})
  await grant('todo',true);await grant('weight',true)
  let first=0,later=0
  await assert.rejects(readKanataSqliteReplyContext({scope,source,conversationRevision:conversation.revision,
    instanceId:speaker.id,messages,domains,lifeReaders:{
      todo:async()=>{first++;await grant('weight',false);return '合成待办'},
      weight:async()=>{later++;return '已经撤权的体重'}},assertOwner(){}}),/LIFE_PERMISSION_REVISED/)
  assert.equal(first,1);assert.equal(later,0)
})

test('P7 live chat pending admission and each retry recheck real SQLite grants before actual HTTP',async t=>{
  const {operation,fixture,db}=await setup(t)
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  let sequence=0,requests=0,deltas=0
  const tools={id:()=>`live-attempt-${++sequence}`,clock:()=>90000}
  const domains=createKanataSqliteDomains(operation,tools),messages=createKanataMessageRepository(operation,tools)
  const conversations=createKanataConversationRepository(operation),deferred=createKanataDeferredReplyRepository(operation)
  const conversation=fixture.conversations[0],scope={worldId:conversation.worldId,conversationId:conversation.id}
  const speaker=fixture.instances.find(row=>row.worldId===scope.worldId&&conversation.participantIds.includes(row.id))
  const grant=async read=>domains.autonomy.setGrant(scope.worldId,speaker.id,'todo',
    (await domains.autonomy.getGrant(scope.worldId,speaker.id,'todo'))?.revision??null,{read,remember:false,share:false})
  await grant(true)
  const generation=shallowRef(0)
  const run=async(request,action)=>{request.assertOwner?.();const value=await action();request.assertOwner?.();return value}
  const candidate={generation,isAvailable:()=>true,release:async()=>{generation.value++},
    withRepositories:(request,work)=>run(request,()=>work(messages,conversations,deferred,domains)),
    withDomains:(request,work)=>run(request,()=>work(domains))}
  let mode='before-pending'
  const recordUsage=domains.usage.record
  domains.usage.record=async usage=>{
    await recordUsage(usage)
    if(mode==='after-pending'&&usage.status==='pending')await grant(false)
  }
  const complete=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid/v1/chat/completions',model:'fixture',apiKey:'synthetic'}),async()=>{
    requests++
    if(mode==='before-retry'&&requests===1){
      await grant(false)
      return new Response(JSON.stringify({choices:[{message:{content:'partial'},finish_reason:'length'}],usage:{prompt_tokens:10,completion_tokens:2}}),{headers:{'content-type':'application/json'}})
    }
    return new Response(JSON.stringify({choices:[{message:{content:'合成结果'},finish_reason:'stop'}],usage:{prompt_tokens:10,completion_tokens:2}}),{headers:{'content-type':'application/json'}})
  })
  const runtime=createKanataSqliteChatRuntime({candidate,auth:{sessionRevision:1,isLocked:false},...tools,
    lifeReaders:{todo:async()=>({note:'合成私密待办'})},
    completion:async options=>{if(mode==='before-pending')await grant(false);return complete(options)}})
  try{
    runtime.activate(scope)
    const before=db.prepare('SELECT count(*) AS n FROM usage_events').get().n
    await assert.rejects(runtime.send(scope.conversationId,{text:'合成权限检查',stream:false,timing:'immediate'}),/LIFE_PERMISSION_REVISED|STALE_CONTEXT/)
    assert.equal(requests,0);assert.equal(db.prepare('SELECT count(*) AS n FROM usage_events').get().n,before)
    await grant(true);mode='before-retry'
    await assert.rejects(runtime.send(scope.conversationId,{text:'合成截断检查',stream:false,timing:'immediate',onDelta:()=>{deltas++}}),/LIFE_PERMISSION_REVISED|STALE_CONTEXT/)
    assert.equal(requests,1);assert.equal(deltas,0);assert.equal(db.prepare('SELECT count(*) AS n FROM usage_events').get().n,before+1)
    assert.equal(db.prepare("SELECT status FROM usage_events ORDER BY started_at DESC LIMIT 1").get().status,'failed')
    await grant(true);mode='after-pending'
    await assert.rejects(runtime.send(scope.conversationId,{text:'合成持久后撤权',stream:false,timing:'immediate'}),/LIFE_PERMISSION_REVISED|STALE_CONTEXT/)
    assert.equal(requests,1)
    const blocked=db.prepare("SELECT status,error_code FROM usage_events WHERE error_code='STALE_CONTEXT'").all()
    assert.equal(blocked.length,1);assert.equal(blocked[0].status,'failed')
    assert.equal(db.prepare('SELECT count(*) AS n FROM usage_events').get().n,before+2)
  }finally{await runtime.dispose()}
})

// Same DB transaction shape as the native signed worker: use the actual M5
// immutable prompt/commit repository and the exact existing deferred finish SQL.
// A refused terminal row must roll back the assistant and provenance together.
test('deferred full-context reply and task terminal commit atomically on actual SQLite',async t=>{
  const {db,operation,fixture}=await setup(t)
  let seq=0
  const tools={id:()=>`deferred-atomic-${++seq}`,clock:()=>90000}
  const conversation=fixture.conversations[0],scope={worldId:conversation.worldId,conversationId:conversation.id}
  const identity=fixture.identities.find(row=>row.worldId===scope.worldId)
  const speaker=fixture.instances.find(row=>row.worldId===scope.worldId&&conversation.participantIds.includes(row.id))
  const source={...scope,id:'deferred-atomic-source',role:'user',senderType:'user',senderId:identity.id,senderNameSnapshot:identity.displayName,
    content:'等待专项源',createdAt:90000,revision:1,status:'complete',turnId:'deferred-atomic-turn',batchId:'deferred-atomic-turn'}
  const messages=createKanataMessageRepository(operation,tools),deferred=createKanataDeferredReplyRepository(operation)
  await messages.insert(source)
  const task={id:'deferred-atomic-task',sourceId:source.id,sourceRevision:1,notBefore:91000,expiresAt:250000,activityDelay:false}
  await deferred.schedule(scope,task,false);assert.equal(await deferred.claim(scope,90999),null);assert.equal((await deferred.claim(scope,91000)).id,task.id)
  const args=[scope.worldId,scope.conversationId,task.id]
  const state=()=>db.prepare('SELECT state,attempt,lease_until FROM background_tasks WHERE world_id=? AND conversation_id=? AND id=?').get(...args)
  const count=()=>db.prepare("SELECT count(*) AS n FROM messages WHERE world_id=? AND conversation_id=? AND reply_to_message_id=? AND role='assistant'").get(scope.worldId,scope.conversationId,source.id).n
  const expected={state:'running',attempt:1,lease_until:211000}
  assert.deepEqual({...state()},expected);assert.equal(count(),0)
  async function commit(wrong){
    return operation.transaction(async tx=>{
      const pinned={transaction:async fn=>fn(tx)}
      const pinnedMessages=createKanataMessageRepository(pinned,tools),domains=createKanataSqliteDomains(pinned,tools)
      const input={scope,source,conversationRevision:conversation.revision,instanceId:speaker.id,messages:pinnedMessages,domains,lifeReaders:{},assertOwner(){}}
      const readCurrent=()=>readKanataSqliteReplyContext(input),prepared=await readCurrent()
      const saved=await commitKanataSqlitePreparedReply({scope,source,conversationRevision:conversation.revision,instanceId:speaker.id,
        expectedFingerprint:prepared.fingerprint,readCurrent,messages:pinnedMessages,responseContent:'离线延迟回复',
        bubbleLimit:1,...tools,assertOwner(){}})
      assert.equal(count(),1)
      const reply=db.prepare('SELECT turn_id,reply_to_message_id,reply_to_revision,status,role FROM messages WHERE id=?').get(saved.messageIds[0])
      assert.deepEqual({...reply},{turn_id:source.turnId,reply_to_message_id:source.id,reply_to_revision:1,status:'complete',role:'assistant'})
      const result=await tx.execute(deferredReplyWrites.finish,['succeeded','',scope.worldId,scope.conversationId,wrong?'missing-task':task.id])
      if(result.affectedRows!==1)throw Error('P7_DEFERRED_FINISH_REFUSED')
      return saved.messageIds[0]
    })
  }
  await assert.rejects(commit(true),/P7_DEFERRED_FINISH_REFUSED/)
  assert.equal(count(),0);assert.deepEqual({...state()},expected)
  const id=await commit(false);assert.match(id,/^message-batch-/)
  assert.equal(count(),1);assert.deepEqual({...state()},{state:'succeeded',attempt:1,lease_until:0})
  await assert.rejects(commit(false),/STALE_CONTEXT|STALE_TURN/)
  assert.equal(count(),1)
})

test('native timing uses exact narrow catalog and real SQLite busy actor rules without trusting renderer flags',async t=>{
  const {db,fixture}=await setup(t)
  const src=readFileSync(new URL('../android/app/src/main/java/com/yubin/formyself/KanataP7NativeReplyTiming.java',import.meta.url),'utf8')
  for(const [name,sql] of Object.entries({WORLD:activityTimingWorld,BUSY:busyActor,ACCELERATE:deferredReplyWrites.accelerate})){
    const expression=src.match(new RegExp('static final String '+name+'=([\\s\\S]*?);'))?.[1]
    assert(expression,name)
    const text=[...expression.matchAll(/"(?:\\.|[^"\\])*"/g)].map(m=>JSON.parse(m[0])).join('')
    assert.equal(text,sql,name)
  }
  assert(autonomyQueries.includes(activityTimingWorld)&&autonomyQueries.includes(busyActor))
  const conversation=fixture.conversations[0],world=conversation.worldId
  const other=fixture.worlds.find(x=>x.id!==world).id
  const actor=fixture.instances.find(x=>x.worldId===world&&conversation.participantIds.includes(x.id)).id
  db.prepare('UPDATE worlds SET autonomy_enabled=1,time_zone=? WHERE id=?').run('Asia/Shanghai',world)
  const row=db.prepare(activityTimingWorld).get(world)
  assert.deepEqual({...row},{id:world,time_zone:'Asia/Shanghai',autonomy_enabled:1,archived:0})
  const local=kanataLocalTime(Date.parse('2026-12-20T16:00:00Z'),row.time_zone);assert.equal(local.day,1);assert.equal(local.minute,0)
  db.prepare('UPDATE character_instances SET energy=0.25,autonomy_enabled=1 WHERE world_id=? AND id=?').run(world,actor)
  const busy=(w,day,min)=>db.prepare(busyActor).get(w,actor,day,min,min)?.busy===1
  assert(busy(world,1,0));assert(!busy(other,1,0))
  db.prepare('UPDATE character_instances SET energy=0.26 WHERE world_id=? AND id=?').run(world,actor)
  db.prepare("INSERT INTO virtual_schedules(world_id,id,instance_id,start_minute,end_minute,location,activity,resting,revision,extensions_json) VALUES(?,?,?,60,120,'fixture','fixture',0,1,'{}')").run(world,'timing-busy-schedule',actor)
  db.prepare('INSERT INTO virtual_schedule_days(world_id,schedule_id,day) VALUES(?,?,1)').run(world,'timing-busy-schedule')
  assert(!busy(world,1,59));assert(busy(world,1,60));assert(busy(world,1,119));assert(!busy(world,1,120));assert(!busy(world,2,60))
  db.prepare('UPDATE character_instances SET autonomy_enabled=0 WHERE world_id=? AND id=?').run(world,actor)
  assert(!busy(world,1,60))
})

// Explicit reply-now claims the waiting source while keeping the prior task
// cancelled. A rollback between claim and cancel must never publish half a
// claim. Same-due re-scheduling changes the attempt, never revives old proof.
test('native explicit reply-now claim/cancel and actual M5 reply keep one source and cancelled prior task',async t=>{
  const {db,operation,fixture}=await setup(t)
  let seq=0
  const tools={id:()=>`immediate-proof-${++seq}`,clock:()=>91000}
  const conversation=fixture.conversations[0],scope={worldId:conversation.worldId,conversationId:conversation.id}
  const identity=fixture.identities.find(row=>row.worldId===scope.worldId)
  const speaker=fixture.instances.find(row=>row.worldId===scope.worldId&&conversation.participantIds.includes(row.id))
  const source={...scope,id:'immediate-proof-source',role:'user',senderType:'user',senderId:identity.id,senderNameSnapshot:identity.displayName,
    content:'立即回复原消息',createdAt:90000,revision:1,status:'complete',turnId:'immediate-proof-turn',batchId:'immediate-proof-turn'}
  const messages=createKanataMessageRepository(operation,tools),deferred=createKanataDeferredReplyRepository(operation)
  await messages.insert(source)
  const task={id:'immediate-proof-task',sourceId:source.id,sourceRevision:1,notBefore:120000,expiresAt:250000,activityDelay:true}
  await deferred.schedule(scope,task,false)
  const args=[scope.worldId,scope.conversationId,task.id],now=91000
  const state=()=>({...db.prepare('SELECT state,attempt,lease_until,not_before FROM background_tasks WHERE world_id=? AND conversation_id=? AND id=?').get(...args)})
  assert.deepEqual(state(),{state:'pending',attempt:0,lease_until:0,not_before:120000})
  async function claim(fault=false){
    return operation.transaction(async tx=>{
      const before=state()
      if(before.state!=='pending')throw Error('CLAIM_REFUSED')
      assert(now<before.not_before)
      assert.equal((await tx.execute(deferredReplyWrites.claim,[now+120000,...args])).affectedRows,1)
      assert.deepEqual(state(),{...before,state:'running',attempt:before.attempt+1,lease_until:now+120000})
      if(fault)throw Error('INJECTED_CANCEL_FAILURE')
      assert.equal((await tx.execute(deferredReplyWrites.finish,['cancelled','',...args])).affectedRows,1)
      assert.deepEqual(state(),{...before,state:'cancelled',attempt:before.attempt+1,lease_until:0})
      return before.attempt+1
    })
  }
  await assert.rejects(claim(true),/INJECTED_CANCEL_FAILURE/)
  assert.deepEqual(state(),{state:'pending',attempt:0,lease_until:0,not_before:120000})
  const old=await claim();assert.equal(old,1)
  await assert.rejects(claim(),/CLAIM_REFUSED/)
  await deferred.schedule(scope,task,true) // exact same due, still a new attempt
  const current=await claim();assert.equal(current,2)
  assert.notEqual(state().attempt,old)
  const domains=createKanataSqliteDomains(operation,tools)
  const input={scope,source,conversationRevision:conversation.revision,instanceId:speaker.id,messages,domains,lifeReaders:{},assertOwner(){}}
  const prepared=await readKanataSqliteReplyContext(input)
  const saved=await operation.transaction(async tx=>{
    assert.deepEqual(state(),{state:'cancelled',attempt:current,lease_until:0,not_before:120000})
    const pinned={transaction:async fn=>fn(tx)}
    const pinnedMessages=createKanataMessageRepository(pinned,tools),pinnedDomains=createKanataSqliteDomains(pinned,tools)
    const readCurrent=()=>readKanataSqliteReplyContext({...input,messages:pinnedMessages,domains:pinnedDomains})
    return commitKanataSqlitePreparedReply({scope,source,conversationRevision:conversation.revision,instanceId:speaker.id,
      expectedFingerprint:prepared.fingerprint,readCurrent,messages:pinnedMessages,responseContent:'立即离线回复',bubbleLimit:1,...tools,assertOwner(){}})
  })
  assert.deepEqual(state(),{state:'cancelled',attempt:2,lease_until:0,not_before:120000})
  assert.equal(db.prepare("SELECT count(*) AS n FROM messages WHERE world_id=? AND conversation_id=? AND id=? AND role='user'").get(scope.worldId,scope.conversationId,source.id).n,1)
  const reply=db.prepare('SELECT id,reply_to_message_id,reply_to_revision,turn_id FROM messages WHERE world_id=? AND conversation_id=? AND reply_to_message_id=?').all(scope.worldId,scope.conversationId,source.id)
  assert.deepEqual(reply.map(r=>({...r})),[{id:saved.messageIds[0],reply_to_message_id:source.id,reply_to_revision:1,turn_id:source.turnId}])
  await assert.rejects(claim(),/CLAIM_REFUSED/)
})

for(const mode of ['success','expiry-after-pending','revision-after-pending','terminal-write-failure','group-success','group-last-terminal-failure']){
  test('P7 actual deferred foreground lease '+mode+' uses one stored source and exact transport admission',async t=>{
    const {operation,fixture,db,failOn}=await setup(t)
    const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
    let sequence=0,requests=0,now=90000
    const tools={id:()=>`owned-deferred-${++sequence}`,clock:()=>now}
    const conversation=mode.startsWith('group-')?fixture.conversations.find(row=>row.type==='group'):fixture.conversations[0],scope={worldId:conversation.worldId,conversationId:conversation.id}
    const identity=fixture.identities.find(row=>row.worldId===scope.worldId)
    const messages=createKanataMessageRepository(operation,tools),deferred=createKanataDeferredReplyRepository(operation),
      conversations=createKanataConversationRepository(operation),domains=createKanataSqliteDomains(operation,tools)
    const source={...scope,id:'owned-deferred-source',role:'user',senderType:'user',senderId:identity.id,senderNameSnapshot:identity.displayName,
      content:mode.startsWith('group-')?conversation.participantIds.slice(1,3).map(id=>'@'+resolveKanataCharacter(fixture,id).name).join(' ')+' 等待回复':'等待回复',createdAt:90000,revision:1,status:'complete',turnId:'owned-deferred-turn',batchId:'owned-deferred-turn'}
    await messages.insert(source)
    const task={id:'owned-deferred-task',sourceId:source.id,sourceRevision:1,notBefore:91000,expiresAt:500000,activityDelay:false}
    await deferred.schedule(scope,task,false)
    const generation=shallowRef(0)
    let tail=Promise.resolve()
    const run=(request,action)=>{
      const result=tail.then(async()=>{request.assertOwner?.();const value=await action();request.assertOwner?.();return value})
      tail=result.catch(()=>{});return result
    }
    const candidate={generation,isAvailable:()=>true,release:async()=>{generation.value++},
      withRepositories:(request,work)=>run(request,()=>work(messages,conversations,deferred,domains)),
      withRepositoryTransaction:(request,work)=>run(request,()=>operation.transaction(tx=>{
        const unit={transaction:fn=>fn(tx)}
        return work(createKanataMessageRepository(unit,tools),createKanataConversationRepository(unit),
          createKanataDeferredReplyRepository(unit),createKanataSqliteDomains(unit,tools))
      })),
      withDomains:(request,work)=>run(request,()=>work(domains))}
    const record=domains.usage.record
    domains.usage.record=async receipt=>{
      await record(receipt)
      if(receipt.status==='pending'){
        if(mode==='expiry-after-pending')now+=120001
        if(mode==='revision-after-pending')await messages.revise(scope,source.id,1,{content:'改写后旧结果不得提交',deleted:false})
      }
    }
    const complete=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid/v1/chat/completions',model:'fixture',apiKey:'synthetic'}),async()=>{
      requests++
      if(mode==='terminal-write-failure'||(mode==='group-last-terminal-failure'&&requests===2))failOn('UPDATE background_tasks SET state=?,lease_until=0,error_code=?')
      return new Response(JSON.stringify({choices:[{message:{content:'合成延期回复'},finish_reason:'stop'}],usage:{prompt_tokens:10,completion_tokens:2}}),{headers:{'content-type':'application/json'}})
    })
    const runtime=createKanataSqliteChatRuntime({candidate,auth:{isLocked:false,sessionRevision:1},...tools,completion:complete})
    try{
      runtime.activate(scope,{poll:false});now=91000
      if(mode==='success'||mode==='group-success')await runtime.runDue()
      else await assert.rejects(runtime.runDue(),/KANATA_DEFERRED_LEASE_EXPIRED|KANATA_DEFERRED_LEASE_CHANGED|STALE_TURN|INJECTED_WRITE_FAILURE/)
      const status=db.prepare('SELECT state FROM background_tasks WHERE id=?').get(task.id).state
      const replies=db.prepare("SELECT count(*) AS n FROM messages WHERE reply_to_message_id=? AND role='assistant'").get(source.id).n
      const receipts=db.prepare('SELECT status FROM usage_events WHERE turn_id=?').all(source.turnId)
      assert.equal(requests,mode.startsWith('group-')?2:mode==='success'||mode==='terminal-write-failure'?1:0)
      assert.equal(replies,mode==='group-success'?2:mode==='success'||mode==='group-last-terminal-failure'?1:0)
      assert.deepEqual(receipts.map(row=>row.status),mode.startsWith('group-')?['succeeded','succeeded']:[mode==='success'||mode==='terminal-write-failure'?'succeeded':'failed'])
      if(mode==='success'||mode==='group-success')assert.equal(status,'succeeded')
      else if(mode==='revision-after-pending')assert.equal(status,'cancelled')
      else{
        assert.equal(status,'running') // refusal leaves original lease; no uncertain replay
        if(mode==='terminal-write-failure'||mode==='group-last-terminal-failure'){failOn('');now+=120001}
        await runtime.runDue()
        assert.equal(db.prepare('SELECT state FROM background_tasks WHERE id=?').get(task.id).state,'failed')
      }
      assert.equal(db.prepare("SELECT count(*) AS n FROM messages WHERE id=?").get(source.id).n,1)
    }finally{await runtime.dispose()}
  })
}

test('P7 actual foreground due consumer completes bounded offscreen conversations across two worlds without selecting them',async t=>{
  const {operation,fixture,db,reads}=await setup(t)
  const {createKanataSqliteDeferredConsumer}=await import('../src/application/kanataSqliteDeferredConsumer.js')
  let seq=0,now=90000,calls=0
  const tools={clock:()=>now,id:()=>`offscreen-${++seq}`}
  const scopes=[fixture.conversations[1],fixture.conversations[2],fixture.conversations.find(c=>c.worldId!==fixture.conversations[0].worldId&&c.type==='private')]
    .map(c=>({worldId:c.worldId,conversationId:c.id}))
  const active={worldId:fixture.conversations[0].worldId,conversationId:fixture.conversations[0].id}
  const messages=createKanataMessageRepository(operation,tools),deferred=createKanataDeferredReplyRepository(operation),
    conversations=createKanataConversationRepository(operation),domains=createKanataSqliteDomains(operation,tools)
  for(const [i,scope] of scopes.entries()){
    const identity=fixture.identities.find(row=>row.worldId===scope.worldId)
    const source={...scope,id:'offscreen-source-'+i,role:'user',senderType:'user',senderId:identity.id,
      senderNameSnapshot:identity.displayName,content:'合成世界专属-'+i,createdAt:now,revision:1,status:'complete',turnId:'offscreen-turn-'+i,batchId:'offscreen-turn-'+i}
    await messages.insert(source)
    await deferred.schedule(scope,{id:'offscreen-task-'+i,sourceId:source.id,sourceRevision:1,notBefore:91000,expiresAt:500000,activityDelay:false},false)
  }
  const generation=shallowRef(0)
  const run=async(request,action)=>{request.assertOwner?.();const value=await action();request.assertOwner?.();return value}
  const candidate={generation,isAvailable:()=>true,release:async()=>{generation.value++},
    withRepositories:(request,work)=>run(request,()=>work(messages,conversations,deferred,domains)),
    withRepositoryTransaction:(request,work)=>run(request,()=>operation.transaction(tx=>{
      const unit={transaction:f=>f(tx)}
      return work(createKanataMessageRepository(unit,tools),createKanataConversationRepository(unit),
        createKanataDeferredReplyRepository(unit),createKanataSqliteDomains(unit,tools))
    })),
    withDomains:(request,work)=>run(request,()=>work(domains))}
  const chat=createKanataSqliteChatRuntime({candidate,auth:{isLocked:false,sessionRevision:1},...tools,
    completion:async opts=>{calls++;await opts.beforeTransport();const targets=opts.messages.map(m=>m.content).join(' ').match(/合成世界专属-[0-2]/g)||[]
      assert.equal(new Set(targets).size,1);return {content:'仅回复当前专属世界'}}})
  const activity=createKanataSqliteDeferredConsumer({candidate,chat,assertCurrent:()=>{},clock:()=>now})
  try{
    chat.activate(active,{poll:false});now=91000
    const p1=await deferred.dueScopesPage(now)
    assert.equal(p1.entries.length,2);assert.ok(p1.cursor)
    const p2=await deferred.dueScopesPage(now,p1.cursor)
    assert.equal(p2.entries.length,1);assert.equal(p2.cursor,null)
    await activity.run();assert.equal(calls,2)
    assert.deepEqual(chat.owner(active.conversationId).scope,active);assert.equal(chat.pendingReply.value,null)
    await activity.run();assert.equal(calls,3)
    await activity.run();assert.equal(calls,3)
    assert.equal(db.prepare("SELECT count(*) AS n FROM background_tasks WHERE id LIKE 'offscreen-task-%' AND state='succeeded'").get().n,3)
    const replies=db.prepare("SELECT world_id,conversation_id,reply_to_message_id,content FROM messages WHERE content='仅回复当前专属世界'").all()
    assert.equal(replies.length,3)
    for(const [i,scope] of scopes.entries())assert(replies.some(r=>r.world_id===scope.worldId&&r.conversation_id===scope.conversationId&&r.reply_to_message_id==='offscreen-source-'+i))
    assert(reads.filter(r=>r.sql.includes('GROUP BY t.world_id,t.conversation_id')).every(r=>r.rows<=3))
  }finally{activity.dispose();await chat.dispose()}
})

test('P7 actual offscreen delayed worker aborts when foreground owner releases and never saves a late reply',async t=>{
  const {operation,db,fixture}=await setup(t)
  const {createKanataSqliteDeferredConsumer}=await import('../src/application/kanataSqliteDeferredConsumer.js')
  let seq=0,now=90000,calls=0,arrive,finish,signal
  const tools={clock:()=>now,id:()=>`offscreen-abort-${++seq}`}
  const conversation=fixture.conversations[1],scope={worldId:conversation.worldId,conversationId:conversation.id}
  const identity=fixture.identities.find(row=>row.worldId===scope.worldId)
  const messages=createKanataMessageRepository(operation,tools),deferred=createKanataDeferredReplyRepository(operation),
    conversations=createKanataConversationRepository(operation),domains=createKanataSqliteDomains(operation,tools)
  const source={...scope,id:'offscreen-abort-source',role:'user',senderType:'user',senderId:identity.id,senderNameSnapshot:identity.displayName,
    content:'合成等待',createdAt:now,revision:1,status:'complete',turnId:'offscreen-abort-turn',batchId:'offscreen-abort-turn'}
  await messages.insert(source)
  await deferred.schedule(scope,{id:'offscreen-abort-task',sourceId:source.id,sourceRevision:1,notBefore:91000,expiresAt:500000,activityDelay:false},false)
  const generation=shallowRef(0),run=async(request,work)=>{request.assertOwner();const value=await work();request.assertOwner();return value}
  const candidate={generation,isAvailable:()=>true,release:async()=>{generation.value++},
    withRepositories:(request,work)=>run(request,()=>work(messages,conversations,deferred,domains)),
    withRepositoryTransaction:(request,work)=>run(request,()=>operation.transaction(tx=>{
      const unit={transaction:f=>f(tx)}
      return work(createKanataMessageRepository(unit,tools),createKanataConversationRepository(unit),createKanataDeferredReplyRepository(unit),createKanataSqliteDomains(unit,tools))
    })),
    withDomains:(request,work)=>run(request,()=>work(domains))}
  const began=new Promise(resolve=>{arrive=resolve})
  const chat=createKanataSqliteChatRuntime({candidate,auth:{isLocked:false,sessionRevision:1},...tools,
    completion:async opts=>{calls++;await opts.beforeTransport();signal=opts.signal;arrive();return new Promise(resolve=>{finish=resolve})}})
  const activity=createKanataSqliteDeferredConsumer({candidate,chat,assertCurrent:()=>{},clock:()=>now})
  try{
    now=91000
    const processing=activity.run()
    await Promise.race([began,new Promise((_,reject)=>setTimeout(()=>reject(Error('offscreen provider not reached')),1000))])
    activity.dispose();assert.equal(signal.aborted,true)
    finish({content:'迟到结果绝不提交'})
    await assert.rejects(processing,/KANATA_ACTIVITY_SESSION_RELEASED|KANATA_SQLITE_SESSION_CHANGED/)
    assert.equal(calls,1)
    assert.equal(db.prepare("SELECT count(*) AS n FROM messages WHERE reply_to_message_id=? AND role='assistant'").get(source.id).n,0)
    assert.equal(db.prepare("SELECT state FROM background_tasks WHERE id='offscreen-abort-task'").get().state,'running')
    await activity.run();assert.equal(calls,1)
  }finally{activity.dispose();await chat.dispose()}
})

for(const mode of ['enabled','disabled','invalid-summary','both','memory-invalid']){
  test('P7 actual chat triggers automatic SQLite summary only after durable reply '+mode,async t=>{
    const {operation,db,fixture}=await setup(t)
    const {executeKanataP7SqliteSummary}=await import('../src/application/kanataP7SqliteSummaryPlan.js')
    const {executeKanataP7SqliteMemory}=await import('../src/application/kanataP7SqliteMemoryPlan.js')
    const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
    const worldId=fixture.worlds[0].id,identity=fixture.identities.find(x=>x.worldId===worldId),instanceId=fixture.instances.find(x=>x.worldId===worldId).id
    const scope={worldId,conversationId:'actual-auto-summary-chat'}
    let seq=0,now=90000,chatCalls=0,summaryCalls=0,memoryCalls=0,plans=0,memoryPlans=0,providerMode=''
    const tools={id:()=>`auto-summary-${++seq}`,clock:()=>now}
    const messages=createKanataMessageRepository(operation,tools),conversations=createKanataConversationRepository(operation),
      deferred=createKanataDeferredReplyRepository(operation),domains=createKanataSqliteDomains(operation,tools)
    await domains.conversations.create({...scope,id:scope.conversationId,type:'private',title:'合成自动摘要',participantIds:[identity.id,instanceId],mode:'inherit',revision:1,lastReadAt:0})
    const previous=await domains.memories.policy(worldId)
    await domains.memories.savePolicy(worldId,previous?.revision??null,{strategy:'standard',enabled:mode!=='disabled',
      recentMessages:12,summarizeAfter:24,extractAfter:8,contextBudget:24000},'auto-summary-explicit-policy')
    for(let n=0;n<24;n++)await messages.insert({...scope,id:'auto-summary-original-'+n,role:'user',senderType:'user',senderId:identity.id,
      senderNameSnapshot:identity.displayName,content:'保留的原始内容 '+n,createdAt:now-1000+n,revision:1,status:'complete',turnId:'auto-original-'+n,batchId:'auto-original-'+n})
    const generation=shallowRef(0)
    const run=async(request,action)=>{request.assertOwner?.();const value=await action();request.assertOwner?.();return value}
    const candidate={generation,isAvailable:()=>true,release:async()=>{generation.value++},
      withRepositories:(request,work)=>run(request,()=>work(messages,conversations,deferred,domains)),
      withDomains:(request,work)=>run(request,()=>work(domains)),
      organizeSummary:request=>{plans++;return executeKanataP7SqliteSummary({...request,operation,tools})},
      ...(['both','memory-invalid','disabled'].includes(mode)?{organizeMemory:request=>{memoryPlans++;return executeKanataP7SqliteMemory({...request,operation,tools})}}:{})}
    const detailed=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid/v1/chat/completions',model:'fixture',apiKey:'synthetic'}),async()=>{
      assert.equal(db.isTransaction,false)
      let response
      if(providerMode==='summary'){
        summaryCalls++
        assert.equal(db.prepare("SELECT count(*) AS n FROM messages WHERE content='合成聊天完成'").get().n,1)
        response=mode==='invalid-summary'?'不是合法摘要JSON':'{"summary":"实际自动生成摘要"}'
      }else if(providerMode==='memory'){memoryCalls++;assert.equal(db.prepare("SELECT count(*) AS n FROM messages WHERE content='合成聊天完成'").get().n,1)
        response=mode==='memory-invalid'?'非法记忆JSON':'{"memories":[{"key":"自动事实","content":"实际候选记忆","confidence":"statement"}]}'
      }else{chatCalls++;response='合成聊天完成'}
      return new Response(JSON.stringify({choices:[{message:{content:response},finish_reason:'stop'}],usage:{prompt_tokens:10,completion_tokens:2}}),{headers:{'content-type':'application/json'}})
    })
    const runtime=createKanataSqliteChatRuntime({candidate,auth:{isLocked:false,sessionRevision:1},...tools,
      completion:options=>{providerMode=options.maxTokens===2048?(options.messages[0].content.includes('候选记忆内容')?'memory':'summary'):'chat';return detailed(options)}})
    try{
      runtime.activate(scope,{poll:false})
      const sent=await runtime.send(scope.conversationId,{text:'用户新消息',timing:'immediate',stream:false})
      assert(sent.messageId);assert.equal(chatCalls,1);assert.equal(plans,1)
      assert.equal(summaryCalls,mode==='disabled'?0:1)
      assert.equal(memoryCalls,['both','memory-invalid'].includes(mode)?1:0);assert.equal(memoryPlans,['both','memory-invalid','disabled'].includes(mode)?1:0)
      assert.equal(db.prepare("SELECT count(*) AS n FROM messages WHERE world_id=? AND conversation_id=?").get(worldId,scope.conversationId).n,26)
      assert.equal(db.prepare("SELECT count(*) AS n FROM messages WHERE id LIKE 'auto-summary-original-%'").get().n,24)
      assert.equal(db.prepare("SELECT count(*) AS n FROM memories WHERE content='实际自动生成摘要' AND status='active'").get().n,['enabled','both','memory-invalid'].includes(mode)?1:0)
      assert.equal(db.prepare("SELECT count(*) AS n FROM memories WHERE content='实际候选记忆' AND status='candidate'").get().n,mode==='both'?1:0)
      if(mode==='memory-invalid')assert.equal(db.prepare("SELECT state FROM background_tasks WHERE world_id=? AND conversation_id=? AND kind='memory'").get(worldId,scope.conversationId).state,'failed')
      if(mode==='invalid-summary')assert.equal(db.prepare("SELECT state FROM background_tasks WHERE world_id=? AND conversation_id=? AND kind='summary'").get(worldId,scope.conversationId).state,'failed')
    }finally{await runtime.dispose()}
  })
}

test('signed native due scopes SQL pins exact shared bounded owner query',async()=>{
  const {deferredReplyQueries}=await import('../src/features/chat/storage/sqlite/kanataDeferredReplySql.js')
  const java=readFileSync(new URL('../android/app/src/main/java/com/yubin/formyself/KanataP7NativeDueScopeRead.java',import.meta.url),'utf8')
  const digest=createHash('sha256').update(deferredReplyQueries.dueScopes).digest('hex')
  assert(java.includes('DUE_SCOPE_CATALOG="'+digest+'"'))
  assert.match(deferredReplyQueries.dueScopes,/JOIN dataset_metadata/)
  assert.match(deferredReplyQueries.dueScopes,/GROUP BY t.world_id,t.conversation_id ORDER BY t.world_id,t.conversation_id LIMIT 3$/)
  assert(!deferredReplyQueries.dueScopes.includes('content'))
})
