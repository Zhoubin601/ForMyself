import test from 'node:test'
import assert from 'node:assert/strict'
import { createKanataP7NativeChatSession } from '../src/application/kanataP7NativeChatSession.js'

const read = { type: 'readConversation', worldId: 'world-1', conversationId: 'shared-conversation' }
const send = { type: 'sendMessage', worldId: 'world-1', conversationId: 'shared-conversation', text: 'synthetic' }
const live = (revision = 1) => ({ state: 'READY', lease: `fixture-${revision}`, revision })
const ok = data => ({ state: 'OK', data })
function deferred() {
  let resolve
  const promise = new Promise(done => { resolve = done })
  return { promise, resolve }
}

test('initial lifecycle, exact chat-only receipt and restricted commands', async () => {
  const seen = []
  const adapter = createKanataP7NativeChatSession({
    async adopt(...args) { seen.push(args); return live() },
    async execute(scope) { seen.push(scope); return ok(['fixture']) },
  })
  assert.equal(await adapter.adopt('chat'), false)
  adapter.resume()
  assert.equal(await adapter.adopt('passwords'), false)
  await assert.rejects(adapter.execute('chat', read), /UNAVAILABLE/)
  assert.equal(await adapter.adopt('chat'), true)
  assert.deepEqual(await adapter.execute('chat', read), ['fixture'])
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
    async execute({ session }) { return ok(session.revision) },
  })
  adapter.resume()
  const stale = adapter.adopt('chat')
  adapter.suspend()
  adapter.resume()
  const recent = adapter.adopt('chat')
  newer.resolve(live(2))
  assert.equal(await recent, true)
  older.resolve(live(1))
  assert.equal(await stale, false)
  assert.equal(await adapter.execute('chat', read), 2)
})

test('in-flight write and read crossing lifecycle are withheld without trashing fresh receipt', async () => {
  const lateRead = deferred(), lateWrite = deferred()
  let revision = 0
  const adapter = createKanataP7NativeChatSession({
    async adopt() { return live(++revision) },
    async execute({ session, command }) {
      return session.revision === 1
        ? command.type === 'sendMessage' ? lateWrite.promise : lateRead.promise
        : ok(session.revision)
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
  assert.equal(await adapter.execute('chat', read), 2)
  adapter.dispose()
  adapter.resume()
  assert.equal(await adapter.adopt('chat'), false)
  await assert.rejects(adapter.execute('chat', read), /UNAVAILABLE/)
})

test('identical conversation IDs across worlds retain distinct composite scope', async () => {
  const commands = []
  const adapter = createKanataP7NativeChatSession({
    async adopt() { return live() },
    async execute({ command }) { commands.push(command); return ok(command.worldId) },
  })
  adapter.resume()
  assert.equal(await adapter.adopt('chat'), true)
  assert.equal(await adapter.execute('chat', read), 'world-1')
  assert.equal(await adapter.execute('chat', { ...read, worldId: 'world-2' }), 'world-2')
  assert.deepEqual(commands, [read, { ...read, worldId: 'world-2' }])
})
