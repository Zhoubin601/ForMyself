import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { DatabaseSync } from 'node:sqlite'
import { createAndroidKanataSqliteDriver } from '../src/platform/storage/androidKanataSqliteDriver.js'
import { createKanataSqliteCandidate } from '../src/application/kanataSqliteCandidate.js'
import { restoreState } from '../src/platform/storage/restoreState.js'
import { useKanataMessageWindow } from '../src/features/chat/useKanataMessageWindow.js'

function harness(patch) {
  const calls = []
  const key = new Uint8Array(32).fill(7)
  const bridge = {
    async prepare() { return { token: 'challenge', salt: 'synthetic-salt' } },
    async unlock() { return { lease: 'lease' } },
    async completeOpen() {},
    async begin() { calls.push('begin'); return { transaction: 'transaction' } },
    async query() { calls.push('query'); return { rows: [] } },
    async execute() { calls.push('execute'); return { affectedRows: 1 } },
    async commit() { calls.push('commit') },
    async rollback() { calls.push('rollback') },
    async close() { calls.push('close') },
    ...patch,
  }
  const context = { sessionRevision: 1, ownerGeneration: 1, assertCurrent() {}, deriveKey: async () => key }
  const driver = createAndroidKanataSqliteDriver({ initialize: async () => {}, bridge })
  return { calls, key, bridge, context, driver }
}

test('releasing with a pending native query drops the result and forbids commit and reuse', async () => {
  let returnRows, queryStarted
  const started = new Promise(resolve => { queryStarted = resolve })
  const response = new Promise(resolve => { returnRows = resolve })
  const h = harness({ async query() { queryStarted(); return response } })
  const operation = await h.driver.open(h.context, { create: false })
  assert.equal(h.key.every(byte => byte === 0), true)
  const task = operation.transaction(tx => tx.query('scoped query'))
  const rejected = assert.rejects(task, /LEASE_REVOKED/)
  await started
  await h.driver.release()
  returnRows({ rows: [{ content: 'synthetic old generation' }] })
  await rejected
  assert.deepEqual(h.calls, ['begin', 'close'])
  await assert.rejects(operation.transaction(async () => undefined), /LEASE_REVOKED/)
})

test('a caught statement failure aborts the transaction and cannot be treated as success', async () => {
  const h = harness({ async execute() { throw Object.assign(new Error('sensitive-native-body'), { code: 'NOT_A_PUBLIC_CODE' }) } })
  const operation = await h.driver.open(h.context, { create: false })
  await assert.rejects(operation.transaction(async tx => {
    await assert.rejects(tx.execute('fixed write'), /^Error: KANATA_SQLITE_BRIDGE_FAILED$/)
    return true
  }), /TRANSACTION_FAILED/)
  assert.deepEqual(h.calls, ['begin', 'rollback'])
})

test('rollback failure poisons the driver even when close settles', async () => {
  const h = harness({ async rollback() { throw Error('native failure') } })
  const operation = await h.driver.open(h.context, { create: false })
  await assert.rejects(operation.transaction(async () => { throw Error('callback failed') }),
    failure => failure.code === 'KANATA_SQLITE_ROLLBACK_FAILED' && failure.rollbackFailed === true)
  assert.deepEqual(h.calls, ['begin', 'close'])
  await assert.rejects(h.driver.open(h.context, { create: false }), /LEASE_REVOKED/)
})

test('the candidate rejects recovery before the native open', async () => {
  let opened = false
  const candidate = createKanataSqliteCandidate({
    syntheticOnly: true,
    access: { runOperation: async (_modules, action) => action(undefined, 1) },
    auth: { isLocked: false, sessionRevision: 1 },
    bridge: { prepare: async () => { opened = true }, close: async () => {} },
  })
  try {
    restoreState.busy = true
    await assert.rejects(candidate.run({}, async () => {}), /STATE_UNKNOWN/)
    restoreState.blocked = true
    restoreState.busy = false
    await assert.rejects(candidate.run({}, async () => {}), /完整数据恢复尚未完成/)
    assert.equal(opened, false)
  } finally {
    restoreState.busy = restoreState.blocked = false
    await candidate.dispose()
  }
})

test('a late page and quote cannot repopulate the message window after switching scope', async () => {
  let resolveFirst, resolveQuote
  const first = new Promise(resolve => { resolveFirst = resolve })
  const quote = new Promise(resolve => { resolveQuote = resolve })
  const page = id => ({ messages: [{ id }], cursor: null, hasMore: false })
  const window = useKanataMessageWindow({
    owner: conversationId => ({ scope: { worldId: 'synthetic-world', conversationId }, assertOwner() {} }),
    read: (_owner, query) => query({
      recent: scope => scope.conversationId === 'first' ? first : Promise.resolve(page('new-scope')),
      quote: () => quote,
    }),
  })
  const pendingPage = window.activate('first')
  const pendingQuote = window.showQuote('old-scope')
  await window.activate('second')
  resolveFirst(page('old-scope'))
  resolveQuote({ id: 'old-scope', content: 'synthetic quote' })
  await Promise.all([pendingPage, pendingQuote])
  assert.deepEqual(window.messages.value, [{ id: 'new-scope' }])
  assert.equal(window.quote.value, null)
  window.reset()
  assert.deepEqual(window.messages.value, [])
})

test('native batch stays inside the existing transaction and preserves order', async () => {
  const parameters = [1, 'synthetic']
  const h = harness({
    async executeBatch(command) {
      h.calls.push('batch')
      assert.equal(command.lease, 'lease')
      assert.equal(command.transaction, 'transaction')
      assert.equal(command.sessionRevision, 1)
      assert.equal(command.ownerGeneration, 1)
      assert.deepEqual(command.statements.map(item => item.parameters), [parameters, [2]])
      assert.ok(command.statements.every(item => /^[a-f0-9]{64}$/.test(item.statement) && !('sql' in item)))
      assert.notEqual(command.statements[0].statement, command.statements[1].statement)
      return { applied: 2 }
    },
  })
  const operation = await h.driver.open(h.context, { create: false })
  const result = await operation.transaction(tx => tx.executeBatch([
    { sql: 'first fixed write', parameters }, { sql: 'second fixed write', parameters: [2] },
  ]))
  assert.deepEqual(result, { applied: 2 })
  assert.deepEqual(h.calls, ['begin', 'batch', 'commit'])
})

test('a native batch failure must roll back even if the caller catches it', async () => {
  const h = harness({ async executeBatch() {
    throw Object.assign(new Error('native batch rejected'), { code: 'KANATA_SQLITE_TRANSACTION_FAILED' })
  } })
  const operation = await h.driver.open(h.context, { create: false })
  await assert.rejects(operation.transaction(async tx => {
    await assert.rejects(tx.executeBatch([{ sql: 'fixed write', parameters: [1] }]), /TRANSACTION_FAILED/)
    return 'must not commit'
  }), /TRANSACTION_FAILED/)
  assert.deepEqual(h.calls, ['begin', 'rollback'])
})

test('a lost Android commit callback stays unconfirmed even after failed cleanup', async () => {
  let commits = 0
  const h = harness({
    async commit() { commits++; throw new Error('private transport detail') },
    async rollback() { throw new Error('transaction no longer available') },
  })
  const operation = await h.driver.open(h.context, { create: false })
  await assert.rejects(operation.transaction(tx => tx.execute('fixed write')), error => (
    error.code === 'KANATA_SQLITE_ROLLBACK_FAILED' && error.commitUnconfirmed === true
      && !error.message.includes('private')
  ))
  assert.equal(commits, 1)
  await assert.rejects(operation.transaction(tx => tx.execute('fixed write')), /LEASE_REVOKED/)
  assert.equal(commits, 1)
})

test('an explicitly rejected Android commit is not labeled unconfirmed', async () => {
  const h = harness({
    async commit() {
      throw Object.assign(new Error('rolled back'), { code: 'KANATA_SQLITE_TRANSACTION_FAILED' })
    },
  })
  const operation = await h.driver.open(h.context, { create: false })
  await assert.rejects(operation.transaction(tx => tx.execute('fixed write')), error => (
    error.code === 'KANATA_SQLITE_TRANSACTION_FAILED' && error.commitUnconfirmed !== true
  ))
})


test('independent SQLite readback distinguishes committed data from its lost Android callback', async t => {
  const dir = mkdtempSync(join(tmpdir(), 'kanata-lost-commit-'))
  const path = join(dir, 'fixture.db')
  const db = new DatabaseSync(path)
  t.after(() => { db.close(); rmSync(dir, { recursive: true, force: true }) })
  db.exec('CREATE TABLE chat_messages (id TEXT PRIMARY KEY, content TEXT NOT NULL)')
  const h = harness({
    async begin() { db.exec('BEGIN IMMEDIATE'); return { transaction: 'transaction' } },
    async execute() {
      const result = db.prepare('INSERT INTO chat_messages VALUES (?, ?)').run('msg-one', 'durable synthetic message')
      return { affectedRows: Number(result.changes) }
    },
    async commit() {
      db.exec('COMMIT')
      throw new Error('simulated lost result after real SQLite commit')
    },
    async rollback() {
      db.exec('ROLLBACK')
    },
  })
  const operation = await h.driver.open(h.context, { create: false })
  await assert.rejects(operation.transaction(tx => tx.execute('fixed write')), { commitUnconfirmed: true })
  const readback = new DatabaseSync(path, { readOnly: true })
  try {
    assert.deepEqual(readback.prepare('SELECT id, content FROM chat_messages').all().map(row => ({ ...row })),
      [{ id: 'msg-one', content: 'durable synthetic message' }])
  } finally { readback.close() }
})

test('protected open and health retain only a fixed bridge stage and reviewed native refusal code', async () => {
  for (const [method, stage, provided, expected] of [
    ['prepare', 'prepare', 'KANATA_SQLITE_PREFERENCES_BACKUP_PRESENT', 'KANATA_SQLITE_PREFERENCES_BACKUP_PRESENT'],
    ['unlock', 'unlock', 'KANATA_SQLITE_LEGACY_OR_ROTATION_PENDING', 'KANATA_SQLITE_LEGACY_OR_ROTATION_PENDING'],
    ['completeOpen', 'complete-open', 'UNKNOWN_PRIVATE_CODE', 'KANATA_SQLITE_BRIDGE_FAILED'],
    ['health', 'health', undefined, 'KANATA_SQLITE_BRIDGE_FAILED'],
  ]) {
    const h = harness({
      async [method]() { throw Object.assign(Error('private bridge diagnostic'), { code: provided }) },
    })
    const work = method === 'health'
      ? h.driver.open(h.context, { create: false }).then(op => op.health())
      : h.driver.open(h.context, { create: false })
    await assert.rejects(work, failure => (
      failure.code === expected && failure.message === expected
      && failure.bridgeStage === stage && failure.cause === undefined
    ))
  }
})
