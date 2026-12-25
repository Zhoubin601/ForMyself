import test from 'node:test'
import assert from 'node:assert/strict'
import {DatabaseSync} from 'node:sqlite'
import {migrateKanataSchema} from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import {kanataSchemaAdapter} from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import {createKanataRoleBindingRepository} from '../src/features/chat/storage/sqlite/kanataRoleBindingRepository.js'
import {createKanataAutonomyRepository} from '../src/features/chat/storage/sqlite/kanataAutonomyRepository.js'
import {lifeBindingProjectionSql,readLifeBindingProjection,readAggregateLifeSourceProjection} from '../src/features/chat/storage/sqlite/kanataLifeBindingProjection.js'
import {kanataSqliteFixture,kanataFixtureCommands} from './helpers/kanataSqliteFixture.js'

test('aggregate source lookup uses the exact same elected role rather than a separately selected module role',async t=>{
  const db=new DatabaseSync(':memory:');t.after(()=>db.close());db.exec('PRAGMA foreign_keys=ON')
  const trace=[]
  const operation={async transaction(action){
    db.exec('BEGIN IMMEDIATE');try{
      const result=await action({
        async query(sql,args=[]){if(sql===lifeBindingProjectionSql)trace.push(args);return db.prepare(sql).all(...args)},
        async execute(sql,args=[]){return {affectedRows:Number(db.prepare(sql).run(...args).changes)}},
      });db.exec('COMMIT');return result
    }catch(e){db.exec('ROLLBACK');throw e}
  }}
  await migrateKanataSchema(kanataSchemaAdapter(operation))
  const fixture=kanataSqliteFixture()
  await operation.transaction(async tx=>{for(const {sql,parameters} of kanataFixtureCommands(fixture))await tx.execute(sql,parameters)})
  const A={worldId:fixture.worlds[0].id,instanceId:fixture.instances.find(a=>a.worldId===fixture.worlds[0].id).id}
  const C={worldId:fixture.worlds[1].id,instanceId:fixture.instances.find(a=>a.worldId===fixture.worlds[1].id).id}
  let seq=0
  const bindings=createKanataRoleBindingRepository(operation),grants=createKanataAutonomyRepository(operation,{id:()=>`aggregate-${++seq}`,clock:()=>1000})
  const bind=async(module,role)=>bindings.set(module,role,(await bindings.read()).revision)
  const grant=async(module,role,read=true)=>grants.setGrant(role.worldId,role.instanceId,module,(await grants.getGrant(role.worldId,role.instanceId,module))?.revision??null,{read,remember:false,share:false})
  await bind('global',A);await bind('home','inherit');await bind('reports',C)
  await bind('mood',C);await bind('todo',C)
  await grant('home',A);await grant('reports',C)
  await grant('mood',A);await grant('mood',C,false)
  await grant('todo',A,false);await grant('todo',C)
  const read=module=>operation.transaction(tx=>readLifeBindingProjection(tx,module))
  const source=(anchor,module)=>operation.transaction(tx=>readAggregateLifeSourceProjection(tx,anchor,module))
  const home=await read('home'),reports=await read('reports')
  assert.equal(home.status,'ready');assert.equal(reports.status,'ready')
  const individual=await read('todo');assert.equal(individual.role.worldId,C.worldId);assert.equal(individual.status,'ready')
  trace.length=0
  const homeTodo=await source(home,'todo')
  assert.deepEqual([homeTodo.role.worldId,homeTodo.role.instanceId], [A.worldId,A.instanceId])
  assert.equal(homeTodo.status,'permission-required');assert.equal(homeTodo.read,false);assert(!Object.hasOwn(homeTodo,'speechStyle'))
  assert.deepEqual(trace,[['home','home'],['home','todo'],['home','home']])
  const homeMood=await source(home,'mood');assert.equal(homeMood.role.worldId,A.worldId);assert.equal(homeMood.status,'ready')
  const reportsTodo=await source(reports,'todo');assert.equal(reportsTodo.role.worldId,C.worldId);assert.equal(reportsTodo.status,'ready')
  assert.equal((await source(reports,'mood')).status,'permission-required')
  await assert.rejects(source(home,'reports'),/KANATA_BINDING_SCOPE_INVALID/)
  await bind('home',C);await bind('home','inherit') // same visible actor, different global binding revision
  trace.length=0;await assert.rejects(source(home,'mood'),/LIFE_PERMISSION_REVISED/)
  assert.deepEqual(trace,[['home','home']]) // no module read under old anchor
  const current=await read('home')
  await grant('home',A,false)
  trace.length=0;await assert.rejects(source(current,'mood'),/LIFE_PERMISSION_REVISED/)
  assert.deepEqual(trace,[['home','home']])
  await bind('reports',null);assert.equal((await read('reports')).status,'unselected')
  await assert.rejects(source(reports,'todo'),/LIFE_PERMISSION_REVISED/)
})
