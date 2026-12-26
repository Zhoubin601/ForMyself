import test from 'node:test'
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { buildP7MigrationCatalog } from '../scripts/build-kanata-p7-migration-catalog.mjs'
import { KANATA_MIGRATION_TABLES } from '../src/features/chat/storage/sqlite/kanataDataMigrationRows.js'
import { m5Catalog } from '../docs/qa/kanata-sqlite-m5/catalog.mjs'

const hash=sql=>createHash('sha256').update(sql,'utf8').digest('hex')

test('app-owned migration catalog stays fixed, complete, and independent of fixture records',async()=>{
  const plan=buildP7MigrationCatalog()
  assert.deepEqual(Object.keys(plan).sort(),['entries','expectedCounts','format'])
  assert.equal(plan.format,'p7-legacy-migration-catalog-v1')
  assert.deepEqual(Object.keys(plan.expectedCounts).sort(),[...KANATA_MIGRATION_TABLES].sort())
  assert.ok(Object.values(plan.expectedCounts).every(n=>n===0))
  for(const [id,e] of Object.entries(plan.entries)){
    assert.equal(id,hash(e.sql))
    assert.ok(['query','write','ddl'].includes(e.mode))
    assert.equal(e.arity,(e.sql.match(/'(?:''|[^'])*'|"(?:""|[^"])*"|\?/g)??[]).filter(v=>v==='?').length)
  }
  const m5=await m5Catalog()
  for(const [mode,statements] of [['query',m5.queries],['write',m5.writes]]){
    for(const sql of statements)assert.equal(plan.entries[hash(sql)]?.mode,mode,sql)
  }
  const bytes=Buffer.from(JSON.stringify(plan)+'\n')
  assert.ok(bytes.length>0&&bytes.length<=512*1024)
  assert.equal(bytes.includes('字🙂-test-only'),false)
  assert.equal(bytes.includes('rotation-fixture-only'),false)
})

test('canonical migration catalog CLI matches pure builder bytes and companion generation',async()=>{
  const {mkdtemp,readFile,rm}=await import('node:fs/promises')
  const {tmpdir}=await import('node:os')
  const {join}=await import('node:path')
  const {execFile}=await import('node:child_process')
  const {promisify}=await import('node:util')
  const root=await mkdtemp(join(tmpdir(),'p7-canonical-migration-'))
  try{
    const dirs=[join(root,'app'),join(root,'companion')]
    for(const dir of dirs)await promisify(execFile)(process.execPath,['scripts/build-kanata-p7-migration-catalog.mjs',dir])
    const [own,other]=await Promise.all(dirs.map(dir=>readFile(join(dir,'kanata-p7-legacy-migration-catalog.json'))))
    assert.deepEqual(own,other)
    assert.deepEqual(JSON.parse(own.toString()),buildP7MigrationCatalog())
  }finally{await rm(root,{recursive:true,force:true})}
})
