import { createHash } from 'node:crypto'
import { mkdir, writeFile } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import {
  KANATA_SCHEMA_APPLICATION_ID, KANATA_SCHEMA_MIGRATIONS, KANATA_SCHEMA_VERSION,
} from '../src/features/chat/storage/sqlite/kanataSchema.js'
import { KANATA_SCHEMA_SQL, kanataSchemaObjectsAt } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { worldWrites } from '../src/features/chat/storage/sqlite/kanataWorldRepository.js'

const digest = value => createHash('sha256').update(value, 'utf8').digest('hex')
const objects = version => kanataSchemaObjectsAt(version).map(({ name, type, sql }) => ({ name, type, sql }))

// Build-time canonical empty-schema plan, packaged in the app and signed QA companion. Do not include fixture records,
// a password, or any user/bridge-provided SQL in this asset.
export function buildP7BootstrapPlan() {
  const expected = objects(KANATA_SCHEMA_VERSION)
  const datasetWrites = worldWrites.filter(sql => sql.startsWith('INSERT INTO dataset_metadata('))
  if (datasetWrites.length !== 1) throw new Error('P7 canonical dataset initializer is ambiguous')
  return {
    format: 'kanata-p7-bootstrap-v1',
    applicationId: KANATA_SCHEMA_APPLICATION_ID,
    version: KANATA_SCHEMA_VERSION,
    sql: {
      setApplicationId: KANATA_SCHEMA_SQL.setApplicationId,
      applicationId: KANATA_SCHEMA_SQL.applicationId,
      version: KANATA_SCHEMA_SQL.version,
      foreignKeys: KANATA_SCHEMA_SQL.foreignKeys,
      objects: KANATA_SCHEMA_SQL.objects,
      journal: KANATA_SCHEMA_SQL.journal,
      times: KANATA_SCHEMA_SQL.times,
      insertJournal: KANATA_SCHEMA_SQL.insertJournal,
      insertTime: KANATA_SCHEMA_SQL.insertTime,
      insertDataset: datasetWrites[0],
      foreignKeyCheck: KANATA_SCHEMA_SQL.foreignKeyCheck,
    },
    migrations: KANATA_SCHEMA_MIGRATIONS.map(({ version, name, statements }) => ({
      version,
      name,
      statements: [...statements],
      setVersion: KANATA_SCHEMA_SQL.setVersion(version),
      checksum: digest(JSON.stringify([version, name, statements])),
    })),
    expectedObjects: expected,
    tableCount: expected.filter(object => object.type === 'table').length,
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const output = process.argv[2]
  if (!output) throw new Error('P7 bootstrap asset output directory required')
  await mkdir(output, { recursive: true })
  await writeFile(join(output, 'kanata-p7-bootstrap-v1.json'), JSON.stringify(buildP7BootstrapPlan()) + '\n', 'utf8')
}
