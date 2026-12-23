// Test APK only. The native worker owns a private unpublished SQLCipher target
// and an authenticated pinned legacy source. No passwords or raw SQL cross this interface.
import { sha256Text } from '../../../../src/shared/crypto/sha256Text.js'
import { migrateKanataSchema } from '../../../../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { createKanataSessionDataMigrator } from '../../../../src/features/chat/storage/sqlite/kanataDataMigrator.js'
import { createKanataNativeMigrationSource } from '../../../../src/features/chat/storage/sqlite/kanataNativeMigrationSource.js'

const call = (op, fields = {}) => {
  const response = JSON.parse(window.P7MigrationFixture.invoke(JSON.stringify({ op, ...fields })))
  if (response.ok !== true) throw Object.assign(new Error(response.code), { code: response.code })
  return response.value
}
const current = () => { call('current') }
const nativeSession = {
  async readHeader() { return call('header') },
  async readArchive(key) { return call('archive', { key }) },
  async verifyAll() { return call('verify-source') },
}
const pragmaQueries = new Map([
  ['PRAGMA user_version', 'SELECT user_version FROM pragma_user_version'],
  ['PRAGMA application_id', 'SELECT application_id FROM pragma_application_id'],
  ['PRAGMA foreign_keys', 'SELECT foreign_keys FROM pragma_foreign_keys'],
  ['PRAGMA foreign_key_check', 'SELECT * FROM pragma_foreign_key_check'],
  ['PRAGMA integrity_check', 'SELECT integrity_check FROM pragma_integrity_check'],
])
const operation = {
  async transaction(action) {
    call('begin')
    try {
      const result = await action({
        async query(sql, args = []) { return call('query', { id: sha256Text(pragmaQueries.get(sql) ?? sql), args }) },
        async execute(sql, args = []) { return call('execute', { id: sha256Text(sql), args }) },
      })
      call('commit')
      return result
    } catch (error) {
      try { call('rollback') } catch { /* Native close also rolls back. */ }
      throw error
    }
  },
}

async function migrate() {
  const header = JSON.parse((await nativeSession.readHeader()).json)
  const archiveCount = (header.messageArchives ?? []).reduce((sum, page) => sum + page.messages.length, 0)
  const messageCount = header.messages.length + archiveCount
  await migrateKanataSchema(operation)
  const source = createKanataNativeMigrationSource({ nativeSession, syntheticOnly: true, assertCurrent: current })
  const importer = createKanataSessionDataMigrator({ operation, source, syntheticOnly: true, assertCurrent: current, batchSize: 50 })
  call('arm-test-interruption')
  let interrupted = false
  try { await importer.migrate() } catch (error) { interrupted = error?.code === 'P7_MIGRATION_TEST_INTERRUPTION' }
  if (!interrupted) throw new Error('P7_MIGRATION_INTERRUPTION_NOT_OBSERVED')
  const rollback = call('rollback-proof')
  if (rollback.messages !== 0 || rollback.marks !== 0 || rollback.imported !== 0) throw new Error('P7_MIGRATION_PARTIAL_BATCH')
  const completed = await importer.migrate()
  const beforeRepeat = call('write-count')
  const repeated = await importer.migrate()
  if (completed.status !== 'complete' || repeated.status !== 'already-complete'
    || completed.counts.messages !== messageCount || completed.counts.archived_message_marks !== archiveCount
    || call('write-count') !== beforeRepeat) throw new Error('P7_MIGRATION_RESULT_MISMATCH')
  call('finish', { sourceFingerprint: completed.sourceFingerprint, counts: completed.counts,
    verifiedTableCount: completed.verifiedTableCount })
}

migrate().catch(error => {
  // Only a fixed, bounded code goes to instrumentation output.
  const code = typeof error?.code === 'string' && /^[A-Z0-9_]{1,96}$/.test(error.code) ? error.code : 'P7_MIGRATION_DEVICE_FAILED'
  try { call('fail', { code }) } catch { /* Driver will time out and refuse. */ }
})
