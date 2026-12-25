// @ts-check
// Resolve the current protected chat participant before constructing a life
// consumer. An ordinary page never imports an independent legacy store just
// because it has no injected candidate.
import {watch} from 'vue'
import {useAuthStore} from '../stores/auth.js'
import {useProtectedAccessStore} from '../stores/protectedAccess.js'
import {resolveKanataChatEntryIdentity} from '../platform/runtime/kanataEntryIdentity.js'
import {confirmLegacyMigrationStorage} from './kanataP7ProtectedChatRuntime.js'
import {restoreState} from '../platform/storage/restoreState.js'

/** @typedef {import('../features/chat/domain/kanataTypes').LifeModule} Module */
/** @typedef {{status:string,text:string,speakerName?:string,sessionRevision?:number,bindingFingerprint?:string}} LifeReply */
/** @typedef {{request:(module:Module,task:string,options?:import('./kanataRoleReminder.js').LifeRequestOptions)=>Promise<LifeReply>,cancel:()=>void,isCurrent:(revision:number)=>boolean,dispose:()=>void}} Consumer */
/** @typedef {{store:object,binding:object|null,token:number,revision:number,runtime:Consumer}} Bound */

const createLegacy=async (/** @type {Parameters<typeof import('./kanataLifeCompanion.js').createKanataLifeCompanion>[0]} */ options)=>
  (await import('./kanataLifeCompanion.js')).createKanataLifeCompanion(options)
const fail=()=>Object.assign(Error('LIFE_ROUTE_UNAVAILABLE'),{code:'LIFE_ROUTE_UNAVAILABLE'})
/**
 * @param {{
 * auth?:Pick<ReturnType<typeof useAuthStore>,'isLocked'|'sessionRevision'>,
 * access?:Pick<ReturnType<typeof useProtectedAccessStore>,'authenticated'|'status'|'ensureModule'|'getRuntimeStore'|'runOperation'>,
 * resolveIdentity?:()=>Promise<unknown>,
 * confirmLegacy?:typeof confirmLegacyMigrationStorage,
 * makeLegacy?:typeof createLegacy,
 * onRelease?:()=>void,
 * }} [options]
 */
export function createRoutedKanataLifeCompanion({
  auth=useAuthStore(),access=useProtectedAccessStore(),resolveIdentity=resolveKanataChatEntryIdentity,
  confirmLegacy=confirmLegacyMigrationStorage,makeLegacy=createLegacy,onRelease=()=>{},
}={}){
  let disposed=false,epoch=0,busy=0
  /** @type {Bound|null} */
  let bound=null
  const usable=()=>!disposed&&!auth.isLocked&&!restoreState.blocked&&!restoreState.busy&&access.authenticated&&access.status.chat==='ready'
  const release=()=>{
    epoch++;busy=0
    const current=bound;bound=null
    if(current){current.runtime.cancel();current.runtime.dispose()}
    onRelease()
  }
  const stop=watch(()=>[auth.sessionRevision,auth.isLocked,access.authenticated,access.status.chat,restoreState.blocked,restoreState.busy],
    ()=>{if(bound&&(!usable()||auth.sessionRevision!==bound.revision))release()},{flush:'sync'})

  /** @param {Module} moduleId @param {string} task @param {import('./kanataRoleReminder.js').LifeRequestOptions} [options] */
  const request=async(moduleId,task,options={})=>{
    if(disposed||busy)throw fail()
    // A request re-verifies the exact route even when a prior consumer was
    // cached by the ordinary page. No old consumer survives a new admission.
    if(bound)release()
    const token=++epoch;busy=token
    const isLive=()=>!disposed&&epoch===token
    try{
      if(restoreState.blocked||restoreState.busy)throw fail()
      if(!usable()){
        if(!options.allowPrompt)return {status:'requires-unlock',text:''}
        if(!await access.ensureModule('chat'))return {status:'cancelled',text:''}
      }
      if(!isLive()||!usable())throw fail()
      const revision=auth.sessionRevision
      const store=await access.getRuntimeStore('chat')
      if(!isLive()||!usable()||auth.sessionRevision!==revision||!store?.isDataLoaded)throw fail()
      // The presence of a SQLite binding is a route marker even if it is
      // currently null or incomplete. Never dispatch to legacy in that case.
      const sqlite='bindings' in store
      const binding=sqlite?store.bindings:null
      const current=()=>isLive()&&usable()&&auth.sessionRevision===revision&&store.isDataLoaded
        &&(!sqlite||binding!==null&&binding!==undefined&&store.bindings===binding)
      const assertAuthority=async()=>{
        if(!current()||await access.getRuntimeStore('chat')!==store||!current())throw fail()
        if(!sqlite){
          const identity=await resolveIdentity()
          if(!current()||await confirmLegacy(identity)!==true||!current())throw fail()
        }
      }
      await assertAuthority()
      const clear=()=>{if(bound?.token===token)release()}
      /** @type {Consumer} */
      let runtime
      if(sqlite){
        if(typeof binding?.createLifeCompanion!=='function')throw fail()
        runtime=binding.createLifeCompanion({onRelease:clear})
      }else{
        if(!store.snapshot||typeof store.update!=='function')throw fail()
        runtime=await makeLegacy({store,auth:/** @type {ReturnType<typeof useAuthStore>} */(auth),
          access:/** @type {ReturnType<typeof useProtectedAccessStore>} */(access),onRelease:clear,assertAuthority})
      }
      if(!current()){runtime.dispose();throw fail()}
      bound={store,binding,token,revision,runtime}
      // The only authentication dialogue was the explicit ensureModule
      // above. A life consumer cannot acquire another route/session on retry.
      const result=await runtime.request(moduleId,task,options.mode?{allowPrompt:false,mode:options.mode,expectedFingerprint:options.expectedFingerprint}:{allowPrompt:false})
      await assertAuthority()
      if(bound?.runtime!==runtime)throw fail()
      return result
    }catch(error){if(epoch===token)release();throw error}
    finally{if(busy===token)busy=0}
  }

  return {
    request,
    cancel:release,
    isCurrent:(/** @type {number} */ revision)=>Boolean(bound&&usable()&&bound.revision===revision
      &&auth.sessionRevision===revision&&(!bound.binding||/** @type {any} */(bound.store).bindings===bound.binding)
      &&bound.runtime.isCurrent(revision)),
    dispose(){if(disposed)return;disposed=true;stop();release()},
  }
}
