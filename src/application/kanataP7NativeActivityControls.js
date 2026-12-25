// @ts-check
// Signed native worker supplies trusted time and checks the session at every statement.
// Never pass a renderer-owned graph, SQL, schedules, provider or notification request.
import {createKanataAutonomyRepository,readActivityControl} from '../features/chat/storage/sqlite/kanataAutonomyRepository.js'
import {validId} from '../features/chat/storage/sqlite/kanataRepositoryValues.js'
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {{autonomyEnabled:boolean,proactiveEnabled:boolean}} ActorFlags */
/** @typedef {ActorFlags & {notificationsEnabled:boolean}} WorldFlags */
/** @typedef {{worldId:string,worldRevision:number,type:'world',flags:WorldFlags}|{worldId:string,worldRevision:number,type:'actor',actorId:string,actorRevision:number,flags:ActorFlags}} Request */
const refused=()=>Error('P7_ACTIVITY_CONTROL_REFUSED')
/** @param {unknown} ok */
const need=ok=>{if(!ok)throw refused()}
/** @param {unknown} v @param {string} keys */
const exact=(v,keys)=>!!v&&typeof v==='object'&&!Array.isArray(v)&&Object.keys(v).sort().join(',')===keys
/** @param {unknown} n */
const rev=n=>typeof n==='number'&&Number.isSafeInteger(n)&&n>=1&&n<Number.MAX_SAFE_INTEGER
/** @param {{request:Request,operation:Operation,assertOwner:()=>void,now:number}} input */
export async function runKanataP7NativeActivityControls({request,operation,assertOwner,now}){
  assertOwner()
  need(request&&validId(request.worldId)&&rev(request.worldRevision)&&Number.isSafeInteger(now)&&now>=0)
  if(request.type==='world')need(exact(request,'flags,type,worldId,worldRevision')
    &&exact(request.flags,'autonomyEnabled,notificationsEnabled,proactiveEnabled'))
  else need(request.type==='actor'&&exact(request,'actorId,actorRevision,flags,type,worldId,worldRevision')
    &&validId(request.actorId)&&rev(request.actorRevision)&&exact(request.flags,'autonomyEnabled,proactiveEnabled'))
  need(Object.values(request.flags).every(v=>typeof v==='boolean'))
  return operation.transaction(async tx=>{
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} */
    const guard={async query(sql,args){assertOwner();const value=await tx.query(sql,args);assertOwner();return value},
      async execute(sql,args){assertOwner();const value=await tx.execute(sql,args);assertOwner();return value}}
    /** @type {Operation} */
    const scoped={transaction:async action=>{assertOwner();const result=await action(guard);assertOwner();return result},health:()=>{throw refused()}}
    const repo=createKanataAutonomyRepository(scoped,{id:()=>{throw refused()},clock:()=>now})
    const before=await readActivityControl(guard,request.worldId,request.type==='actor'?request.actorId:undefined)
    need(before.world.worldRevision===request.worldRevision)
    if(request.type==='world'){
      const same=before.world.autonomyEnabled===request.flags.autonomyEnabled
        &&before.world.proactiveEnabled===request.flags.proactiveEnabled
        &&before.world.notificationsEnabled===request.flags.notificationsEnabled
      if(!same)await repo.setWorldActivityControl(request.worldId,request.worldRevision,request.flags,now)
      const after=await readActivityControl(guard,request.worldId)
      need(after.world.worldRevision===request.worldRevision+(same?0:1)
        &&after.world.autonomyEnabled===request.flags.autonomyEnabled
        &&after.world.proactiveEnabled===request.flags.proactiveEnabled
        &&after.world.notificationsEnabled===request.flags.notificationsEnabled)
      assertOwner();return {changed:!same,projection:after}
    }
    if(!before.actor||before.actor.revision!==request.actorRevision)throw refused()
    const after=await repo.setActorActivity(request.worldId,request.worldRevision,request.actorId,request.actorRevision,request.flags,now)
    assertOwner();return {changed:after.world.worldRevision!==before.world.worldRevision,projection:after}
  })
}
