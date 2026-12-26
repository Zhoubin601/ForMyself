import test from 'node:test'
import assert from 'node:assert/strict'
import { DatabaseSync } from 'node:sqlite'
import { buildP7BootstrapPlan } from '../scripts/build-kanata-p7-bootstrap.mjs'
import { migrateKanataSchema } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'

test('P7 first-install plan matches the canonical migration from an empty SQLite database', async () => {
  const plan = buildP7BootstrapPlan()
  assert.equal(plan.format, 'kanata-p7-bootstrap-v1')
  const planned = new DatabaseSync(':memory:')
  const canonical = new DatabaseSync(':memory:')
  try {
    planned.exec('PRAGMA foreign_keys=ON')
    canonical.exec('PRAGMA foreign_keys=ON')
    planned.exec('BEGIN')
    for (const step of plan.migrations) {
      for (const sql of step.statements) planned.exec(sql)
      planned.prepare(plan.sql.insertJournal).run(step.version, step.name, step.checksum)
      planned.exec(step.setVersion)
    }
    planned.exec(plan.sql.setApplicationId)
    for (const step of plan.migrations) planned.prepare(plan.sql.insertTime).run(step.version, 7, 'js-wall-clock-utc-ms')
    planned.exec('COMMIT')
    await migrateKanataSchema({ transaction: async callback => {
      canonical.exec('BEGIN')
      try {
        const result = await callback({
          query: async sql => canonical.prepare(sql).all(),
          execute: async (sql, args = []) => canonical.prepare(sql).run(...args),
        })
        canonical.exec('COMMIT')
        return result
      } catch (error) {
        canonical.exec('ROLLBACK')
        throw error
      }
    } }, { now: () => 7 })
    for (const key of ['applicationId','version','objects','journal','times','foreignKeyCheck']) {
      assert.deepEqual(planned.prepare(plan.sql[key]).all(), canonical.prepare(plan.sql[key]).all())
    }
    const rows = planned.prepare(plan.sql.objects).all()
    assert.equal(plan.tableCount, rows.filter(row => row.type === 'table').length)
    assert.equal(planned.prepare('SELECT count(*) AS total FROM worlds').get().total, 0)
    planned.prepare(plan.sql.insertDataset).run('p7-synthetic-user')
    assert.equal(planned.prepare('SELECT user_id FROM dataset_metadata').get().user_id, 'p7-synthetic-user')
    assert.deepEqual(planned.prepare('PRAGMA integrity_check').get().integrity_check, 'ok')
  } finally { planned.close(); canonical.close() }
})

test('canonical app and signed rehearsal bootstrap build emits identical bounded schema-only bytes',async()=>{
  const {mkdtemp,readFile,rm}=await import('node:fs/promises')
  const {tmpdir}=await import('node:os')
  const {join}=await import('node:path')
  const {execFile}=await import('node:child_process')
  const {promisify}=await import('node:util')
  const root=await mkdtemp(join(tmpdir(),'p7-bootstrap-package-'))
  try{
    const app=join(root,'app'),test=join(root,'companion')
    await Promise.all([app,test].map(dest=>promisify(execFile)(process.execPath,['scripts/build-kanata-p7-bootstrap.mjs',dest])))
    const [own,companion]=await Promise.all([app,test].map(dest=>readFile(join(dest,'kanata-p7-bootstrap-v1.json'))))
    assert.ok(own.length>0&&own.length<=4*1024*1024)
    assert.deepEqual(own,companion)
    assert.deepEqual(JSON.parse(own.toString()),buildP7BootstrapPlan())
    assert.deepEqual(Object.keys(JSON.parse(own.toString())).sort(),['applicationId','expectedObjects','format','migrations','sql','tableCount','version'])
  }finally{await rm(root,{recursive:true,force:true})}
})
