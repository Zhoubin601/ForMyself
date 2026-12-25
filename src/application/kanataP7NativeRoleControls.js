// @ts-check
// Signed ordinary role controls use the existing real SQLite repositories.
// The native worker supplies the exact current binding/actor proof for grant
// edits; the renderer is never allowed to supply a grant's owner.
import {createKanataRoleBindingRepository} from '../features/chat/storage/sqlite/kanataRoleBindingRepository.js'
import {createKanataAutonomyRepository} from '../features/chat/storage/sqlite/kanataAutonomyRepository.js'
import {readLifeBindingProjection} from '../features/chat/storage/sqlite/kanataLifeBindingProjection.js'
import {assertActor} from '../features/chat/storage/sqlite/kanataProvenance.js'
import {validId} from '../features/chat/storage/sqlite/kanataRepositoryValues.js'
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {import('../features/chat/domain/kanataTypes').LifeModule} Module */
/** @typedef {{worldId:string,instanceId:string}} Actor */
/** @typedef {{read:boolean,remember:boolean,share:boolean}} Flags */
/** @typedef {{type:'binding',moduleId:Module,bindingRevision:number,selection:'inherit'|'none'|Actor}|{type:'grant',moduleId:Module,bindingRevision:number,grantRevision:number,actor:Actor,flags:Flags}} Request */
const modules=new Set(['home','mood','weight','savings','schedule','todo','reports'])
const refused=()=>Error('P7_ROLE_CONTROL_REFUSED')
/** @param {unknown} ok */
function need(ok){if(!ok)throw refused()}
/** @param {unknown} n */
function rev(n){return typeof n==='number'&&Number.isSafeInteger(n)&&n>=0&&n<Number.MAX_SAFE_INTEGER}
/** @param {unknown} value @param {string} names */
function exact(value,names){return !!value&&typeof value==='object'&&!Array.isArray(value)&&Object.keys(value).sort().join(',')===names}
/** @param {Actor} a */
function actor(a){return exact(a,'instanceId,worldId')&&validId(a.worldId)&&validId(a.instanceId)}
/** @param {unknown} a @param {Actor} b */
function same(a,b){const v=/** @type {Actor} */(a);return !!v&&v.worldId===b.worldId&&v.instanceId===b.instanceId}
/** @param {Awaited<ReturnType<typeof readLifeBindingProjection>>} result */
function safe(result){
  const base={moduleId:result.moduleId,source:result.source,bindingRevision:result.bindingRevision,status:result.status}
  return 'role' in result?{...base,role:result.role,read:result.read,remember:result.remember,share:result.share,grantRevision:result.grantRevision}:base
}
/** @param {{request:Request,operation:Operation,assertOwner:()=>void,tools:{id:()=>string,clock:()=>number}}} input */
export async function runKanataP7NativeRoleControls({request,operation,assertOwner,tools}){
  assertOwner()
  need(request&&modules.has(request.moduleId)&&rev(request.bindingRevision))
  if(request.type==='binding')need(exact(request,'bindingRevision,moduleId,selection,type')
    &&(request.selection==='none'||request.selection==='inherit'||actor(request.selection)))
  else need(request.type==='grant'&&exact(request,'actor,bindingRevision,flags,grantRevision,moduleId,type')
    &&actor(request.actor)&&rev(request.grantRevision)&&exact(request.flags,'read,remember,share')
    &&Object.values(request.flags).every(value=>typeof value==='boolean'))
  return operation.transaction(async tx=>{
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} */
    const guarded={async query(sql,args){assertOwner();const value=await tx.query(sql,args);assertOwner();return value},
      async execute(sql,args){assertOwner();const value=await tx.execute(sql,args);assertOwner();return value}}
    /** @type {Operation} */
    const scoped={transaction:async callback=>{assertOwner();const value=await callback(guarded);assertOwner();return value},
      health:()=>{throw refused()}}
    const bindings=createKanataRoleBindingRepository(scoped),grants=createKanataAutonomyRepository(scoped,tools)
    const before=await readLifeBindingProjection(guarded,request.moduleId)
    need(before.bindingRevision===request.bindingRevision)
    if(request.type==='binding'){
      if(typeof request.selection==='object')await assertActor(guarded,request.selection.worldId,request.selection.instanceId)
      const changed=await bindings.set(request.moduleId,request.selection==='none'?null:request.selection,request.bindingRevision)
      need(changed.revision===request.bindingRevision+1)
      const after=await readLifeBindingProjection(guarded,request.moduleId)
      need(after.bindingRevision===changed.revision)
      if(request.selection==='none')need(after.status==='unselected'&&after.source==='module')
      else if(request.selection==='inherit')need(!Object.hasOwn(changed.modules,request.moduleId)&&after.source!=='module')
      else need(after.source==='module'&&'role' in after&&same(after.role,request.selection))
      assertOwner();return {changed:true,projection:safe(after)}
    }
    if(!('role' in before)||!same(before.role,request.actor)||before.grantRevision!==request.grantRevision)throw refused()
    await assertActor(guarded,request.actor.worldId,request.actor.instanceId)
    const previous=await grants.getGrant(request.actor.worldId,request.actor.instanceId,request.moduleId)
    need((previous?.revision??0)===request.grantRevision)
    const sameFlags=!!previous&&previous.read===request.flags.read&&previous.remember===request.flags.remember&&previous.share===request.flags.share
    const grant=await grants.setGrant(request.actor.worldId,request.actor.instanceId,request.moduleId,previous?.revision??null,request.flags)
    const after=await readLifeBindingProjection(guarded,request.moduleId)
    need('role' in after&&same(after.role,request.actor)&&after.bindingRevision===request.bindingRevision
      &&after.grantRevision===grant.revision&&grant.revision===request.grantRevision+(sameFlags?0:1)
      &&after.read===request.flags.read&&after.remember===request.flags.remember&&after.share===request.flags.share)
    assertOwner();return {changed:!sameFlags,projection:safe(after)}
  })
}
