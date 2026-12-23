import assert from 'node:assert/strict'
import { DatabaseSync } from 'node:sqlite'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { createHash } from 'node:crypto'
import { createKanataNativeMigrationSource } from '../src/features/chat/storage/sqlite/kanataNativeMigrationSource.js'
import { createKanataSessionDataMigrator } from '../src/features/chat/storage/sqlite/kanataDataMigrator.js'
import { migrateKanataSchema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { decryptPassphraseAes } from '../src/shared/crypto/passphraseAes.js'
import { nativeQuery } from '../docs/qa/kanata-sqlite-m5/fixture.mjs'

/** Build-time host-only check of the exact packaged fixture and fixed commands.
 * Android still separately verifies native Auth, SQLCipher, and cold readback. */
export async function verifyP7MigrationCatalog(output) {
  const read = file => JSON.parse(readFileSync(join(output, file), 'utf8'))
  const catalog = read('kanata-p7-legacy-migration-catalog.json')
  const hash = sql => createHash('sha256').update(sql).digest('hex')
  for (const suffix of ['', '-105']) {
    const fixture = read('kanata-p7-legacy-migration-v1' + suffix + '.json')
    const password = '字🙂-test-only'
    const json = decryptPassphraseAes(fixture.primary, password)
    const nativeSession = {
      async readHeader() {
        return { primaryFingerprint: fixture.primaryHash, dataset: fixture.dataset,
          version: fixture.version, archiveCount: fixture.archivePages.length, json }
      },
      async readArchive(key) {
        const page = fixture.archivePages.find(page => page.key === key)
        assert.ok(page)
        return { primaryFingerprint: fixture.primaryHash, key,
          json: decryptPassphraseAes(page.wire, password) }
      },
      async verifyAll() {
        return { primaryFingerprint: fixture.primaryHash, archiveCount: fixture.archivePages.length }
      },
    }
    const current = () => {}
    const source = createKanataNativeMigrationSource({
      nativeSession, assertCurrent: current, syntheticOnly: true,
    })
    const db = new DatabaseSync(':memory:')
    const seen = new Set()
    try {
      db.exec('PRAGMA foreign_keys=ON')
      const operation = {
        async transaction(action) {
          db.exec('BEGIN IMMEDIATE')
          try {
            const result = await action({
              async query(sql, args = []) {
                const native = nativeQuery(sql)
                const entry = catalog.entries[hash(native)]
                assert.equal(entry?.mode, 'query', sql)
                assert.equal(entry.arity, args.length, sql)
                seen.add(native)
                return db.prepare(sql).all(...args)
              },
              async execute(sql, args = []) {
                const entry = catalog.entries[hash(sql)]
                assert.ok(entry && ['write', 'ddl'].includes(entry.mode), sql)
                assert.equal(entry.arity, args.length, sql)
                seen.add(sql)
                return { affectedRows: Number(db.prepare(sql).run(...args).changes) }
              },
            })
            db.exec('COMMIT')
            return result
          } catch (error) {
            db.exec('ROLLBACK')
            throw error
          }
        },
      }
      await migrateKanataSchema(operation)
      const importer = createKanataSessionDataMigrator({
        operation, source, syntheticOnly: true, assertCurrent: current,
      })
      const result = await importer.migrate()
      assert.equal(result.status, 'complete')
      assert.equal(result.counts.messages, fixture.active + fixture.archived)
      assert.equal((await importer.migrate()).status, 'already-complete')
      for (const [table, count] of Object.entries(result.counts)) {
        assert.ok(Object.hasOwn(catalog.expectedCounts, table))
        assert.equal(db.prepare('SELECT count(*) AS n FROM ' + table).get().n, count)
      }
      if (suffix) {
        const optional = { memory_links: 2, relationship_events: 1, task_social_participants: 2 }
        for (const [table, count] of Object.entries(optional)) {
          assert.equal(result.counts[table], count, table)
        }
        assert.equal(db.prepare('SELECT replaces_event_id FROM world_events WHERE id=?')
          .get('migration-event-replacement').replaces_event_id, 'event-one')
      }
      console.log('PASS catalog-backed M5 import', fixture.active + fixture.archived,
        'messages; commands', seen.size, 'optional', result.counts.memory_links,
        result.counts.relationship_events, result.counts.task_social_participants)
    } finally {
      db.close()
    }
  }
}
