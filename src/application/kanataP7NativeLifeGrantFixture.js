// @ts-check
// Signed, disposable permission rehearsal. No actual life-data reader, contact,
// notification or model invocation. All permission and binding computation is
// performed by the existing SQLite repositories and provenance checks.
import { createKanataAutonomyRepository } from '../features/chat/storage/sqlite/kanataAutonomyRepository.js'
import { createKanataRoleBindingRepository } from '../features/chat/storage/sqlite/kanataRoleBindingRepository.js'
import { createKanataMemoryRepository } from '../features/chat/storage/sqlite/kanataMemoryRepository.js'
import { assertActor, requireLifeSources } from '../features/chat/storage/sqlite/kanataProvenance.js'
import { validId } from '../features/chat/storage/sqlite/kanataRepositoryValues.js'

/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {import('../features/chat/domain/kanataTypes').LifeGrant} Grant */
/** @typedef {import('../features/chat/domain/kanataTypes').LifeSource} LifeSource */
/** @typedef {import('../features/chat/domain/kanataTypes').RoleBinding} Binding */
/** @typedef {{stage:'grant'|'revoke'|'additional'|'recurring'|'aggregate',copyId?:string,worldId:string,actorA:string,actorB:string,otherWorldId:string,otherActor:string,firstMemoryId:string,secondMemoryId:string}} Request */
/** @param {unknown} condition */
function need(condition){if(!condition)throw Error('P7_LIFE_GRANT_REFUSED')}
/** @param {()=>Promise<unknown>} work @param {string[]} codes */
async function denied(work,codes){
  try{await work()}catch(error){
    const e=/** @type {{code?:string,message?:string}} */(error)
    if(codes.includes(e.code??e.message??''))return
    throw error
  }
  throw Error('P7_LIFE_GRANT_REFUSED')
}
/** @param {Grant} grant @returns {LifeSource} */
function tag(grant){
  return {grantId:grant.id,revision:grant.revision,moduleId:grant.moduleId,instanceId:grant.instanceId,fingerprint:'a'.repeat(64)}
}
/** @param {Binding|null} actual @param {Binding} expected */
function same(actual,expected){return actual?.worldId===expected.worldId&&actual?.instanceId===expected.instanceId}
/** @param {{request:Request,operation:Operation,assertOwner:()=>void,tools:{id:()=>string,clock:()=>number}}} input */
export async function runKanataP7NativeLifeGrantFixture({request,operation,assertOwner,tools}){
  assertOwner()
  need(request&&Object.keys(request).sort().join(',')===((request.stage==='additional'||request.stage==='recurring'||request.stage==='aggregate')?
    'actorA,actorB,copyId,firstMemoryId,otherActor,otherWorldId,secondMemoryId,stage,worldId':
    'actorA,actorB,firstMemoryId,otherActor,otherWorldId,secondMemoryId,stage,worldId'))
  const {worldId,actorA,actorB,otherWorldId,otherActor,firstMemoryId,secondMemoryId,stage}=request
  need([worldId,actorA,actorB,otherWorldId,otherActor,firstMemoryId,secondMemoryId].every(validId)
    &&worldId!==otherWorldId&&new Set([actorA,actorB,otherActor]).size===3&&firstMemoryId!==secondMemoryId
    &&(stage==='grant'||stage==='revoke'||(stage==='additional'||stage==='recurring'||stage==='aggregate')&&validId(request.copyId)))
  return operation.transaction(async tx=>{
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} */
    const guarded={
      async query(sql,args){assertOwner();const result=await tx.query(sql,args);assertOwner();return result},
      async execute(sql,args){assertOwner();const result=await tx.execute(sql,args);assertOwner();return result},
    }
    /** @type {Operation} */
    const guardedOp={transaction:async action=>{assertOwner();const result=await action(guarded);assertOwner();return result},
      health:()=>{throw Error('P7_LIFE_GRANT_HEALTH_NOT_AVAILABLE')}}
    const grants=createKanataAutonomyRepository(guardedOp,tools)
    const bindings=createKanataRoleBindingRepository(guardedOp)
    const memories=createKanataMemoryRepository(guardedOp,tools.id)
    await assertActor(guarded,worldId,actorA);await assertActor(guarded,worldId,actorB);await assertActor(guarded,otherWorldId,otherActor)
    const a={worldId,instanceId:actorA},b={worldId,instanceId:actorB},c={worldId:otherWorldId,instanceId:otherActor}
    const readScope={...a,group:false},groupScope={...b,group:true,remember:true}
    const permission=(/** @type {Grant} */ g,/** @type {Parameters<typeof requireLifeSources>[2]} */ scope)=>requireLifeSources(guarded,[tag(g)],scope)
    const denyPermission=(/** @type {Grant} */ g,/** @type {Parameters<typeof requireLifeSources>[2]} */ scope)=>denied(()=>permission(g,scope),['KANATA_LIFE_PERMISSION_DENIED'])
    const denyMemory=(/** @type {()=>Promise<unknown>} */ work)=>denied(work,['KANATA_MEMORY_CONTEXT_DENIED','KANATA_LIFE_PERMISSION_DENIED'])
    const setA=async(/** @type {Pick<Grant,'read'|'remember'|'share'>} */ flags)=>{
      const old=await grants.getGrant(worldId,actorA,'todo')
      return grants.setGrant(worldId,actorA,'todo',old?.revision??null,flags)
    }
    const privateMemory=(/** @type {string} */ id,/** @type {Grant} */ grant)=>({
      id,worldId,ownerType:/** @type {const} */('character'),ownerId:actorA,layer:/** @type {const} */('L2'),
      key:'p7-life-proof:'+id,content:'P7 合成生活资料，不读取真实隐私',sourceRefs:[],status:/** @type {const} */('active'),
      revision:1,visibility:/** @type {const} */('private'),knownBy:[actorA],lifeSources:[tag(grant)],
    })
    const proveBindings=async()=>{
      const current=await bindings.read()
      need(same(current.global,a)&&same(current.modules.todo??null,b)&&same(current.modules.mood??null,(stage==='additional'||stage==='recurring'||stage==='aggregate')?a:c)
        &&Object.hasOwn(current.modules,'reports')&&(stage==='aggregate'?same(current.modules.reports??null,c):current.modules.reports===null)&&!Object.hasOwn(current.modules,'home')&&same(current.modules.weight??null,a)&&Object.hasOwn(current.modules,'savings')&&((stage==='additional'||stage==='recurring'||stage==='aggregate')?same(current.modules.savings??null,a):current.modules.savings===null))
      const home=await bindings.resolve('home'),todo=await bindings.resolve('todo'),mood=await bindings.resolve('mood'),reports=await bindings.resolve('reports'),weight=await bindings.resolve('weight'),savings=await bindings.resolve('savings')
      need(home.status==='ready'&&same(home.binding,a)&&todo.status==='ready'&&same(todo.binding,b)
        &&mood.status==='ready'&&same(mood.binding,(stage==='additional'||stage==='recurring'||stage==='aggregate')?a:c)&&(stage==='aggregate'?reports.status==='ready'&&same(reports.binding,c):reports.status==='unselected'&&reports.binding===null)&&weight.status==='ready'&&same(weight.binding,a)&&((stage==='additional'||stage==='recurring'||stage==='aggregate')?savings.status==='ready'&&same(savings.binding,a):savings.status==='unselected'&&savings.binding===null))
      const reminderGrant=await grants.getGrant(worldId,actorA,'weight')
      need(reminderGrant?.read&&!reminderGrant.remember&&!reminderGrant.share)
      if(stage==='additional'||stage==='recurring'||stage==='aggregate')for(const module of /** @type {const} */ (['mood','savings'])){
        const grant=await grants.getGrant(worldId,actorA,module)
        need(grant?.read&&!grant.remember&&!grant.share)
      }
      if(stage==='recurring'||stage==='aggregate'){
        const schedule=await bindings.resolve('schedule')
        need(schedule.status==='ready'&&same(schedule.binding,a)&&same(current.modules.schedule??null,a))
        const grant=await grants.getGrant(worldId,actorA,'schedule'),todoGrant=await grants.getGrant(worldId,actorB,'todo')
        need(grant?.read&&!grant.remember&&!grant.share&&todoGrant?.read&&todoGrant.remember&&todoGrant.share)
      }
      if(stage==='aggregate'){
        const homeGrant=await grants.getGrant(worldId,actorA,'home')
        const reportGrant=await grants.getGrant(otherWorldId,otherActor,'reports')
        const todoGrant=await grants.getGrant(otherWorldId,otherActor,'todo')
        need(homeGrant?.read&&!homeGrant.remember&&!homeGrant.share&&reportGrant?.read&&!reportGrant.remember&&!reportGrant.share&&todoGrant?.read)
        for(const module of /** @type {const} */ (['mood','weight','savings','schedule']))need(!(await grants.getGrant(otherWorldId,otherActor,module))?.read)
      }
      return current.revision
    }
    let copyId=null
    if(stage==='grant'){
      let binding=await bindings.read()
      binding=await bindings.set('global',a,binding.revision)
      binding=await bindings.set('todo',b,binding.revision)
      binding=await bindings.set('mood',c,binding.revision)
      binding=await bindings.set('reports',null,binding.revision)
      binding=await bindings.set('home','inherit',binding.revision)
      // Dedicated synthetic reminder grant. No life records or usage are written here.
      binding=await bindings.set('weight',a,binding.revision)
      binding=await bindings.set('savings',null,binding.revision)
      const oldWeight=await grants.getGrant(worldId,actorA,'weight')
      await grants.setGrant(worldId,actorA,'weight',oldWeight?.revision??null,{read:true,remember:false,share:false})
      await denied(()=>bindings.set('home',b,binding.revision-1),['KANATA_BINDING_REVISION_CONFLICT'])
      await denied(()=>bindings.set('todo',{worldId,instanceId:otherActor},binding.revision),['BINDING_UNAVAILABLE'])
      const oldB=await grants.getGrant(worldId,actorB,'todo')
      await grants.setGrant(worldId,actorB,'todo',oldB?.revision??null,{read:true,remember:true,share:true})
      let g=await setA({read:false,remember:true,share:true})
      await denyPermission(g,readScope)
      g=await setA({read:true,remember:false,share:false})
      await permission(g,readScope)
      await denyPermission(g,{...readScope,remember:true})
      await denyPermission(g,groupScope)
      await denyMemory(()=>memories.save(privateMemory(firstMemoryId,g),null))
      g=await setA({read:true,remember:true,share:false})
      await permission(g,{...readScope,remember:true})
      await denyPermission(g,groupScope)
      await denyPermission(g,{...c,group:false})
      const stored=await memories.save(privateMemory(firstMemoryId,g),null)
      need(stored.id===firstMemoryId&&stored.status==='active'&&stored.revision===1)
      need((await memories.readFor(a,firstMemoryId)).content==='P7 合成生活资料，不读取真实隐私')
      await denyMemory(()=>memories.share(a,firstMemoryId,actorB,tools.id()))
      await denyMemory(()=>memories.readFor(b,firstMemoryId))
    }else if(stage==='additional'){
      const initial=await grants.getGrant(worldId,actorA,'todo')
      need(initial&&!initial.read&&initial.remember&&initial.share)
      let current=await bindings.read()
      // The preceding fixture already proved cross-world mood binding and
      // explicit unselection. Only now elect both modules in this world.
      need(same(current.modules.mood??null,c)&&current.modules.savings===null&&same(current.modules.weight??null,a))
      for(const module of /** @type {const} */ (['mood','savings'])){
        current=await bindings.set(module,a,current.revision)
        const old=await grants.getGrant(worldId,actorA,module)
        const grant=await grants.setGrant(worldId,actorA,module,old?.revision??null,{read:true,remember:false,share:false})
        await permission(grant,readScope)
        await denyPermission(grant,{...readScope,remember:true})
        await denyPermission(grant,{...c,group:false})
      }
      copyId=request.copyId??null
      await denyMemory(()=>memories.readFor(a,firstMemoryId))
      await denyMemory(()=>memories.readFor(b,copyId??''))
    }else if(stage==='recurring'){
      const initial=await grants.getGrant(worldId,actorA,'todo')
      need(initial&&!initial.read&&initial.remember&&initial.share)
      let current=await bindings.read()
      need(same(current.modules.mood??null,a)&&same(current.modules.savings??null,a)&&same(current.modules.todo??null,b)
        &&!Object.hasOwn(current.modules,'schedule'))
      current=await bindings.set('schedule',a,current.revision)
      const old=await grants.getGrant(worldId,actorA,'schedule')
      const grant=await grants.setGrant(worldId,actorA,'schedule',old?.revision??null,{read:true,remember:false,share:false})
      await permission(grant,readScope);await denyPermission(grant,{...readScope,remember:true});await denyPermission(grant,{...c,group:false})
      const todo=await grants.getGrant(worldId,actorB,'todo')
      if(!todo)throw Error('P7_LIFE_GRANT_REFUSED')
      await permission(todo,{...b,group:false})
      await denyPermission(todo,{...a,group:false})
      copyId=request.copyId??null
      await denyMemory(()=>memories.readFor(a,firstMemoryId))
      await denyMemory(()=>memories.readFor(b,copyId??''))
    }else if(stage==='aggregate'){
      const initial=await grants.getGrant(worldId,actorA,'todo')
      need(initial&&!initial.read&&initial.remember&&initial.share)
      let current=await bindings.read()
      need(same(current.global,a)&&!Object.hasOwn(current.modules,'home')&&current.modules.reports===null&&same(current.modules.schedule??null,a))
      // Explicit report election in the other world. It receives its own
      // grants, never those belonging to home or the independently bound
      // todo actor. Leave the preceding role and history proofs intact.
      current=await bindings.set('reports',c,current.revision)
      for(const [module,role] of /** @type {const} */ ([['home',a],['reports',c],['todo',c]])){
        const old=await grants.getGrant(role.worldId,role.instanceId,module)
        // Existing todo authority remains intact: this read-only rehearsal
        // must not revoke prior remember/share or invalidate old memories.
        const grant=module==='todo'&&old?.read?old:
          await grants.setGrant(role.worldId,role.instanceId,module,old?.revision??null,{read:true,remember:false,share:false})
        await permission(grant,{...role,group:false})
        if(!grant.remember)await denyPermission(grant,{...role,group:false,remember:true})
        await denyPermission(grant,{...(role===a?c:a),group:false})
      }
      copyId=request.copyId??null
      await denyMemory(()=>memories.readFor(a,firstMemoryId))
      await denyMemory(()=>memories.readFor(b,copyId??''))
    }else{
      const initial=await grants.getGrant(worldId,actorA,'todo')
      if(!initial)throw Error('P7_LIFE_GRANT_REFUSED')
      need(initial.read&&initial.remember&&!initial.share)
      need((await memories.readFor(a,firstMemoryId)).content==='P7 合成生活资料，不读取真实隐私')
      const enabled=await setA({read:true,remember:true,share:true})
      need(enabled.id===initial.id&&enabled.revision===initial.revision+1)
      await denyPermission(initial,readScope)
      await denyMemory(()=>memories.readFor(a,firstMemoryId))
      await permission(enabled,groupScope)
      const stored=await memories.save(privateMemory(secondMemoryId,enabled),null)
      need(stored.id===secondMemoryId&&stored.status==='active')
      const share=await memories.share(a,secondMemoryId,actorB,tools.id())
      copyId=share.id
      const received=await memories.readFor(b,copyId)
      need(received.content==='P7 合成生活资料，不读取真实隐私'&&received.sharedFromId===secondMemoryId)
      const revoked=await setA({read:false,remember:true,share:true})
      need(revoked.id===enabled.id&&revoked.revision===enabled.revision+1)
      await denyPermission(revoked,readScope)
      await denyPermission(enabled,groupScope)
      await denyMemory(()=>memories.readFor(a,secondMemoryId))
      await denyMemory(()=>memories.readFor(b,copyId??''))
    }
    const roleRevision=await proveBindings()
    const grant=await grants.getGrant(worldId,actorA,'todo')
    if(!grant)throw Error('P7_LIFE_GRANT_REFUSED')
    assertOwner()
    return Object.freeze({worldId,stage,grantId:grant.id,grantRevision:grant.revision,roleRevision,firstMemoryId,secondMemoryId,copyId,
      read:grant.read,remember:grant.remember,share:grant.share,permissionChecks:true})
  })
}
