import assert from 'node:assert/strict'
import test from 'node:test'
import { createP7SendFixture } from '../scripts/build-kanata-p7-send-fixture.mjs'
import { kanataSqliteFixture } from './helpers/kanataSqliteFixture.js'
import { schemaHarness } from './helpers/kanataSqliteHarness.js'
import { growthSeedSql } from '../docs/qa/kanata-sqlite-m4/fixture.mjs'
import { migrateKanataSchema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { kanataSchemaAdapter } from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import { createKanataMessageRepository } from '../src/features/chat/storage/sqlite/kanataMessageRepository.js'

test('P7 100k diagnostic fixture selects the genuine protected repository bounded recent query', async t => {
  const { db, connection, close } = schemaHarness()
  t.after(close)
  const recipe = createP7SendFixture()
  const owner = 'p7-synthetic-host'
  const scope = { worldId: recipe.worldId, conversationId: recipe.conversationId }
  assert.equal(recipe.readQuery100k.sql, growthSeedSql)
  await migrateKanataSchema(kanataSchemaAdapter(connection))
  db.prepare('INSERT INTO dataset_metadata(singleton,user_id,data_version) VALUES(1,?,?)')
    .run(owner, kanataSqliteFixture().version)
  await connection.transaction(async tx => {
    for (const { sql, params } of recipe.commands) {
      await tx.execute(sql, params.map(value => value === '__P7_ACTIVE_DATASET_OWNER__' ? owner : value))
    }
    assert.equal(db.prepare(recipe.readQuery100k.sql).run(...recipe.readQuery100k.seedArgs).changes, 100000)
    const update = db.prepare('UPDATE messages SET content=?, revision=revision+1 WHERE world_id=? AND conversation_id=? AND id=?')
    for (const [n, marker] of [[1, 'P7_READ_QUERY_OLDEST'], [100000, 'P7_READ_QUERY_LATEST']]) {
      assert.equal(update.run(marker, scope.worldId, scope.conversationId, scope.conversationId + '-history-' + n).changes, 1)
    }
  })
  assert.deepEqual(db.prepare('PRAGMA foreign_key_check').all(), [])
  let maxRows = 0, queryCount = 0
  const readonly = {
    async transaction(run) {
      return run({ query: async (sql, bindings) => {
        assert.match(sql, /^SELECT|^WITH/)
        const result = db.prepare(sql).all(...bindings)
        queryCount++
        maxRows = Math.max(result.length, maxRows)
        return result
      } })
    },
  }
  const messages = createKanataMessageRepository(readonly, { clock: () => 1, id: () => 'synthetic-unused' })
  const count = () => db.prepare('SELECT count(*) AS n FROM messages').get().n
  assert.equal(count(), 100000)
  const page = await messages.recent(scope)
  assert.equal(page.messages.length, 50)
  assert.equal(page.messages[0].content, 'P7_READ_QUERY_LATEST')
  assert.equal(page.messages.at(-1).id, scope.conversationId + '-history-99951')
  assert.ok(!page.messages.some(m => m.content === 'P7_READ_QUERY_OLDEST'))
  assert.equal(queryCount, 1)
  assert.equal(maxRows, 51)
  assert.equal(count(), 100000)
})
