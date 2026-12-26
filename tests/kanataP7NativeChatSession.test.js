import test from 'node:test'
import assert from 'node:assert/strict'
import { createKanataP7NativeChatSession } from '../src/application/kanataP7NativeChatSession.js'

const read = { type: 'readConversation', worldId: 'world-1', conversationId: 'shared-conversation' }
const send = { type: 'sendMessage', worldId: 'world-1', conversationId: 'shared-conversation', text: 'synthetic' }
const live = (revision = 1) => ({ state: 'READY', lease: `fixture-${revision}`, revision })
const ok = data => ({ state: 'OK', data })
const preview = ({ worldId, conversationId }, text) => ok({
  worldId, conversationId, messages: [{ id: 'message', role: 'user', text: String(text) }],
})
function deferred() {
  let resolve
  const promise = new Promise(done => { resolve = done })
  return { promise, resolve }
}

test('initial lifecycle, exact chat-only receipt and restricted commands', async () => {
  const seen = []
  const adapter = createKanataP7NativeChatSession({
    async adopt(...args) { seen.push(args); return live() },
    async execute(scope) { seen.push(scope); return preview(scope.command, 'fixture') },
  })
  assert.equal(await adapter.adopt('chat'), false)
  adapter.resume()
  assert.equal(await adapter.adopt('passwords'), false)
  await assert.rejects(adapter.execute('chat', read), /UNAVAILABLE/)
  assert.equal(await adapter.adopt('chat'), true)
  assert.deepEqual(await adapter.execute('chat', read), preview(read, 'fixture').data)
  for (const [moduleId, cmd] of [['vault', read], ['chat', { ...read, lease: 'forged' }],
    ['chat', { type: 'readConversation', conversationId: 'shared-conversation' }],
    ['chat', { ...read, worldId: '' }], ['chat', { ...read, password: 'synthetic' }], ['chat', { type: 'query', conversationId: 'w' }]]) {
    await assert.rejects(adapter.execute(moduleId, cmd), /UNAVAILABLE/)
  }
  assert.deepEqual(seen, [[], { session: live(), command: read }])
})

test('missing, malformed and blocked adoption replies never allow work', async () => {
  for (const result of [undefined, { state: 'LOCKED' }, { ...live(), revision: -1 }, { ...live(), kek: 'synthetic' }]) {
    const adapter = createKanataP7NativeChatSession({
      async adopt() { return result },
      async execute() { assert.fail('must not dispatch') },
    })
    adapter.resume()
    assert.equal(await adapter.adopt('chat'), false)
    await assert.rejects(adapter.execute('chat', read), /UNAVAILABLE/)
  }
})

test('stale/expired/paused native receipt: refuse, never reopen or retry an unconfirmed write', async () => {
  for (const state of ['EXPIRED', 'STALE', 'PAUSED']) {
    let adopts = 0, executions = 0
    const adapter = createKanataP7NativeChatSession({
      async adopt() { adopts++; return live() },
      async execute() { executions++; return { state } },
    })
    adapter.resume()
    assert.equal(await adapter.adopt('chat'), true)
    await assert.rejects(adapter.execute('chat', send), /SEND_UNCONFIRMED/)
    await assert.rejects(adapter.execute('chat', read), /UNAVAILABLE/)
    assert.deepEqual([adopts, executions], [1, 1])
  }
})

test('late adoption across suspend/resume and competing adoption cannot resurrect old scope', async () => {
  const older = deferred(), newer = deferred()
  const pending = [older.promise, newer.promise]
  const adapter = createKanataP7NativeChatSession({
    adopt: () => pending.shift(),
    async execute({ session, command }) { return preview(command, session.revision) },
  })
  adapter.resume()
  const stale = adapter.adopt('chat')
  await Promise.resolve() // Dispatch the older prompt before revoking its lifecycle.
  adapter.suspend()
  adapter.resume()
  const recent = adapter.adopt('chat')
  newer.resolve(live(2))
  assert.equal(await recent, true)
  older.resolve(live(1))
  assert.equal(await stale, false)
  assert.equal((await adapter.execute('chat', read)).messages[0].text, '2')
})

test('in-flight write and read crossing lifecycle are withheld without trashing fresh receipt', async () => {
  const lateRead = deferred(), lateWrite = deferred()
  let revision = 0
  const adapter = createKanataP7NativeChatSession({
    async adopt() { return live(++revision) },
    async execute({ session, command }) {
      return session.revision === 1
        ? command.type === 'sendMessage' ? lateWrite.promise : lateRead.promise
        : preview(command, session.revision)
    },
  })
  adapter.resume()
  await adapter.adopt('chat')
  const readback = adapter.execute('chat', read)
  const submitted = adapter.execute('chat', send)
  adapter.suspend()
  adapter.resume()
  await adapter.adopt('chat')
  lateRead.resolve(ok('obsolete'))
  lateWrite.resolve(ok('might have committed'))
  await assert.rejects(readback, /UNAVAILABLE/)
  await assert.rejects(submitted, /SEND_UNCONFIRMED/)
  assert.equal((await adapter.execute('chat', read)).messages[0].text, '2')
  adapter.dispose()
  adapter.resume()
  assert.equal(await adapter.adopt('chat'), false)
  await assert.rejects(adapter.execute('chat', read), /UNAVAILABLE/)
})

test('identical conversation IDs across worlds retain distinct composite scope', async () => {
  const commands = []
  const adapter = createKanataP7NativeChatSession({
    async adopt() { return live() },
    async execute({ command }) { commands.push(command); return preview(command, command.worldId) },
  })
  adapter.resume()
  assert.equal(await adapter.adopt('chat'), true)
  assert.equal((await adapter.execute('chat', read)).worldId, 'world-1')
  assert.equal((await adapter.execute('chat', { ...read, worldId: 'world-2' })).worldId, 'world-2')
  assert.deepEqual(commands, [read, { ...read, worldId: 'world-2' }])
})

test('wrong-world, oversized or extra-field native replies are refused before reaching the view', async () => {
  for (const reply of [preview({ ...read, worldId: 'world-2' }, 'foreign'), preview(read, 'x'.repeat(4097)),
    ok({ ...preview(read, 'fixture').data, verifier: 'not a chat field' }),
    ok({ ...preview(read, 'fixture').data, messages: [{ id: '1', role: 'user', text: 'fixture', extras: true }] })]) {
    const adapter = createKanataP7NativeChatSession({ async adopt() { return live() }, async execute() { return reply } })
    adapter.resume()
    await adapter.adopt('chat')
    await assert.rejects(adapter.execute('chat', read), /UNAVAILABLE/)
    await assert.rejects(adapter.execute('chat', read), /UNAVAILABLE/)
  }
})

test('send accepts only a same-scope acknowledgement with a bounded message ID', async () => {
  const data = { worldId: send.worldId, conversationId: send.conversationId, messageId: 'created-1' }
  let seen = 0
  const adapter = createKanataP7NativeChatSession({
    async adopt() { return live() },
    async execute() { seen++; return ok(seen === 1 ? data : { ...data, conversationId: 'other' }) },
  })
  adapter.resume()
  await adapter.adopt('chat')
  assert.deepEqual(await adapter.execute('chat', send), data)
  await assert.rejects(adapter.execute('chat', send), /SEND_UNCONFIRMED/)
  await assert.rejects(adapter.execute('chat', send), /UNAVAILABLE/)
  assert.equal(seen, 2)
})

test('ordinary composition can share one in-flight native prompt without reusing it across lifecycle', async () => {
  let calls = 0
  const prompt = deferred()
  const adapter = createKanataP7NativeChatSession({
    adopt() { calls++; return prompt.promise },
    async execute({ command }) { return preview(command, 'native') },
  })
  adapter.resume()
  const first = adapter.adopt('chat')
  const second = adapter.adopt('chat')
  await Promise.resolve()
  assert.equal(calls, 1)
  prompt.resolve(live())
  assert.deepEqual(await Promise.all([first, second]), [true, true])
  assert.equal((await adapter.execute('chat', read)).messages[0].text, 'native')
})

test('accepts exact receipt field names independently of key order and ordinary prototypes', async () => {
  const receipt = Object.assign(Object.create(null), { revision: 3, state: 'READY', lease: 'fixture-3' })
  const adapter = createKanataP7NativeChatSession({
    async adopt() { return receipt },
    async execute({ session, command }) {
      assert.deepEqual(session, live(3))
      return preview(command, 'fixture')
    },
  })
  adapter.resume()
  assert.equal(await adapter.adopt('chat'), true)
  assert.deepEqual(await adapter.execute('chat', read), preview(read, 'fixture').data)
})

test('treats comma-separated receipt or request fields as one unknown field', async () => {
  const commands = []
  const receiptDefaults = { lease: 'fixture-default', revision: 1 }
  const malformedReceipt = Object.assign(Object.create(receiptDefaults), {
    'lease,revision': 'invalid field', state: 'READY',
  })
  const adapter = createKanataP7NativeChatSession({
    async adopt() { return malformedReceipt },
    async execute({ command }) { commands.push(command); return preview(command, 'fixture') },
  })
  adapter.resume()
  assert.equal(await adapter.adopt('chat'), false)
  await assert.rejects(adapter.execute('chat', read), /UNAVAILABLE/)
  assert.deepEqual(commands, [])

  const active = createKanataP7NativeChatSession({
    async adopt() { return live() },
    async execute({ command }) { commands.push(command); return preview(command, 'fixture') },
  })
  active.resume()
  assert.equal(await active.adopt('chat'), true)
  await assert.rejects(active.execute('chat', { 'conversationId,type': 'unknown', worldId: 'world-1' }), /UNAVAILABLE/)
  assert.deepEqual(commands, [])
})


test('native directory pages retain exact scope and cursor; forged and ambiguous pages refuse', async () => {
  const rows = Array.from({ length: 50 }, (_, i) => ({ id: 'world-' + i, title: 'World ' + i }))
  const seen = []
  const adapter = createKanataP7NativeChatSession({
    async adopt() { return live() },
    async execute({ command }) {
      seen.push(command)
      if (command.type === 'listWorlds') return ok(command.cursor ? { entries: [] } : { entries: rows, cursor: rows[49].id })
      return ok({ worldId: command.worldId, entries: [{ id: 'conversation', title: 'Title' }] })
    },
  })
  adapter.resume()
  assert.equal(await adapter.adopt('chat'), true)
  assert.equal((await adapter.execute('chat', { type: 'listWorlds' })).cursor, rows[49].id)
  assert.deepEqual(await adapter.execute('chat', { type: 'listWorlds', cursor: rows[49].id }), { entries: [] })
  assert.deepEqual(await adapter.execute('chat', { type: 'listConversations', worldId: 'world-1' }),
    { worldId: 'world-1', entries: [{ id: 'conversation', title: 'Title' }] })
  await assert.rejects(adapter.execute('chat', { type: 'listWorlds', worldId: 'bad' }), /UNAVAILABLE/)
  assert.equal(seen.length, 3)
  for (const reply of [
    { worldId: 'forged', entries: [] },
    { worldId: 'world-1', entries: [{ id: 'c', title: 'T' }, { id: 'c', title: 'D' }] },
    { worldId: 'world-1', entries: [{ id: 'c', title: 'T', rules: 'hidden' }] },
    { worldId: 'world-1', entries: [{ id: 'c', title: 'T' }], cursor: 'c' },
  ]) {
    const candidate = createKanataP7NativeChatSession({ async adopt() { return live() }, async execute() { return ok(reply) } })
    candidate.resume()
    await candidate.adopt('chat')
    await assert.rejects(candidate.execute('chat', { type: 'listConversations', worldId: 'world-1' }), /UNAVAILABLE/)
  }
})

const prepare = { type: 'prepareSyntheticReply', worldId: read.worldId, conversationId: read.conversationId, sourceId: 'source' }
const ticket = '12345678-1234-1234-1234-123456789abc'
const commit = { type: 'commitSyntheticReply', worldId: read.worldId, conversationId: read.conversationId, ticket }

test('synthetic reply ticket only accepts exact scoped preparation and commit DTO', async () => {
  const calls = []
  const adapter = createKanataP7NativeChatSession({
    async adopt() { return live() },
    async execute(input) {
      calls.push(input)
      return input.command.type === 'prepareSyntheticReply'
        ? ok({ worldId: prepare.worldId, conversationId: prepare.conversationId, sourceId: prepare.sourceId, ticket })
        : ok({ worldId: prepare.worldId, conversationId: prepare.conversationId, sourceId: prepare.sourceId, messageId: 'assistant' })
    },
  })
  adapter.resume()
  assert.equal(await adapter.adopt('chat'), true)
  await assert.rejects(adapter.execute('chat', { ...prepare, password: 'not-a-credential' }), /UNAVAILABLE/)
  await assert.rejects(adapter.execute('chat', { ...commit, text: 'forged response' }), /UNAVAILABLE/)
  await assert.rejects(adapter.execute('chat', { ...commit, ticket: 'forged' }), /UNAVAILABLE/)
  assert.deepEqual(await adapter.execute('chat', prepare), {
    worldId: prepare.worldId, conversationId: prepare.conversationId, sourceId: 'source', ticket,
  })
  assert.deepEqual(await adapter.execute('chat', commit), {
    worldId: prepare.worldId, conversationId: prepare.conversationId, sourceId: 'source', messageId: 'assistant',
  })
  assert.deepEqual(calls.map(call => call.command), [prepare, commit])
})

test('backgrounded synthetic reply commit remains unconfirmed and no implicit replay occurs', async () => {
  const pending = deferred()
  const calls = []
  const adapter = createKanataP7NativeChatSession({
    async adopt() { return live(1 + calls.length) },
    async execute(input) { calls.push(input); return pending.promise },
  })
  adapter.resume()
  await adapter.adopt('chat')
  const inFlight = adapter.execute('chat', commit)
  adapter.suspend()
  adapter.resume()
  pending.resolve(ok({ worldId: prepare.worldId, conversationId: prepare.conversationId, sourceId: 'source', messageId: 'assistant' }))
  await assert.rejects(inFlight, /SEND_UNCONFIRMED/)
  await assert.rejects(adapter.execute('chat', commit), /UNAVAILABLE/)
  assert.equal(calls.length, 1)
})

test('malformed reply preparation or unconfirmed commit revoke old receipt', async () => {
  for (const [command, result] of [
    [prepare, ok({ worldId: prepare.worldId, conversationId: prepare.conversationId, sourceId: 'other', ticket })],
    [commit, ok({ worldId: 'other', conversationId: prepare.conversationId, sourceId: 'source', messageId: 'assistant' })],
    [commit, ok({ worldId: prepare.worldId, conversationId: prepare.conversationId, sourceId: 'source', messageId: 'source' })],
  ]) {
    const adapter = createKanataP7NativeChatSession({ async adopt() { return live() }, async execute() { return result } })
    adapter.resume()
    await adapter.adopt('chat')
    await assert.rejects(adapter.execute('chat', command), command === commit ? /SEND_UNCONFIRMED/ : /UNAVAILABLE/)
    await assert.rejects(adapter.execute('chat', read), /UNAVAILABLE/)
  }
})

test('full reply handoff calls provider only after durable usage acknowledgement, then commits bounded response', async () => {
  const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
  const scope={worldId:read.worldId,conversationId:read.conversationId}
  const prompt=[{role:'system',content:'Synthetic native context'},{role:'user',content:'Synthetic source'}]
  const order=[]
  let attemptId
  const adapter=createKanataP7NativeChatSession({async adopt(){return live()},async execute({command}){
    order.push(command.type)
    if(command.type==='prepareFullReply')return ok({...scope,sourceId:'source',ticket,messages:prompt})
    if(command.type==='recordFullReplyAttempt'){
      const attempt=JSON.parse(command.attemptJson)
      if(attempt.status==='pending')attemptId=attempt.id
      else assert.equal(attempt.id,attemptId)
      return ok({...scope,attemptId:attempt.id,status:attempt.status})
    }
    if(command.type==='verifyFullReplyDispatch'){
      assert.equal(command.attemptId,attemptId);return ok({...scope,attemptId,status:'ready'})
    }
    assert.equal(command.responseContent,'Actual parsed fixture reply')
    return ok({...scope,sourceId:'source',messageId:'assistant'})
  }})
  adapter.resume()
  await adapter.adopt('chat')
  const prepared=await adapter.execute('chat',{type:'prepareFullReply',...scope,sourceId:'source'})
  await assert.rejects(adapter.execute('chat',{type:'prepareFullReply',...scope,sourceId:'source',sql:'forged'}),/UNAVAILABLE/)
  const completeChat=createDetailedCompletion(()=>({endpoint:'https://offline.invalid',apiKey:'synthetic-only',model:'offline'}),async()=>{
    order.push('provider')
    assert.deepEqual(order,['prepareFullReply','recordFullReplyAttempt','verifyFullReplyDispatch','provider'])
    return new Response(JSON.stringify({choices:[{message:{content:'Actual parsed fixture reply'},finish_reason:'stop'}],
      usage:{prompt_tokens:12,completion_tokens:4}}),{headers:{'content-type':'application/json'}})
  })
  const reply=await completeChat({messages:prepared.messages,beforeTransport:async()=>{
    assert.equal((await adapter.execute('chat',{type:'verifyFullReplyDispatch',...scope,ticket,attemptId})).status,'ready')
  },onAttempt:async attempt=>{
    const ack=await adapter.execute('chat',{type:'recordFullReplyAttempt',...scope,ticket,attemptJson:JSON.stringify(attempt)})
    assert.equal(ack.attemptId,attempt.id)
    assert.equal(ack.status,attempt.status)
  }})
  const saved=await adapter.execute('chat',{type:'commitFullReply',...scope,ticket,responseContent:reply.content})
  assert.equal(saved.messageId,'assistant')
  assert.deepEqual(order,['prepareFullReply','recordFullReplyAttempt','verifyFullReplyDispatch','provider','recordFullReplyAttempt','commitFullReply'])
})

test('refuses malformed native full prompt and revoked full reply commit without replay',async()=>{
  const scope={worldId:read.worldId,conversationId:read.conversationId}
  for(const messages of [[{role:'system',content:'x'},{role:'tool',content:'bad'}],
      [{role:'system',content:'x'.repeat(128000)},{role:'user',content:'too long'}],
      [{role:'system',content:'x',sql:'bad'},{role:'user',content:'y'}]]){
    const a=createKanataP7NativeChatSession({async adopt(){return live()},async execute(){return ok({...scope,sourceId:'source',ticket,messages})}})
    a.resume();await a.adopt('chat')
    await assert.rejects(a.execute('chat',{type:'prepareFullReply',...scope,sourceId:'source'}),/UNAVAILABLE/)
    await assert.rejects(a.execute('chat',read),/UNAVAILABLE/)
  }
  const delayed=deferred();let calls=0
  const a=createKanataP7NativeChatSession({async adopt(){return live()},async execute(){calls++;return delayed.promise}})
  a.resume();await a.adopt('chat')
  const cmd={type:'commitFullReply',...scope,ticket,responseContent:'content'}
  const inFlight=a.execute('chat',cmd)
  a.suspend();a.resume()
  delayed.resolve(ok({...scope,sourceId:'source',messageId:'assistant'}))
  await assert.rejects(inFlight,/SEND_UNCONFIRMED/)
  await assert.rejects(a.execute('chat',cmd),/UNAVAILABLE/)
  assert.equal(calls,1)
})

test('directory rename sends exact CAS, permits independent inspect, never replays unconfirmed write', async () => {
  const seen=[]
  const adapter=createKanataP7NativeChatSession({
    async adopt(){return live()},
    async execute({command}){
      seen.push(command)
      if(command.type==='inspectWorldTitle')return ok({worldId:'world-1',title:'旧名称',revision:7})
      if(command.type==='renameWorld')return ok({worldId:'world-1',title:command.title,revision:8})
      if(command.type==='inspectConversationTitle')return ok({worldId:'world-1',conversationId:'room-1',title:'会话',revision:3})
      return ok({worldId:'other',conversationId:'room-1',title:command.title,revision:4})
    },
  })
  adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  assert.deepEqual(await adapter.execute('chat',{type:'inspectWorldTitle',worldId:'world-1'}),{worldId:'world-1',title:'旧名称',revision:7})
  const rename={type:'renameWorld',worldId:'world-1',expectedRevision:7,title:'新名称'}
  for(const bad of [{...rename,expectedRevision:'7'},{...rename,expectedRevision:7.5},{...rename,title:' 空格'},
    {...rename,title:'\u0000'}, {...rename,conversationId:'unexpected'}, {...rename,sql:'not allowed'}]){
    await assert.rejects(adapter.execute('chat',bad),/UNAVAILABLE/)
  }
  assert.deepEqual(await adapter.execute('chat',rename),{worldId:'world-1',title:'新名称',revision:8})
  assert.deepEqual(await adapter.execute('chat',{type:'inspectConversationTitle',worldId:'world-1',conversationId:'room-1'}),
    {worldId:'world-1',conversationId:'room-1',title:'会话',revision:3})
  const uncertain={type:'renameConversation',worldId:'world-1',conversationId:'room-1',expectedRevision:3,title:'新会话'}
  await assert.rejects(adapter.execute('chat',uncertain),/SEND_UNCONFIRMED/)
  await assert.rejects(adapter.execute('chat',uncertain),/UNAVAILABLE/)
  assert.equal(seen.length,4)
})

test('native world creation accepts only title, exact UUID and revision, and never replays uncertain create', async () => {
  const seen=[]
  const id='02000000-0000-4000-8000-000000000001'
  const adapter=createKanataP7NativeChatSession({
    async adopt(){return live()},
    async execute({command}){
      seen.push(command)
      return seen.length===1?ok({worldId:id,title:command.title,revision:1}):ok({worldId:id,title:command.title,revision:2})
    },
  })
  adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  const create={type:'createWorld',title:'空白世界'}
  for(const invalid of [{...create,userId:'foreign-owner'}, {...create,worldId:id},{...create,timeZone:'UTC'},
    {...create,title:' '},{...create,title:' X'},{...create,title:'x'.repeat(201)}]){
    await assert.rejects(adapter.execute('chat',invalid),/UNAVAILABLE/)
  }
  assert.deepEqual(await adapter.execute('chat',create),{worldId:id,title:create.title,revision:1})
  await assert.rejects(adapter.execute('chat',create),/SEND_UNCONFIRMED/)
  await assert.rejects(adapter.execute('chat',create),/UNAVAILABLE/)
  assert.deepEqual(seen,[create,create])
})

test('global card projection and exact scoped attach reject raw definitions and unknown write replay', async () => {
  const seen=[]
  const entries=Array.from({length:50},(_,i)=>({id:'card-'+String(i).padStart(2,'0'),title:'角色'+i,versionId:'v-'+i}))
  const instanceId='02000000-0000-4000-8000-000000000003', conversationId='02000000-0000-4000-8000-000000000004'
  let attaches=0
  const adapter=createKanataP7NativeChatSession({
    async adopt(){return live()},
    async execute({command}){
      seen.push(command)
      if(command.type==='listCards')return command.cursor?ok({entries:[]}):ok({entries,cursor:entries[49].id})
      attaches++
      return ok({worldId:attaches===1?command.worldId:'other-world',instanceId,conversationId,title:entries[0].title,revision:1})
    },
  })
  adapter.resume(); assert.equal(await adapter.adopt('chat'),true)
  assert.deepEqual(await adapter.execute('chat',{type:'listCards'}),{entries,cursor:entries[49].id})
  assert.deepEqual(await adapter.execute('chat',{type:'listCards',cursor:entries[49].id}),{entries:[]})
  const input={type:'attachCard',worldId:'world-1',cardId:entries[0].id,versionId:entries[0].versionId}
  for(const malformed of [{...input,instanceId},{...input,rawDefinition:'forbidden'},{...input,versionId:' '},{...input,cardId:'a/b'}]){
    await assert.rejects(adapter.execute('chat',malformed),/UNAVAILABLE/)
  }
  assert.deepEqual(await adapter.execute('chat',input),{worldId:input.worldId,instanceId,conversationId,title:entries[0].title,revision:1})
  await assert.rejects(adapter.execute('chat',input),/SEND_UNCONFIRMED/)
  await assert.rejects(adapter.execute('chat',input),/UNAVAILABLE/)
  assert.equal(seen.length,4)
  const malformedPicker=createKanataP7NativeChatSession({async adopt(){return live()},async execute(){return ok({entries:[{...entries[0],definition:'not exposed'}]})}})
  malformedPicker.resume();await malformedPicker.adopt('chat')
  await assert.rejects(malformedPicker.execute('chat',{type:'listCards'}),/UNAVAILABLE/)
})

test('same-world actor picker, ordered group creation, and exact conversation kind', async () => {
  const seen=[]
  const entries=[{id:'actor-a',title:'甲'},{id:'actor-b',title:'乙'}]
  const conv='02000000-0000-4000-8000-000000000007'
  let creations=0
  const adapter=createKanataP7NativeChatSession({
    async adopt(){return live()},
    async execute({command}){
      seen.push(command)
      if(command.type==='listActors')return ok({worldId:command.worldId,entries})
      if(command.type==='inspectConversationKind')return ok({worldId:command.worldId,conversationId:command.conversationId,kind:'group'})
      creations++
      return ok({worldId:creations===1?command.worldId:'other-world',conversationId:conv,title:command.title,revision:1})
    },
  })
  adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  assert.deepEqual(await adapter.execute('chat',{type:'listActors',worldId:'world-1'}),{worldId:'world-1',entries})
  const input={type:'createGroup',worldId:'world-1',title:'同伴',actorIds:['actor-b','actor-a']}
  for(const bad of [{...input,actorIds:['actor-a']},{...input,actorIds:['actor-a','actor-a']},{...input,actorIds:'actor-a,actor-b'},
    {...input,actorIds:['actor-a','actor,b']},{...input,ownerId:'foreign'},{...input,title:' '}])await assert.rejects(adapter.execute('chat',bad),/UNAVAILABLE/)
  assert.deepEqual(await adapter.execute('chat',input),{worldId:'world-1',conversationId:conv,title:'同伴',revision:1})
  assert.equal(seen[1].actorIds,'actor-b,actor-a')
  assert.deepEqual(await adapter.execute('chat',{type:'inspectConversationKind',worldId:'world-1',conversationId:conv}),{worldId:'world-1',conversationId:conv,kind:'group'})
  await assert.rejects(adapter.execute('chat',input),/SEND_UNCONFIRMED/)
  await assert.rejects(adapter.execute('chat',input),/UNAVAILABLE/)
  assert.equal(seen.length,4)
  const forged=createKanataP7NativeChatSession({async adopt(){return live()},async execute(){return ok({worldId:'wrong',entries})}})
  forged.resume();await forged.adopt('chat')
  await assert.rejects(forged.execute('chat',{type:'listActors',worldId:'world-1'}),/UNAVAILABLE/)
})

test('signed message revision transport requires exact scope and CAS; ambiguous receipt never replays',async()=>{
  const seen=[]
  const scope={worldId:'world-1',conversationId:'conversation-1',messageId:'message-1'}
  const inspect={type:'inspectMessageRevision',...scope}
  const edit={type:'reviseMessage',...scope,expectedRevision:1,content:'修订后的正文🙂'}
  const remove={type:'deleteMessage',...scope,expectedRevision:2}
  let calls=0
  const adapter=createKanataP7NativeChatSession({
    async adopt(){return live()},
    async execute({command,session}){
      assert.deepEqual(session,live());seen.push(command);calls++
      if(command.type==='inspectMessageRevision')return ok({...scope,revision:1,deleted:false,content:'原文'})
      if(command.type==='reviseMessage')return ok({...scope,revision:2,deleted:false})
      return ok({...scope,worldId:'different-world',revision:3,deleted:true})
    },
  })
  adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  for(const bad of [{...edit,ownerId:'untrusted'},{...edit,expectedRevision:'1'},{...edit,expectedRevision:1.1},
    {...edit,expectedRevision:Number.MAX_SAFE_INTEGER},{...edit,content:' '},{...edit,content:'x'.repeat(4001)},
    {...edit,content:'\u0000'},{...edit,content:'\ud800'},{...remove,content:''},{...inspect,messageId:'a/b'}])
    await assert.rejects(adapter.execute('chat',bad),/UNAVAILABLE/)
  assert.equal(calls,0)
  assert.deepEqual(await adapter.execute('chat',inspect),{...scope,revision:1,deleted:false,content:'原文'})
  assert.deepEqual(await adapter.execute('chat',edit),{...scope,revision:2,deleted:false})
  await assert.rejects(adapter.execute('chat',remove),/SEND_UNCONFIRMED/)
  await assert.rejects(adapter.execute('chat',remove),/UNAVAILABLE/)
  assert.deepEqual(seen,[inspect,edit,remove])
})

test('native life binding inspection uses only the module and never trusts a caller-supplied scope',async()=>{
  const command={type:'inspectLifeBinding',moduleId:'mood'}
  const seen=[]
  const ready={moduleId:'mood',source:'module',bindingRevision:12,status:'ready',
    role:{worldId:'other-world',instanceId:'other-actor',name:'角色'},read:true,remember:false,share:false,grantRevision:3}
  const adapter=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async({command})=>{seen.push(command);return ok(ready)}})
  adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  for(const malformed of [{...command,worldId:'injected'},{...command,instanceId:'injected'},{...command,moduleId:'global'},
    {...command,moduleId:'query'},{...command,password:'forged'}, {...command,moduleId:['mood']}])
    await assert.rejects(adapter.execute('chat',malformed),/UNAVAILABLE/)
  assert.equal(seen.length,0)
  assert.deepEqual(await adapter.execute('chat',command),ready)
  assert.deepEqual(seen,[command])
})

test('native life binding response accepts explicit none and revoked read but not unsafe or cross-module data',async()=>{
  const command={type:'inspectLifeBinding',moduleId:'mood'}
  const ready={moduleId:'mood',source:'module',bindingRevision:12,status:'ready',
    role:{worldId:'w',instanceId:'i',name:'角色'},read:true,remember:false,share:false,grantRevision:3}
  for(const response of [{...ready,moduleId:'weight'},{...ready,source:'none'}, {...ready,speechStyle:'hidden'},
    {...ready,role:{...ready.role,rawCard:'hidden'}},{...ready,grantRevision:0},{...ready,read:false},
    {...ready,source:{toString:()=> 'module'}},{...ready,role:{...ready.role,name:'\u0000私密'}}]){
    const adapter=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async()=>ok(response)})
    adapter.resume();assert(await adapter.adopt('chat'))
    await assert.rejects(adapter.execute('chat',command),/UNAVAILABLE/)
    await assert.rejects(adapter.execute('chat',command),/UNAVAILABLE/)
  }
  for(const result of [{moduleId:'mood',source:'module',bindingRevision:2,status:'unselected'},
    {...ready,status:'permission-required',read:false,remember:true,share:true}]){
    const adapter=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async()=>ok(result)})
    adapter.resume();assert(await adapter.adopt('chat'));assert.deepEqual(await adapter.execute('chat',command),result)
  }
})

test('recorded usage native command cannot be scoped or supplied with forged totals',async()=>{
  const {KANATA_PRICE_VERSION}=await import('../src/features/chat/domain/kanataUsage.js')
  const groups=[{purpose:'chat',status:'succeeded',tier:'flash',measured:true,count:2,input:10,output:1,cacheHits:null}]
  const seen=[]
  const app=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async({command})=>{seen.push(command);return ok({priceVersion:KANATA_PRICE_VERSION,groups,installation:{state:'UNAVAILABLE'}})}})
  app.resume();assert(await app.adopt('chat'))
  for(const cmd of [{type:'inspectUsageTotals',worldId:'forged'},{type:'inspectUsageTotals',ownerId:'forged'},{type:'inspectUsageTotals',limit:1}])
    await assert.rejects(app.execute('chat',cmd),/UNAVAILABLE/)
  assert.equal(seen.length,0)
  const result=await app.execute('chat',{type:'inspectUsageTotals'})
  assert.equal(result.total.count,2);assert.equal(result.total.actualInput,10);assert.equal(result.total.actualCost.count,2)
  assert.deepEqual(seen,[{type:'inspectUsageTotals'}])
})

test('native life role controls send only explicit selection or exact grant revision, rejecting forged owner or keys',async()=>{
  const role={worldId:'w',instanceId:'i',name:'角色'},seen=[]
  const binding={type:'setLifeBinding',moduleId:'mood',bindingRevision:1,selection:'actor',worldId:'w',instanceId:'i'}
  const grant={type:'setLifeGrant',moduleId:'mood',bindingRevision:2,grantRevision:0,read:true,remember:false,share:false}
  const selected={moduleId:'mood',source:'module',bindingRevision:2,status:'permission-required',role,read:false,remember:false,share:false,grantRevision:0}
  const granted={...selected,status:'ready',read:true,grantRevision:1}
  const adapter=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async({command})=>{
    seen.push(command)
    return ok({changed:true,projection:command.type==='setLifeBinding'?selected:granted})
  }})
  adapter.resume();assert(await adapter.adopt('chat'))
  for(const malformed of [{...binding,bindingRevision:-1},{...binding,selection:'inherit'},{...binding,grantRevision:1},
    {...binding,worldId:''},{...grant,worldId:'w'},{...grant,actor:role},{...grant,read:1},{...grant,moduleId:'global'},
    {...grant,grantRevision:Number.MAX_SAFE_INTEGER},{...grant,bindingRevision:3.5}]){
    await assert.rejects(adapter.execute('chat',malformed),/UNAVAILABLE/)
  }
  assert.equal(seen.length,0)
  assert.deepEqual(await adapter.execute('chat',binding),{changed:true,projection:selected})
  assert.deepEqual(await adapter.execute('chat',grant),{changed:true,projection:granted})
  assert.deepEqual(seen,[binding,grant])
})

test('native life role control receipts cannot forge a different selected role, scope, revision, or grant flag',async()=>{
  const role={worldId:'w',instanceId:'i',name:'角色'}
  const binding={type:'setLifeBinding',moduleId:'mood',bindingRevision:1,selection:'actor',worldId:'w',instanceId:'i'}
  const grant={type:'setLifeGrant',moduleId:'mood',bindingRevision:2,grantRevision:0,read:true,remember:false,share:false}
  const selected={moduleId:'mood',source:'module',bindingRevision:2,status:'permission-required',role,read:false,remember:false,share:false,grantRevision:0}
  const granted={...selected,status:'ready',read:true,grantRevision:1}
  for(const [command,response] of [
    [binding,{changed:true,projection:{...selected,role:{...role,instanceId:'other'}}}],
    [binding,{changed:false,projection:selected}],
    [binding,{changed:true,projection:{...selected,bindingRevision:3}}],
    [grant,{changed:true,projection:{...granted,moduleId:'todo'}}],
    [grant,{changed:true,projection:{...granted,share:true}}],
    [grant,{changed:true,projection:{...granted,grantRevision:8}}],
    [grant,{changed:true,projection:granted,raw:'forged'}]
  ]){
    let calls=0
    const adapter=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async()=>{calls++;return ok(response)}})
    adapter.resume();assert(await adapter.adopt('chat'))
    await assert.rejects(adapter.execute('chat',command),/UNAVAILABLE/)
    await assert.rejects(adapter.execute('chat',command),/UNAVAILABLE/)
    assert.equal(calls,1)
  }
})

test('native group reply limits only accept exact scoped integer CAS and verify the returned policy',async()=>{
  const scope={worldId:'w',conversationId:'g'}, seen=[]
  const inspect={type:'inspectGroupLimits',...scope}
  const change={type:'setGroupLimits',...scope,expectedRevision:3,maxSpeakers:1,maxMessages:1}
  const adapter=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async({command})=>{
    seen.push(command);return ok({...scope,revision:command.type==='inspectGroupLimits'?3:4,maxSpeakers:command.type==='inspectGroupLimits'?2:1,maxMessages:command.type==='inspectGroupLimits'?8:1})
  }})
  adapter.resume();assert(await adapter.adopt('chat'))
  for(const cmd of [{...change,maxSpeakers:0},{...change,maxSpeakers:9},{...change,maxSpeakers:2,maxMessages:1},{...change,maxMessages:33},
    {...change,maxSpeakers:'1'},{...change,maxMessages:1.5},{...change,expectedRevision:0},{...change,expectedRevision:Number.MAX_SAFE_INTEGER},
    {...change,owner:'forged'},{...change,conversationId:''},{...inspect,revision:1}]){
    await assert.rejects(adapter.execute('chat',cmd),/UNAVAILABLE/)
  }
  assert.equal(seen.length,0)
  assert.deepEqual(await adapter.execute('chat',inspect),{...scope,revision:3,maxSpeakers:2,maxMessages:8})
  assert.deepEqual(await adapter.execute('chat',change),{...scope,revision:4,maxSpeakers:1,maxMessages:1})
  assert.deepEqual(seen,[inspect,change])
})

test('native group limit uncertainty rejects cross-world, changed caps, stale or forged receipts without replay',async()=>{
  const scope={worldId:'w',conversationId:'g'}
  const change={type:'setGroupLimits',...scope,expectedRevision:3,maxSpeakers:1,maxMessages:1}
  const good={...scope,revision:4,maxSpeakers:1,maxMessages:1}
  for(const data of [{...good,worldId:'other'},{...good,conversationId:'other'},{...good,revision:3},{...good,maxSpeakers:2,maxMessages:8},{...good,raw:'not allowed'}]){
    let calls=0
    const adapter=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async()=>{calls++;return ok(data)}})
    adapter.resume();assert(await adapter.adopt('chat'))
    await assert.rejects(adapter.execute('chat',change),/UNCONFIRMED/)
    await assert.rejects(adapter.execute('chat',change),/UNAVAILABLE/)
    assert.equal(calls,1)
  }
})

test('deferred native command DTOs are scoped and cannot grant renderer task or lease authority',async()=>{
  const scope={worldId:'w',conversationId:'c'},ticket='12345678-1234-1234-1234-123456789abc',seen=[]
  let mode='valid'
  const adapter=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async({command})=>{
    seen.push(command)
    if(command.type==='sendDeferredMessage')return ok({...scope,messageId:'s',checkAt:5000})
    if(command.type==='inspectDeferredReply'||command.type==='cancelDeferredReply'){
      const data={...scope,sourceId:'s',status:'pending',checkAt:5000}
      if(mode==='wrong-scope')data.worldId='other'
      if(mode==='forged-lease')data.lease='forged'
      if(mode==='invalid-time')data.checkAt=-1
      if(mode==='invalid-status')data.status=new String('pending')
      return ok(data)
    }
    if(command.type==='prepareDeferredFullReply'||command.type==='prepareImmediateDeferredReply')return ok({...scope,sourceId:'s',status:'not-ready'})
    if(command.type==='finishDeferredFailure')return ok({...scope,sourceId:'s',status:'failed'})
    throw Error('unexpected')
  }})
  adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  const send={type:'sendDeferredMessage',...scope,text:'wait',delayMs:1000}
  assert.deepEqual(await adapter.execute('chat',send),{...scope,messageId:'s',checkAt:5000})
  const inspect={type:'inspectDeferredReply',...scope},prepare={type:'prepareDeferredFullReply',...scope,sourceId:'s'}
  assert.equal((await adapter.execute('chat',inspect)).status,'pending')
  assert.equal((await adapter.execute('chat',prepare)).status,'not-ready')
  assert.equal((await adapter.execute('chat',{...prepare,type:'prepareImmediateDeferredReply'})).status,'not-ready')
  assert.equal((await adapter.execute('chat',{type:'cancelDeferredReply',...scope,sourceId:'s'})).sourceId,'s')
  assert.equal((await adapter.execute('chat',{type:'finishDeferredFailure',...scope,ticket})).status,'failed')
  const n=seen.length
  for(const command of [{...send,delayMs:999},{...send,delayMs:30001},{...send,delayMs:1000.5},{...send,delayMs:'1000'},
    {...send,taskId:'forged'},{...prepare,type:'prepareImmediateDeferredReply',attempt:0},{...prepare,lease:1234},{...prepare,attempt:1},{...inspect,sql:'forged'},
    {type:'finishDeferredFailure',...scope,ticket:'forged'}])await assert.rejects(adapter.execute('chat',command),/UNAVAILABLE/)
  assert.equal(seen.length,n)
  for(mode of ['wrong-scope','forged-lease','invalid-time','invalid-status']){
    await assert.rejects(adapter.execute('chat',inspect),/UNAVAILABLE/)
    assert.equal(await adapter.adopt('chat'),true)
  }
})

test('activity timing native policy and configured-send DTO refuse renderer busy/clock and stale policy',async()=>{
  const scope={worldId:'w',conversationId:'c'},seen=[]
  let bad=false
  let policy={...scope,revision:2,enabled:false,waitMs:5000}
  const adapter=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async({command})=>{
    seen.push(command)
    if(command.type==='inspectReplyTiming')return ok(policy)
    if(command.type==='setReplyTiming'){
      policy={...scope,revision:command.expectedRevision+1,enabled:command.enabled,waitMs:command.waitMs}
      return ok(bad?{...policy,revision:command.expectedRevision}:policy)
    }
    if(command.type==='sendConfiguredMessage')return ok({...scope,messageId:'source',status:'pending',checkAt:12345})
    throw Error('unexpected')
  }})
  adapter.resume();await adapter.adopt('chat')
  const inspect={type:'inspectReplyTiming',...scope},set={type:'setReplyTiming',...scope,expectedRevision:2,enabled:true,waitMs:30000}
  const got=await adapter.execute('chat',inspect);assert.equal(got.enabled,false)
  assert.equal((await adapter.execute('chat',set)).revision,3)
  const send={type:'sendConfiguredMessage',...scope,text:'activity'}
  assert.equal((await adapter.execute('chat',send)).status,'pending')
  const n=seen.length
  for(const c of [{...set,waitMs:999},{...set,waitMs:'1000'},{...set,enabled:1},{...set,expectedRevision:0},{...send,busy:true},{...send,clock:12},{...send,actor:'forged'}])
    await assert.rejects(adapter.execute('chat',c),/UNAVAILABLE/)
  assert.equal(seen.length,n)
  bad=true;await assert.rejects(adapter.execute('chat',{...set,expectedRevision:3}),/UNCONFIRMED/)
  assert.equal(seen.length,n+1)
})

test('deferred group commands accept bounded selected speaker proof but no renderer claim or prefix',async()=>{
  const scope={worldId:'w',conversationId:'c'},ticket='12345678-1234-1234-1234-123456789abc',seen=[]
  const prompt=[{role:'system',content:'system'},{role:'user',content:'source'}]
  let malformed=false
  const adapter=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async({command})=>{
    seen.push(command)
    if(command.type==='prepareDeferredGroupReply')return ok({...scope,sourceId:'s',status:'not-ready'})
    if(command.type==='prepareImmediateDeferredGroupReply')return ok({...scope,sourceId:'s',ticket,speakerId:'actor',index:malformed?8:0,count:2,messages:prompt})
    if(command.type==='finishDeferredGroupFailure')return ok({...scope,sourceId:'s',status:'cancelled'})
    throw Error('unexpected')
  }})
  adapter.resume();await adapter.adopt('chat')
  const due={type:'prepareDeferredGroupReply',...scope,sourceId:'s'},now={...due,type:'prepareImmediateDeferredGroupReply'}
  assert.equal((await adapter.execute('chat',due)).status,'not-ready')
  assert.equal((await adapter.execute('chat',now)).speakerId,'actor')
  assert.equal((await adapter.execute('chat',{type:'finishDeferredGroupFailure',...scope,ticket})).status,'cancelled')
  const n=seen.length
  for(const c of [{...due,prefix:['forged']},{...now,claim:'forged'},{...now,attempt:1},{type:'finishDeferredGroupFailure',...scope,ticket:'invalid'}])
    await assert.rejects(adapter.execute('chat',c),/UNAVAILABLE/)
  assert.equal(seen.length,n)
  malformed=true;await assert.rejects(adapter.execute('chat',now),/UNAVAILABLE/)
})

test('signed default preset commands are exact and never replay an ambiguous receipt', async()=>{
  const commands=[]
  let lose=false
  const adapter=createKanataP7NativeChatSession({
    async adopt(){return live()},
    async execute({command}){
      commands.push(command)
      if(command.type==='inspectDefaultPreset')return ok({available:true})
      if(lose)throw Error('synthetic missing commit acknowledgement')
      return ok({worldId:'world-'+'a'.repeat(32),digest:'b'.repeat(64)})
    },
  })
  adapter.resume()
  assert.equal(await adapter.adopt('chat'),true)
  for(const value of [{type:'initializeDefaultPreset',owner:'forged'},{type:'inspectDefaultPreset',sql:'x'},{type:'initializeDefaultPreset',worldId:'forged'}])
    await assert.rejects(adapter.execute('chat',value),/UNAVAILABLE/)
  assert.deepEqual(await adapter.execute('chat',{type:'inspectDefaultPreset'}),{available:true})
  lose=true
  await assert.rejects(adapter.execute('chat',{type:'initializeDefaultPreset'}),/SEND_UNCONFIRMED/)
  await assert.rejects(adapter.execute('chat',{type:'initializeDefaultPreset'}),/UNAVAILABLE/)
  assert.deepEqual(commands,[{type:'inspectDefaultPreset'},{type:'initializeDefaultPreset'}])
  await adapter.adopt('chat');lose=false
  assert.deepEqual(await adapter.execute('chat',{type:'initializeDefaultPreset'}),{worldId:'world-'+'a'.repeat(32),digest:'b'.repeat(64)})
})

test('P7 signed activity DTO rejects extra fields, invalid scope/revisions and unconfirmed receipts',async()=>{
  const worldId='world-1',actorId='actor-1'
  const inspect={type:'inspectActorActivity',worldId,actorId}
  const write={type:'setActorActivity',worldId,actorId,worldRevision:2,actorRevision:3,autonomyEnabled:true,proactiveEnabled:false}
  const projection={world:{worldId,worldRevision:2,timeZone:'Asia/Shanghai',lastSimulatedAt:1000,autonomyEnabled:false,proactiveEnabled:false,notificationsEnabled:false},
    actor:{id:actorId,revision:3,autonomyEnabled:false,proactiveEnabled:false}}
  let response=ok({changed:false,projection}),seen=[]
  const a=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async scope=>{seen.push(scope.command);return response}})
  a.resume();await a.adopt('chat')
  assert.deepEqual(await a.execute('chat',inspect),response.data)
  for(const c of [{...inspect,clock:123},{...inspect,actorId:'wrong world'},{...write,autonomyEnabled:'true'},{...write,worldRevision:0},{...write,actorRevision:1.5},{...write,notificationsEnabled:true}]){
    await assert.rejects(a.execute('chat',c),/UNAVAILABLE/)
  }
  assert.deepEqual(seen,[inspect])
  response=ok({changed:true,projection:{world:{...projection.world,worldRevision:3},actor:{...projection.actor,revision:4,autonomyEnabled:true}}})
  assert.deepEqual(await a.execute('chat',write),response.data)
  response=ok({changed:true,projection:{...projection,world:{...projection.world,worldRevision:3},actor:{...projection.actor,id:'foreign-actor',revision:4,autonomyEnabled:true}}})
  await assert.rejects(a.execute('chat',write),/SEND_UNCONFIRMED/)
  await assert.rejects(a.execute('chat',inspect),/UNAVAILABLE/)
  assert.deepEqual(seen,[inspect,write,write])
})

test('P7 actor schedule DTO bounds fields, pagination, exact scope and unconfirmed writes',async()=>{
  const worldId='world-one',actorId='actor-one',id='12345678-1234-4234-8234-123456789abc'
  const fields={daysMask:1,startMinute:600,endMinute:660,location:'合成地点',activity:'合成活动',resting:false}
  const create={type:'createActorSchedule',worldId,actorId,worldRevision:1,...fields}
  const list={type:'listActorSchedules',worldId,actorId}
  let response=ok({worldId,actorId,worldRevision:1,entries:[]}),seen=[]
  const a=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async scope=>{seen.push(scope.command);return response}})
  a.resume();await a.adopt('chat')
  assert.deepEqual(await a.execute('chat',list),response.data)
  for(const c of [{...create,clock:1},{...create,daysMask:0},{...create,daysMask:128},{...create,startMinute:660},{...create,endMinute:1441},{...create,location:'  '},{...create,resting:1},{...create,scheduleId:id},{...list,actorId:'foreign actor'}])
    await assert.rejects(a.execute('chat',c),/UNAVAILABLE/)
  assert.deepEqual(seen,[list])
  const item={id,revision:1,...fields}
  response=ok({worldId,actorId,worldRevision:2,changed:true,item})
  assert.deepEqual(await a.execute('chat',create),response.data)
  const inspect={type:'inspectActorSchedule',worldId,actorId,scheduleId:id}
  response=ok({worldId,actorId,worldRevision:2,present:true,item})
  assert.deepEqual(await a.execute('chat',inspect),response.data)
  const deleteCmd={type:'deleteActorSchedule',worldId,actorId,worldRevision:2,scheduleId:id,scheduleRevision:1}
  response=ok({worldId,actorId,worldRevision:3,changed:true,deletedId:'foreign'})
  await assert.rejects(a.execute('chat',deleteCmd),/SEND_UNCONFIRMED/)
  await assert.rejects(a.execute('chat',list),/UNAVAILABLE/)
  assert.deepEqual(seen,[list,create,inspect,deleteCmd])
})

test('P7 policy DTO validates exact bounds and native current world/policy revisions',async()=>{
  const worldId='world-one',fields={dailyDialogueLimit:2,maxCatchUpHours:3,freedom:'strict',quietStartMinute:1320,quietEndMinute:480,socialChannel:'private'}
  const write={type:'setWorldPolicy',worldId,worldRevision:1,policyRevision:1,...fields},inspect={type:'inspectWorldPolicy',worldId}
  const world={worldId,worldRevision:1,lastSimulatedAt:1000,timeZone:'Asia/Shanghai',autonomyEnabled:false,proactiveEnabled:false,notificationsEnabled:false}
  let seen=[],response=ok({changed:false,projection:{world,policyRevision:1,persisted:false,fields:{...fields,dailyDialogueLimit:0}}})
  const a=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async scope=>{seen.push(scope.command);return response}})
  a.resume();await a.adopt('chat');assert.deepEqual(await a.execute('chat',inspect),response.data)
  for(const cmd of [{...write,now:100},{...write,dailyDialogueLimit:5},{...write,maxCatchUpHours:0},{...write,freedom:'anything'},{...write,quietStartMinute:1440},{...write,socialChannel:'public'},{...write,policyRevision:0}])
    await assert.rejects(a.execute('chat',cmd),/UNAVAILABLE/)
  assert.deepEqual(seen,[inspect])
  response=ok({changed:true,projection:{world:{...world,worldRevision:2},policyRevision:2,persisted:true,fields}})
  assert.deepEqual(await a.execute('chat',write),response.data)
  response=ok({changed:true,projection:{world:{...world,worldRevision:3},policyRevision:2,persisted:true,fields}})
  await assert.rejects(a.execute('chat',write),/SEND_UNCONFIRMED/)
})

test('explicit native manual rule window exact scope, bounded metadata and lost receipt refuse continuation',async()=>{
  const worldId='world-one',cmd={type:'advanceManualWindow',worldId,worldRevision:1,watermark:1000}
  let seen=[],response=ok({worldId,worldRevision:1,from:1000,watermark:1803000,windows:1,events:16,skippedMs:2000,more:true})
  const a=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async scope=>{seen.push(scope.command);return response}})
  a.resume();await a.adopt('chat')
  for(const invalid of [{...cmd,now:10000},{...cmd,watermark:-1},{...cmd,worldRevision:0},{...cmd,provider:'synthetic'}])
    await assert.rejects(a.execute('chat',invalid),/UNAVAILABLE/)
  assert.equal(seen.length,0);assert.deepEqual(await a.execute('chat',cmd),response.data)
  response=ok({...response.data,events:17})
  await assert.rejects(a.execute('chat',cmd),/SEND_UNCONFIRMED/)
  await assert.rejects(a.execute('chat',cmd),/UNAVAILABLE/)
  assert.equal(seen.length,2)
})

test('world activity command scope, exact ordinary visibility and god-only scene receipts',async()=>{
  const command={type:'listWorldActivity',worldId:'world-1',mode:'ordinary'}
  const row={id:'event-1',status:'committed',visibility:'public',effectiveAt:100,revision:1,summary:'visible',truncated:false,privateScene:false,groupScene:false}
  const scene={type:'inspectPrivateActivityScene',worldId:'world-1',mode:'god',eventId:'event-1'}
  const link={...scene,type:'inspectGroupActivityLink'}
  let result={worldId:'world-1',mode:'ordinary',entries:[row]},calls=0
  const adapter=createKanataP7NativeChatSession({async adopt(){return live()},async execute(){calls++;return ok(result)}})
  adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  assert.deepEqual(await adapter.execute('chat',command),result)
  for(const invalid of [{...scene,mode:'ordinary'},{...link,mode:'ordinary'},{...command,before:-1},{...command,mode:'all'},{...scene,conversationId:'secret'},{...command,role:'admin'}]){
    const before=calls;await assert.rejects(adapter.execute('chat',invalid),/UNAVAILABLE/);assert.equal(calls,before)
  }
  for(const invalid of [{...result,mode:'god'},{...result,worldId:'other'},{...result,before:0},{...result,entries:[{...row,privateScene:true}]},{...result,entries:[row,row]},{...result,entries:[{...row,summary:'x'.repeat(2001)}]}]){
    result=invalid;await assert.rejects(adapter.execute('chat',command),/UNAVAILABLE/);adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  }
  const msg={id:'m1',senderName:'role',content:'private',createdAt:1}
  result={worldId:'world-1',mode:'god',eventId:'event-1',entries:[msg,{...msg,id:'m2'}]}
  assert.deepEqual(await adapter.execute('chat',scene),result)
  result={...result,entries:[msg,msg]};await assert.rejects(adapter.execute('chat',scene),/UNAVAILABLE/)
  adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  result={worldId:'world-1',mode:'god',eventId:'event-1',conversationId:'group-1'}
  assert.deepEqual(await adapter.execute('chat',link),result)
  result={...result,eventId:'other'};await assert.rejects(adapter.execute('chat',link),/UNAVAILABLE/)
})

test('native event review accepts only one scoped ticket and bounded preview/outcome, no renderer plan authority',async()=>{
  const W='world-1',E='event-1',ticket='00000000-0000-4000-8000-000000000001'
  const preview={type:'previewWorldEventReview',worldId:W,eventId:E,mode:'god'}
  const confirm={...preview,type:'confirmWorldEventReview',ticket,decision:'mark-needs-review',summary:'修正'}
  const outcome={...preview,type:'inspectWorldEventReviewOutcome',ticket,rootRevision:2,correction:true}
  const row={id:E,status:'committed',revision:2,effectiveAt:100,disposition:'revoke',effectCount:1}
  const data={worldId:W,eventId:E,ticket,rootRevision:2,revokeCount:1,uncertainCount:0,impact:{revokeMemories:1,additionalReviewMemories:0,revokeRelationships:1,additionalReviewRelationships:0},
    entries:[row],more:false,reviewedCount:1}
  let result=data,calls=0,lose=false
  const adapter=createKanataP7NativeChatSession({async adopt(){return live()},async execute(){calls++;if(lose)throw Error('lost result');return ok(result)}})
  adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  assert.deepEqual(await adapter.execute('chat',preview),data)
  for(const invalid of [{...preview,mode:'ordinary'},{...confirm,plan:{}},{...confirm,signature:'x'},{...confirm,decision:'all'},{...confirm,summary:' '},
    {...outcome,rootRevision:0},{...preview,type:'nextWorldEventReview',ticket,before:30}]){
    const before=calls;await assert.rejects(adapter.execute('chat',invalid),/UNAVAILABLE/);assert.equal(calls,before)
  }
  for(const bad of [{...data,ticket:'forged'},{...data,eventId:'other'},{...data,more:true},{...data,reviewedCount:2},
    {...data,entries:[{...row,status:'revoked'}]},{...data,impact:{...data.impact,revokeMemories:-1}},{...data,signature:'secret'}]){
    result=bad;await assert.rejects(adapter.execute('chat',preview),/UNAVAILABLE/);adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  }
  result={worldId:W,eventId:E,ticket,revoked:1,needsReview:0,rootRevision:3,replacementId:'candidate-1'}
  assert.deepEqual(await adapter.execute('chat',confirm),result)
  result={worldId:W,eventId:E,ticket,rootRevision:2,currentRevision:3,currentStatus:'revoked',status:'confirmed',replacementId:'candidate-1'}
  assert.deepEqual(await adapter.execute('chat',outcome),result)
  result={...result,status:'notRecorded'};await assert.rejects(adapter.execute('chat',outcome),/UNAVAILABLE/)
  adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  result={worldId:W,eventId:E,ticket,rootRevision:2,currentRevision:2,currentStatus:'committed',status:'notRecorded'}
  assert.deepEqual(await adapter.execute('chat',outcome),result)
  lose=true;const before=calls;await assert.rejects(adapter.execute('chat',confirm),/UNCONFIRMED/);assert.equal(calls,before+1)
  await assert.rejects(adapter.execute('chat',confirm),/UNAVAILABLE/);assert.equal(calls,before+1)
})

test('candidate confirmation uses native ticket; ignores no forged rules and checks deterministic outcome',async()=>{
  const worldId='world-1',eventId='candidate-one',ticket='00000000-0000-4000-8000-000000000001'
  const preview={type:'previewCandidateEvent',mode:'god',worldId,eventId,revision:1}
  const confirm={type:'confirmCandidateEvent',mode:'god',worldId,eventId,ticket}
  const outcome={...preview,type:'inspectCandidateEventOutcome'}
  const projection={worldId,eventId,revision:1,summary:'合成候选',visibility:'private',effectiveAt:100,kind:'move',
    action:{instanceId:'actor-1',location:'新地点'},effects:[{targetType:'instance',targetId:'actor-1',path:'state.location',operation:'set',value:'新地点',current:'旧地点',ruleVersion:1,targetRevision:2}]}
  let result={worldId,eventId,ticket,projection},calls=0
  const adapter=createKanataP7NativeChatSession({async adopt(){return live()},async execute(){calls++;return ok(result)}})
  adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  assert.deepEqual(await adapter.execute('chat',preview),result)
  for(const invalid of [{...confirm,projection},{...preview,mode:'ordinary'},{...preview,revision:0},{...confirm,ticket:'guessed'}]){
    const before=calls;await assert.rejects(adapter.execute('chat',invalid),/UNAVAILABLE/);assert.equal(calls,before)
  }
  result={worldId,eventId,ticket,projection:{...projection,action:{...projection.action,sql:'forged'}}}
  await assert.rejects(adapter.execute('chat',preview),/UNAVAILABLE/);adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  result={worldId,eventId,ticket,revision:2,effectCount:1};assert.deepEqual(await adapter.execute('chat',confirm),result)
  result={worldId,eventId,revision:1,status:'confirmed',currentRevision:2,currentStatus:'committed'};assert.deepEqual(await adapter.execute('chat',outcome),result)
  result={...result,currentRevision:3};await assert.rejects(adapter.execute('chat',outcome),/UNAVAILABLE/)
})

test('native due page validates two-key cursor, bounded strict ordering and refuses renderer time or task authority',async()=>{
  const first={worldId:'a',conversationId:'x'},second={worldId:'b',conversationId:'y'},seen=[]
  let response={entries:[first,second],cursor:second}
  const native=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async({command})=>{seen.push(command);return ok(response)}})
  native.resume();await native.adopt('chat')
  assert.deepEqual(await native.execute('chat',{type:'listDueDeferredScopes'}),response)
  for(const bad of [{type:'listDueDeferredScopes',now:1},{type:'listDueDeferredScopes',cursorWorldId:'a'},
    {type:'listDueDeferredScopes',cursorWorldId:'a',cursorConversationId:'bad id'},{type:'listDueDeferredScopes',taskId:'forged'}])
    await assert.rejects(native.execute('chat',bad),/UNAVAILABLE/)
  assert.equal(seen.length,1)
  response={entries:[]}
  assert.deepEqual(await native.execute('chat',{type:'listDueDeferredScopes',cursorWorldId:'b',cursorConversationId:'y'}),{entries:[]})
  for(const bad of [{entries:[second,first]},{entries:[first,first]},{entries:[first],cursor:first},
    {entries:[first,second],cursor:first},{entries:[first,second,{worldId:'z',conversationId:'z'}]},
    {entries:[{...first,owner:'forged'}]}]){
    response=bad
    await assert.rejects(native.execute('chat',{type:'listDueDeferredScopes'}),/UNAVAILABLE/)
    await native.adopt('chat')
  }
})

test('signed actual organizer command takes only scoped IDs, never owner/time/provider/response',async()=>{
  let calls=0
  let reply={worldId:'world-1',status:'waiting',resultCount:0}
  const adapter=createKanataP7NativeChatSession({async adopt(){return live()},async execute({session,command}){
    calls++;assert.deepEqual(session,live());assert.equal(command.type,'runActualOrganizer');return ok(reply)
  }})
  const contact={type:'runActualOrganizer',kind:'contact',worldId:'world-1'}
  const memory={type:'runActualOrganizer',kind:'memory',worldId:'world-1',conversationId:'conversation',instanceId:'actor'}
  adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  assert.deepEqual(await adapter.execute('chat',contact),reply)
  for(const extra of [{ownerId:'owner'},{now:1},{model:'external'},{response:'fake'},{instanceId:'actor'},{kind:'unknown'},{worldId:'bad id'}])
    await assert.rejects(adapter.execute('chat',{...contact,...extra}),/UNAVAILABLE/)
  assert.equal(calls,1)
  reply={worldId:'world-1',status:'completed',resultCount:2}
  assert.deepEqual(await adapter.execute('chat',memory),reply)
  for(const bad of [{...memory,conversationId:''},{...memory,instanceId:'bad id'}, {...memory,attempt:'forged'},{...memory,kind:'contact'}])
    await assert.rejects(adapter.execute('chat',bad),/UNAVAILABLE/)
  assert.equal(calls,2)
  for(const bad of [{worldId:'other',status:'completed',resultCount:1},{worldId:'world-1',status:'completed',resultCount:2},
    {worldId:'world-1',status:'waiting',resultCount:1},{worldId:'world-1',status:'not-needed',resultCount:0,prompt:'leak'}]){
    const separate=createKanataP7NativeChatSession({async adopt(){return live()},async execute(){return ok(bad)}})
    separate.resume();assert.equal(await separate.adopt('chat'),true)
    await assert.rejects(separate.execute('chat',contact),/UNAVAILABLE/)
  }
})

test('post reply organizer intake never accepts renderer role, force or prompt and validates exact scope and queue count',async()=>{
  const scope={worldId:'w',conversationId:'c',sourceId:'source'}
  const command={type:'runPostReplyOrganizers',...scope}
  let calls=0
  const adapter=createKanataP7NativeChatSession({async adopt(){return live()},async execute({command:sent}){
    calls++;assert.deepEqual(sent,command);return ok({...scope,status:'completed',summaryCount:1,memoryCount:2,remaining:0})
  }})
  adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  assert.deepEqual(await adapter.execute('chat',command),{...scope,status:'completed',summaryCount:1,memoryCount:2,remaining:0})
  for(const bad of [{actorId:'fake'},{force:true},{prompt:'fake'},{sourceId:'bad id'},{now:1}])await assert.rejects(adapter.execute('chat',{...command,...bad}),/UNAVAILABLE/)
  assert.equal(calls,1)
})

test('social world receipt accepts one native rule window and daily scene count, no renderer options',async()=>{
  const command={type:'runActualSocialWorld',worldId:'w'}
  let calls=0
  const adapter=createKanataP7NativeChatSession({async adopt(){return live()},async execute({command:sent}){
    calls++;assert.deepEqual(sent,command);return ok({worldId:'w',status:'completed',windows:1,ruleEvents:2,socialScenes:0})
  }})
  adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  assert.deepEqual(await adapter.execute('chat',command),{worldId:'w',status:'completed',windows:1,ruleEvents:2,socialScenes:0})
  for(const extra of [{now:1},{actorId:'fake'},{watermark:1},{worldRevision:1},{policy:{dailyDialogueLimit:0}},{prompt:'fake'}])
    await assert.rejects(adapter.execute('chat',{...command,...extra}),/UNAVAILABLE/)
  assert.equal(calls,1)
})

test('native L3 candidate review strictly retains opaque ticket and never accepts renderer plan or owner',async()=>{
  const scope={worldId:'w',conversationId:'c',instanceId:'a'}
  const memoryId='m',ticket='12345678-1234-4234-8234-123456789abc'
  const root={id:memoryId,key:'key',content:'content',layer:'L3',status:'candidate',revision:1,sourceCount:1}
  const preview={...scope,memoryId,ticket,revision:1,root,entries:[],conflictCount:0,reviewedCount:0,more:false}
  const calls=[]
  const adapter=createKanataP7NativeChatSession({async adopt(){return live()},async execute({command}){
    calls.push(command)
    if(command.type==='listMemoryCandidates')return ok({...scope,entries:[{id:memoryId,key:'key',revision:1,sourceCount:1}]})
    if(command.type==='previewMemoryCandidate')return ok(preview)
    if(command.type==='confirmMemoryCandidate')return ok({...scope,memoryId,ticket,revision:2,sourceCount:1,status:'active'})
    if(command.type==='inspectMemoryCandidateOutcome')return ok({...scope,memoryId,revision:2,sourceCount:1,status:'active',confirmed:true,redacted:false})
    throw Error('unexpected')
  }})
  adapter.resume();assert.equal(await adapter.adopt('chat'),true)
  assert.equal((await adapter.execute('chat',{type:'listMemoryCandidates',...scope})).entries[0].id,memoryId)
  assert.deepEqual(await adapter.execute('chat',{type:'previewMemoryCandidate',...scope,memoryId,revision:1}),preview)
  const confirm={type:'confirmMemoryCandidate',...scope,memoryId,ticket,decision:'adopt'}
  for(const extra of [{state:{}},{plan:{}},{signature:'fake'},{ownerId:'fake'},{revision:1},{content:'overwrite'}])
    await assert.rejects(adapter.execute('chat',{...confirm,...extra}),/UNAVAILABLE/)
  assert.equal((await adapter.execute('chat',confirm)).status,'active')
  assert.equal((await adapter.execute('chat',{type:'inspectMemoryCandidateOutcome',...scope,memoryId})).confirmed,true)
  assert.equal(calls.length,4)
})

test('signed reply provider fixture accepts only opaque runtime and exact bounded exchange',async()=>{
  const ticket='00000000-0000-4000-8000-000000000001'
  const attemptId='attempt-00000000-0000-4000-8000-000000000002'
  const scope={worldId:'w',conversationId:'c',ticket}
  const runtime={sessionId:'fixture-1',scopeId:'scope',authEpoch:1,configurationRevision:1,credentialRef:'ref',
    credentialStatus:'saved',endpoint:'https://p7-provider.invalid/v1/chat/completions',model:'p7-offline-rehearsal'}
  for(const variant of ['ok','raw-key','different-attempt','oversize']){
    let calls=0
    const adapter=createKanataP7NativeChatSession({adopt:async()=>live(),execute:async({command})=>{
      calls++
      if(command.type==='readNativeReplyProviderRuntime')return ok({worldId:'w',conversationId:'c',runtime:variant==='raw-key'?{...runtime,apiKey:'synthetic'}:runtime})
      assert.deepEqual(Object.keys(command).sort(),['attemptId','bindingJson','conversationId','ticket','type','worldId'])
      return ok({worldId:'w',conversationId:'c',exchange:{attemptId:variant==='different-attempt'?'wrong':attemptId,
        body:variant==='oversize'?'X'.repeat(4097):'{}',contentType:'application/json'}})
    }})
    adapter.resume();assert.equal(await adapter.adopt('chat'),true)
    const read={type:'readNativeReplyProviderRuntime',...scope}
    const dispatch={type:'dispatchNativeReplyProviderFixture',...scope,attemptId,bindingJson:'{}'}
    await assert.rejects(adapter.execute('chat',{...dispatch,url:'https://p7-provider.invalid'}),/UNAVAILABLE/)
    assert.equal(calls,0)
    if(variant==='raw-key'){await assert.rejects(adapter.execute('chat',read),/UNAVAILABLE/);continue}
    assert.deepEqual((await adapter.execute('chat',read)).runtime,runtime)
    if(variant==='ok')assert.equal((await adapter.execute('chat',dispatch)).exchange.attemptId,attemptId)
    else await assert.rejects(adapter.execute('chat',dispatch),/UNAVAILABLE/)
    assert.equal(calls,2)
  }
})
