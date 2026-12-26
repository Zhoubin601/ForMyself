import test from 'node:test'
import assert from 'node:assert/strict'
import {mkdtemp,readFile,rm} from 'node:fs/promises'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {execFileSync} from 'node:child_process'
import {createHash} from 'node:crypto'

test('app-owned migration code builds deterministic bounded code only, with manifest',async()=>{
  const dir=await mkdtemp(join(tmpdir(),'p7-app-migration-'))
  try{
    for(const name of ['first','second'])execFileSync(process.execPath,['scripts/build-kanata-app-legacy-migration-driver.mjs',join(dir,name)])
    const first=await readFile(join(dir,'first','kanata-app-legacy-migration-driver.js'))
    const second=await readFile(join(dir,'second','kanata-app-legacy-migration-driver.js'))
    assert.deepEqual(first,second);assert.ok(first.length>0&&first.length<=2*1024*1024)
    const digest=createHash('sha256').update(first).digest('hex')+'\n'
    assert.equal(await readFile(join(dir,'first','kanata-app-legacy-migration-driver.sha256'),'ascii'),digest)
    const source=first.toString('utf8')
    assert.match(source,/KanataAppLegacyMigration/)
    for(const prohibited of ['P7MigrationFixture','arm-test-interruption','kanata-p7-legacy-migration-v1-105','synthetic-only-password','P7_DYNAMIC_MIGRATION_OK'])assert.equal(source.includes(prohibited),false)
  }finally{await rm(dir,{recursive:true,force:true})}
})
