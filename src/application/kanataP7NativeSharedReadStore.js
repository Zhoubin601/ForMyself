import { shallowReactive } from 'vue'
import { createKanataP7NativeChatSession } from './kanataP7NativeChatSession.js'

const denied=()=>Object.assign(Error('P7_SHARED_NATIVE_READ_UNAVAILABLE'),{code:'P7_SHARED_NATIVE_READ_UNAVAILABLE'})
const validId=value=>typeof value==='string'&&value.length>0&&value.length<=128
const pageCursor=value=>value===null||value===undefined?{}:{cursor:value}

/**
 * Candidate adapter for the existing shared product SQLite view. Native owns
 * the actual password prompt and scope receipt; no old Auth, SQL key, write
 * authority or provider is available here. It does not register any plugin.
 */
export function createKanataP7NativeSharedReadStore(transport){
  if(typeof transport?.adopt!=='function'||typeof transport.execute!=='function'||typeof transport.revoke!=='function')throw denied()
  const store=shallowReactive({isDataLoaded:false,bindings:null,foreground:false,unlocking:false,revoked:false})
  let disposed=false,owner={},adopting=null,queue=Promise.resolve(),retiring=Promise.resolve()
  const session=createKanataP7NativeChatSession({
    async adopt(){await retiring;return transport.adopt()},
    execute:input=>transport.execute(input),
  })
  const current=token=>!disposed&&store.foreground&&owner===token
  function retire(){
    owner={};store.isDataLoaded=false;store.bindings=null;store.unlocking=false
    adopting=null;queue=Promise.resolve();session.suspend()
    // Preserve drain order even if a previously mounted native view existed.
    retiring=retiring.catch(()=>{}).then(()=>transport.revoke())
    void retiring.catch(()=>{})
    return retiring
  }
  // A new renderer never inherits a lease from a prior document.
  retire()
  function resetLifecycle(active){
    if(disposed)return
    store.foreground=active===true
    store.revoked=false
    retire()
    if(store.foreground)session.resume()
  }
  function lock(){
    if(disposed)return retiring
    const revoked=retire()
    if(store.foreground)session.resume()
    return revoked
  }
  function bindingsFor(token){
    function request(command,guard){
      if(typeof guard!=='function')return Promise.reject(denied())
      const usable=()=>current(token)&&store.isDataLoaded
      const check=()=>{if(!usable())throw denied();guard()}
      const operation=queue.catch(()=>{}).then(async()=>{
        // Stale UI selection is rejected before dispatch but does not revoke
        // an otherwise valid native session.
        check()
        let value
        try{value=await session.execute('chat',command)}
        catch(error){if(usable()){lock();store.revoked=true}throw error}
        check()
        return value
      })
      queue=operation.catch(()=>{})
      return operation
    }
    return Object.freeze({
      world:Object.freeze({
        async listWorlds(cursor,guard){
          const page=await request({type:'listWorlds',...pageCursor(cursor)},guard)
          return {entries:page.entries,cursor:page.cursor??null}
        },
        select(worldId){
          if(!validId(worldId))throw denied()
          return Object.freeze({
            async list(collection,cursor,guard){
              if(collection!=='conversations')throw denied()
              const page=await request({type:'listConversations',worldId,...pageCursor(cursor)},guard)
              return {entries:page.entries,cursor:page.cursor??null}
            },
          })
        },
      }),
      async readRecent(scope,guard){
        if(!validId(scope?.worldId)||!validId(scope?.conversationId))throw denied()
        const page=await request({type:'readConversation',worldId:scope.worldId,conversationId:scope.conversationId},guard)
        return {messages:page.messages.map(row=>({id:row.id,role:row.role,content:row.text,...(row.truncated&&{truncated:true})})),hasMore:page.hasMore===true}
      },
    })
  }
  return Object.freeze({
    store,
    setForeground(active){if(!disposed&&store.foreground!==(active===true))resetLifecycle(active)},
    resetLifecycle,lock,
    async unlock(){
      if(disposed||!store.foreground)return false
      if(store.isDataLoaded)return true
      if(adopting)return adopting
      const token=owner
      store.unlocking=true;store.revoked=false
      const work=Promise.resolve().then(async()=>{
        // Retiring failure does not permit a newer adopt, and there is no
        // automatic retry after an interrupted native operation.
        await retiring
        if(!current(token))return false
        const ready=await session.adopt('chat')
        if(!current(token)||!ready)return false
        store.bindings=bindingsFor(token)
        store.isDataLoaded=true
        return true
      }).catch(()=>false).finally(()=>{
        if(current(token)){adopting=null;store.unlocking=false}
      })
      adopting=work
      return work
    },
    dispose(){if(!disposed){disposed=true;store.foreground=false;retire();session.dispose()}},
  })
}
