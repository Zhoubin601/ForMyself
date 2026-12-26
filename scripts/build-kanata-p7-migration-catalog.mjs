// Canonical fixed schema/business migration IDs. No fixture input, vault,
// generated credentials, user archive, or migration authority.
import { createHash } from 'node:crypto'
import { mkdir, writeFile } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { fixedMigrationStatements } from './kanata-p7-legacy-migration-catalog.mjs'
import { KANATA_MIGRATION_TABLES } from '../src/features/chat/storage/sqlite/kanataDataMigrationRows.js'
import { KANATA_SCHEMA_SQL as schema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { KANATA_SCHEMA_MIGRATIONS } from '../src/features/chat/storage/sqlite/kanataSchema.js'

const nativeReads = new Map([
  ['PRAGMA user_version','SELECT user_version FROM pragma_user_version'],
  ['PRAGMA application_id','SELECT application_id FROM pragma_application_id'],
  ['PRAGMA foreign_keys','SELECT foreign_keys FROM pragma_foreign_keys'],
  ['PRAGMA foreign_key_check','SELECT * FROM pragma_foreign_key_check'],
  ['PRAGMA integrity_check','SELECT integrity_check FROM pragma_integrity_check'],
])
const hash = sql => createHash('sha256').update(sql,'utf8').digest('hex')

export function buildP7MigrationCatalog(){
  const fixed = fixedMigrationStatements(KANATA_MIGRATION_TABLES)
  const entries = {}
  const add = (mode,statements)=>{
    for(const sql of statements){
      const id=hash(sql)
      const tokens=sql.match(/'(?:''|[^'])*'|"(?:""|[^"])*"|\?/g)??[]
      const entry={mode,sql,arity:tokens.filter(token=>token==='?').length}
      if(entries[id]&&JSON.stringify(entries[id])!==JSON.stringify(entry))throw Error('P7_MIGRATION_CATALOG_CONFLICT')
      entries[id]=entry
    }
  }
  add('query',[...fixed.queries,...[
    schema.version,schema.foreignKeys,schema.applicationId,schema.objects,schema.journal,schema.times,schema.foreignKeyCheck,
  ].map(sql=>nativeReads.get(sql)??sql)])
  add('write',[...fixed.writes,schema.insertJournal,schema.insertTime])
  add('ddl',[schema.setApplicationId,...KANATA_SCHEMA_MIGRATIONS.flatMap(m=>[...m.statements,schema.setVersion(m.version)])])
  return {format:'p7-legacy-migration-catalog-v1',entries,expectedCounts:Object.fromEntries(KANATA_MIGRATION_TABLES.map(table=>[table,0]))}
}

if(process.argv[1]&&resolve(process.argv[1])===fileURLToPath(import.meta.url)){
  if(!process.argv[2])throw Error('P7_MIGRATION_CATALOG_OUTPUT_REQUIRED')
  await mkdir(process.argv[2],{recursive:true})
  await writeFile(join(process.argv[2],'kanata-p7-legacy-migration-catalog.json'),JSON.stringify(buildP7MigrationCatalog())+'\n','utf8')
}
