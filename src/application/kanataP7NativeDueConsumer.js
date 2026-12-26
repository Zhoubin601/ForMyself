// @ts-check
// Test-only signed rehearsal orchestration. Native SQLite owns due time, claim,
// source, lease, and commits. No second native session or provider.
import {runKanataP7NativeDeferredReply,runKanataP7NativeDeferredGroupReply} from './kanataP7NativeFullReply.js'
/** @typedef {Pick<Parameters<typeof runKanataP7NativeDeferredReply>[0],'execute'|'complete'|'completeForPrepared'>} ReplyDependencies */
/** @typedef {{worldId:string,conversationId:string}} Scope */
/** @param {ReplyDependencies & {selected:(scope:Scope)=>boolean}} options */
export function createKanataP7NativeDueConsumer({execute,complete,completeForPrepared,selected}){
  /** @type {Scope|null} */
  let cursor=null
  let running=false
  return {
    reset(){cursor=null},
    /** @param {{signal:AbortSignal,current:()=>boolean,beforeCommit:(scope:Scope)=>void,onVerified:(scope:Scope)=>void,afterVerified?:(scope:Scope&{sourceId:string})=>Promise<void>}} owner */
    async run({signal,current,beforeCommit,onVerified,afterVerified}){
      if(running)return {succeeded:0,failed:0}
      running=true
      let succeeded=0,failed=0
      const assertCurrent=()=>{if(signal.aborted||!current())throw Error('P7_NATIVE_DUE_OWNER_CHANGED')}
      /** @param {unknown} command */
      const call=async command=>{
        assertCurrent()
        const result=await execute('chat',command)
        assertCurrent();return result
      }
      try{
        const page=await call({type:'listDueDeferredScopes',...(cursor&&{cursorWorldId:cursor.worldId,cursorConversationId:cursor.conversationId})})
        if(!Array.isArray(page.entries)||page.entries.length>2)throw Error('P7_NATIVE_DUE_SCOPE_REFUSED')
        cursor=page.cursor??null
        for(const item of page.entries){
          assertCurrent()
          const scope={worldId:item.worldId,conversationId:item.conversationId}
          if(selected(scope))continue // existing exact selected timer owns it
          const task=await call({type:'inspectDeferredReply',...scope})
          if(task.status!=='pending')continue // inspect also expires old running lease
          const capability=await call({type:'inspectConversationKind',...scope})
          if(!['private','group'].includes(capability.kind))throw Error('P7_NATIVE_DUE_SCOPE_REFUSED')
          const group=capability.kind==='group'
          const response=await (group?runKanataP7NativeDeferredGroupReply:runKanataP7NativeDeferredReply)({
            execute,complete,...(completeForPrepared&&{completeForPrepared}),scope:{...scope,sourceId:task.sourceId},signal,current,
            beforeCommit:()=>beforeCommit(scope),onReceipt:()=>{},
          })
          assertCurrent()
          if(response.state==='not-ready')continue
          if(response.state==='failed'&&group)await call({type:'readConversation',...scope})
          const after=await call({type:'inspectDeferredReply',...scope})
          const expected=response.state==='failed'?'failed':'succeeded'
          if(after.status!==expected||after.sourceId!==task.sourceId||response.state==='complete'&&(!('verified' in response)||!response.verified))
            throw Error('P7_NATIVE_DEFERRED_READBACK_REQUIRED')
          if(response.state==='failed')failed++;else succeeded++
          onVerified(scope)
          if(response.state==='complete'&&afterVerified){await afterVerified({...scope,sourceId:task.sourceId});assertCurrent()}
        }
        return {succeeded,failed}
      }finally{running=false}
    },
  }
}
