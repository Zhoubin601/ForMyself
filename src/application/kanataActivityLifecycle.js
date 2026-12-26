// @ts-check
import {watch} from 'vue'
import {restoreState} from '../platform/storage/restoreState.js'
import {resolveKanataChatEntryIdentity} from '../platform/runtime/kanataEntryIdentity.js'
import {confirmLegacyChatStorage,isExactKanataP7Identity} from './kanataP7ProtectedChatRuntime.js'
/** @typedef {{tick:()=>Promise<void>,dispose:()=>void}} ActivityConsumer */
/** @typedef {{createActivityConsumer?:(guard:()=>void,onError?:()=>void)=>ActivityConsumer}} ActivityBinding */
/** @typedef {{isDataLoaded:boolean,bindings?:ActivityBinding|null}} ActivityStore */
/** Lazy protected composition participant. It never unlocks chat, reads private data while
 * locked, or keeps an AI worker alive after backgrounding. Each tick processes at most two
 * worlds and creates at most one bounded scene/contact per world.
 * @param {{auth:{sessionRevision:number,isLocked:boolean},access:{status:Record<string,string>,authenticated?:boolean,getRuntimeStore?:(id:string)=>Promise<unknown>},resolveIdentity?:()=>Promise<unknown>,settings:{warmHomeEnabled?:boolean},load?:()=>Promise<{snapshot:unknown,deferred?:{run:()=>Promise<unknown>,dispose:()=>void},world: {advance:(worldId:string)=>Promise<unknown>,dispose:()=>void},social:{run:(worldId:string)=>Promise<unknown>,dispose:()=>void},contact:{run:(worldId:string)=>Promise<unknown>,dispose:()=>void}}>,onError?:(code:string)=>void,visible?:()=>boolean}} adapters */
export function createKanataActivityLifecycle(adapters) {
  const visible=adapters.visible||(()=>typeof document==='undefined'||document.visibilityState!=='hidden')
  let active=true,disposed=false,busy=false,cursor=0,generation=0
  let timer=/** @type {ReturnType<typeof setInterval>|null} */(null),runtime=/** @type {Awaited<ReturnType<NonNullable<typeof adapters.load>>>|null} */(null)
  /** @type {{store:ActivityStore,binding:ActivityBinding,consumer:ActivityConsumer}|null} */
  let sqlite=null
  const resolveIdentity=adapters.resolveIdentity||resolveKanataChatEntryIdentity
  const ready=()=>!disposed&&active&&visible()&&!adapters.auth.isLocked&&adapters.access.status.chat==='ready'&&adapters.settings.warmHomeEnabled!==false&&!restoreState.blocked&&!restoreState.busy
  const release=()=>{generation++;sqlite?.consumer.dispose();sqlite=null;runtime?.world.dispose();runtime?.social.dispose();runtime?.contact.dispose();runtime?.deferred?.dispose();runtime=null}
  const load=adapters.load||(async()=>{
    if(!await confirmLegacyChatStorage(await resolveIdentity())||!ready())return null
    const [{useKanataStore},{createKanataWorldRuntime},{createKanataSocialRuntime},{createKanataContactRuntime},{createKanataDeferredRuntime}]=await Promise.all([import('../features/chat/kanataStore.js'),import('./kanataWorldRuntime.js'),import('./kanataSocialRuntime.js'),import('./kanataContactRuntime.js'),import('./kanataDeferredRuntime.js')])
    const store=useKanataStore()
    return{get snapshot(){return store.snapshot},world:createKanataWorldRuntime(),social:createKanataSocialRuntime(),contact:createKanataContactRuntime(),deferred:createKanataDeferredRuntime()}
  })
  const tick=async()=>{
    if(!ready()||busy)return
    busy=true;const owner=generation
    try{
      if(!adapters.load){
        const identity=await resolveIdentity()
        if(!ready()||owner!==generation)return
        if(isExactKanataP7Identity(identity)){
          if(runtime)release()
          if(!ready()||owner!==generation||adapters.access.authenticated!==true||!adapters.access.getRuntimeStore)return
          const store=/** @type {ActivityStore|null} */(await adapters.access.getRuntimeStore('chat'))
          if(!ready()||owner!==generation)return
          const binding=store?.bindings
          if(!store?.isDataLoaded||!binding?.createActivityConsumer){release();return}
          if(sqlite&&(sqlite.store!==store||sqlite.binding!==binding)){release();return}
          if(!sqlite){
            const guard=()=>{
              if(!ready()||owner!==generation||adapters.access.authenticated!==true
                ||!store.isDataLoaded||store.bindings!==binding)throw Error('KANATA_ACTIVITY_SESSION_CHANGED')
            }
            sqlite={store,binding,consumer:binding.createActivityConsumer(guard,()=>adapters.onError?.('KANATA_ACTIVITY_FAILED'))}
          }
          await sqlite.consumer.tick()
          return
        }
        if(sqlite){release();return}
        if(!await confirmLegacyChatStorage(identity)){release();return}
      }
      if(!ready()||owner!==generation)return
      const resolved=runtime||await load()
      if(!resolved)return
      if(!ready()||owner!==generation){resolved.world.dispose();resolved.social.dispose();resolved.contact.dispose();resolved.deferred?.dispose();return}
      runtime=resolved
      await resolved.deferred?.run()
      if(!ready()||owner!==generation)return
      const data=/** @type {import('../features/chat/domain/kanataTypes').KanataData|null} */(resolved.snapshot)
      const worlds=data?.worlds.filter(w=>!w.archived&&(w.autonomyEnabled||w.proactiveEnabled))||[]
      const start=cursor;if(worlds.length)cursor=(cursor+2)%worlds.length
      for(let n=0;n<Math.min(2,worlds.length);n++){
        if(!ready()||owner!==generation)break
        const world=worlds[(start+n)%worlds.length]
        try{
          if(world.autonomyEnabled){await resolved.world.advance(world.id);if(!ready()||owner!==generation)break;await resolved.social.run(world.id)}
          if(ready()&&owner===generation)await resolved.contact.run(world.id)
        }catch{if(ready())adapters.onError?.('KANATA_ACTIVITY_FAILED')}
      }
    }catch{if(ready())adapters.onError?.('KANATA_ACTIVITY_FAILED')}
    finally{busy=false}
  }
  /** @type {(()=>void)|null} */
  let stopWatch=null
  const visibilityChanged=()=>{if(!visible())release();else void tick()}
  const unsubscribe=()=>{
    stopWatch?.();stopWatch=null
    if(timer)clearInterval(timer);timer=null
    if(typeof document!=='undefined')document.removeEventListener('visibilitychange',visibilityChanged)
    release()
  }
  return{id:'kanata-activity',
    initialize:tick,
    subscribe(){
      stopWatch=watch(()=>[adapters.auth.sessionRevision,adapters.auth.isLocked,adapters.access.status.chat,adapters.settings.warmHomeEnabled,adapters.access.authenticated,restoreState.blocked,restoreState.busy],()=>{release();void tick()},{flush:'sync'})
      if(typeof document!=='undefined')document.addEventListener('visibilitychange',visibilityChanged)
      timer=setInterval(()=>{void tick()},30000)
      return unsubscribe
    },
    resume(){active=true;return tick()},
    flush(){active=false;release()},
    dispose(){disposed=true;unsubscribe()}
  }
}
