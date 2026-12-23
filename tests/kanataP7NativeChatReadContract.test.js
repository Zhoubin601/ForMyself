import assert from 'node:assert/strict'
import test from 'node:test'
import { DatabaseSync } from 'node:sqlite'
import { createKanataP7NativeChatSession } from '../src/application/kanataP7NativeChatSession.js'
import { messageQueries } from '../src/features/chat/storage/sqlite/kanataRepositorySql.js'

// Exercise the existing catalog query on temporary SQLite. This is a
// transport-contract check only, not a native lease or SQLCipher test.
function fixture(t) {
  const db = new DatabaseSync(':memory:')
  t.after(() => db.close())
  db.exec(`
    CREATE TABLE messages (
      id TEXT NOT NULL, world_id TEXT NOT NULL, conversation_id TEXT NOT NULL,
      role TEXT, sender_type TEXT, sender_id TEXT, sender_name_snapshot TEXT, content TEXT,
      created_at INTEGER, revision INTEGER, status TEXT, turn_id TEXT, batch_id TEXT,
      deleted INTEGER, reply_to_message_id TEXT, reply_to_revision INTEGER,
      PRIMARY KEY (world_id, conversation_id, id)
    )
  `)
  const insert = db.prepare(`INSERT INTO messages VALUES (
    ?, ?, ?, 'user', 'user', 'fixture-user', 'Fixture', ?, ?, 1, 'complete', '', '', 0, NULL, NULL
  )`)
  const recent = db.prepare(messageQueries.recentTranscript)
  return {
    add: (...args) => insert.run(...args),
    read: ({ worldId, conversationId }, limit = 51) => recent.all(worldId, conversationId, limit),
  }
}

const scope = { worldId: 'alpha', conversationId: 'shared' }
const request = { ...scope, type: 'readConversation' }
function createReadFixture(read) {
  return createKanataP7NativeChatSession({
    async adopt() { return { state: 'READY', lease: 'synthetic-test-only', revision: 1 } },
    async execute({ command }) {
      const rows = read(command)
      return { state: 'OK', data: {
        worldId: command.worldId,
        conversationId: command.conversationId,
        messages: rows.map(row => ({ id: row.id, role: row.role, text: row.content })),
      } }
    },
  })
}

test('catalog recent transcript and typed renderer preserve composite scope and stable tie order', async t => {
  const catalog = fixture(t)
  catalog.add('a', 'alpha', 'shared', 'first on tie', 100)
  catalog.add('b', 'alpha', 'shared', 'second on tie', 100)
  catalog.add('b', 'beta', 'shared', 'other world', 110)
  catalog.add('a', 'alpha', 'other-conversation', 'other conversation', 120)
  const adapter = createReadFixture(command => catalog.read(command))
  adapter.resume()
  assert.equal(await adapter.adopt('chat'), true)
  const selected = await adapter.execute('chat', request)
  assert.deepEqual(selected.messages.map(m => [m.id, m.text]), [
    ['b', 'second on tie'], ['a', 'first on tie'],
  ])
  const other = await adapter.execute('chat', { ...request, worldId: 'beta' })
  assert.deepEqual(other.messages.map(m => m.text), ['other world'])
})

test('SQLite character truncation alone does not satisfy a UTF-16 renderer reply budget', async t => {
  const catalog = fixture(t)
  catalog.add('a', 'alpha', 'shared', '😀'.repeat(4500), 100)
  const [row] = catalog.read(scope)
  assert.equal(row.content_chunked, 1)
  assert.equal(Array.from(row.content).length, 4096)
  assert.equal(row.content.length, 8192)
  const adapter = createReadFixture(command => catalog.read(command))
  adapter.resume()
  assert.equal(await adapter.adopt('chat'), true)
  await assert.rejects(adapter.execute('chat', request), /P7_NATIVE_CHAT_UNAVAILABLE/)
})

test('renderer preserves explicit native truncation and omitted-row indications', async () => {
  const data = { ...scope, hasMore: true, messages: [{
    id: 'one', role: 'user', text: '😀'.repeat(2048), truncated: true,
  }] }
  const adapter = createKanataP7NativeChatSession({
    async adopt() { return { state: 'READY', lease: 'fixture', revision: 1 } },
    async execute() { return { state: 'OK', data } },
  })
  adapter.resume()
  assert.equal(await adapter.adopt('chat'), true)
  assert.deepEqual(await adapter.execute('chat', request), data)
  data.messages[0].truncated = false
  await assert.rejects(adapter.execute('chat', request), /P7_NATIVE_CHAT_UNAVAILABLE/)
})

test('duplicate message identities refuse the whole page rather than exposing ambiguous readback', async () => {
  const messages = [
    { id: 'same-id', role: 'user', text: 'synthetic original' },
    { id: 'same-id', role: 'user', text: 'different synthetic body' },
  ]
  let reads = 0
  const adapter = createKanataP7NativeChatSession({
    async adopt() { return { state: 'READY', lease: 'fixture', revision: 1 } },
    async execute() { reads++; return { state: 'OK', data: { ...scope, messages } } },
  })
  adapter.resume()
  assert.equal(await adapter.adopt('chat'), true)
  await assert.rejects(adapter.execute('chat', request), /P7_NATIVE_CHAT_UNAVAILABLE/)
  await assert.rejects(adapter.execute('chat', request), /P7_NATIVE_CHAT_UNAVAILABLE/)
  assert.equal(reads, 1)
})
