import { shallowReactive } from 'vue'
import { createKanataP7NativeChatSession } from './kanataP7NativeChatSession.js'
import { runKanataP7NativeFullReply,runKanataP7NativeGroupReply } from './kanataP7NativeFullReply.js'
import {createKanataP7NativeDueConsumer} from './kanataP7NativeDueConsumer.js'
import {runKanataP7NativePostReplyOrganizers} from './kanataP7NativePostReplyOrganizers.js'

const denied=()=>Object.assign(Error('P7_SHARED_NATIVE_READ_UNAVAILABLE'),{code:'P7_SHARED_NATIVE_READ_UNAVAILABLE'})
const validId=value=>typeof value==='string'&&value.length>0&&value.length<=128
const pageCursor=value=>value===null||value===undefined?{}:{cursor:value}
const uuid4=value=>typeof value==='string'&&/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(value)
const uncertain=id=>Object.assign(Error('P7_NATIVE_CHAT_SEND_UNCONFIRMED'),{commitUnconfirmed:true,...(id&&{pendingMessageId:id})})
const validHint=x=>x&&typeof x==='object'&&!Array.isArray(x)&&Object.keys(x).sort().join(',')==='conversationId,messageId,worldId'
  &&validId(x.worldId)&&validId(x.conversationId)&&uuid4(x.messageId)
const sameHint=(a,b)=>validHint(a)&&validHint(b)&&a.worldId===b.worldId&&a.conversationId===b.conversationId&&a.messageId===b.messageId

/**
 * Candidate adapter for the existing shared product SQLite view. Native owns
 * the actual password prompt and scope receipt; no old Auth, SQL key, write
 * authority or provider is available here. It does not register any plugin.
 */
export function createKanataP7NativeSharedReadStore(transport,{sourceWriteCandidate=false,completeForPrepared=null,productPreset=false}={}){
  if(typeof transport?.adopt!=='function'||typeof transport.execute!=='function'||typeof transport.revoke!=='function')throw denied()
  const store=shallowReactive({isDataLoaded:false,bindings:null,foreground:false,unlocking:false,revoked:false,
    pendingSource:null,hintBlocked:false,sendInProgress:false,dueEnabled:false,dueVersion:0,interactiveBusy:false,organizerNotice:'',sourceWriteCandidate:sourceWriteCandidate===true})
  function clearHint(hint){
    if(!sameHint(store.pendingSource,hint))throw denied()
    // The native authenticated inspect operation already cleared its
    // durable journal only after finding the exact source in the active DB.
    store.pendingSource=null
  }
  let disposed=false,owner={},adopting=null,queue=Promise.resolve(),retiring=Promise.resolve(),inspectPending=null
  let dueTimer=null,dueAbort=null,dueActive=false
  function stopDue(){store.dueEnabled=false;if(dueTimer!==null){clearTimeout(dueTimer);dueTimer=null}dueAbort?.abort();dueAbort=null}
  const session=createKanataP7NativeChatSession({
    async adopt(){await retiring;return transport.adopt()},
    execute:input=>transport.execute(input),
  })
  const current=token=>!disposed&&store.foreground&&owner===token
  function retire(){
    stopDue()
    owner={};store.isDataLoaded=false;store.bindings=null;store.unlocking=false;store.sendInProgress=false;store.interactiveBusy=false
    adopting=null;inspectPending=null;queue=Promise.resolve();session.suspend()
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
    function request(command,guard,markDispatched){
      if(typeof guard!=='function')return Promise.reject(denied())
      const usable=()=>current(token)&&store.isDataLoaded
      const check=()=>{if(!usable())throw denied();guard()}
      const operation=queue.catch(()=>{}).then(async()=>{
        // Stale UI selection is rejected before dispatch but does not revoke
        // an otherwise valid native session.
        check()
        let value
        try{markDispatched?.();value=await session.execute('chat',command)}
        catch(error){if(usable()){lock();store.revoked=true}throw error}
        check()
        return value
      })
      queue=operation.catch(()=>{})
      return operation
    }
    const base={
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
    }
    if(productPreset===true){
      base.inspectDefaultPreset=guard=>request({type:'inspectDefaultPreset'},guard)
      base.initializeDefaultPreset=guard=>request({type:'initializeDefaultPreset'},guard)
      // Native catalog-backed directory mutations. The caller gets validated
      // bounded receipts; creation never retries an ambiguous response.
      const settingsKinds=new Set(['inspectLifeBinding','setLifeBinding','setLifeGrant','listActors','listWorlds',
        'inspectUsageTotals','runProductLifeInsight','runProductRuleWorld','runActualSocialWorld','runActualOrganizer','inspectWorldActivity','inspectActorActivity','setWorldActivity','setActorActivity',
        'inspectWorldPolicy','setWorldPolicy','listActorSchedules','inspectActorSchedule','createActorSchedule','editActorSchedule',
        'deleteActorSchedule','listWorldActivity','inspectPrivateActivityScene','inspectGroupActivityLink','previewCandidateEvent',
        'confirmCandidateEvent','cancelCandidateEvent','inspectCandidateEventOutcome','previewWorldEventReview','nextWorldEventReview',
        'confirmWorldEventReview','cancelWorldEventReview','inspectWorldEventReviewOutcome','listMemoryCandidates','previewMemoryCandidate',
        'nextMemoryCandidate','confirmMemoryCandidate','cancelMemoryCandidate','inspectMemoryCandidateOutcome'])
      base.settings=Object.freeze({stopForeground:()=>lock(),execute:(command,guard)=>{
        if(!settingsKinds.has(command?.type))return Promise.reject(denied())
        return request(command,guard)
      }})
      base.messageControls=Object.freeze({
        inspect:(scope,messageId,guard)=>request({type:'inspectMessageRevision',...scope,messageId},guard),
        revise:(scope,messageId,expectedRevision,content,guard)=>request({type:'reviseMessage',...scope,messageId,expectedRevision,content},guard),
        remove:(scope,messageId,expectedRevision,guard)=>request({type:'deleteMessage',...scope,messageId,expectedRevision},guard),
        kind:(scope,guard)=>request({type:'inspectConversationKind',...scope},guard),
        inspectGroup:(scope,guard)=>request({type:'inspectGroupLimits',...scope},guard),
        setGroup:(scope,expectedRevision,maxSpeakers,maxMessages,guard)=>request({type:'setGroupLimits',...scope,expectedRevision,maxSpeakers,maxMessages},guard),
        inspectTiming:(scope,guard)=>request({type:'inspectReplyTiming',...scope},guard),
        setTiming:(scope,expectedRevision,enabled,waitMs,guard)=>request({type:'setReplyTiming',...scope,expectedRevision,enabled,waitMs},guard),
        inspectDeferred:(scope,guard)=>request({type:'inspectDeferredReply',...scope},guard),
        cancelDeferred:(scope,sourceId,guard)=>request({type:'cancelDeferredReply',...scope,sourceId},guard),
        listActors:(worldId,cursor,guard)=>request({type:'listActors',worldId,...pageCursor(cursor)},guard),
        organize:(scope,instanceId,kind,guard)=>{
          if(!['summary','memory'].includes(kind))return Promise.reject(denied())
          return request({type:'runActualOrganizer',...scope,instanceId,kind},guard)
        },
      })
      base.directory=Object.freeze({
        createWorld:(title,guard)=>request({type:'createWorld',title},guard),
        inspectWorld:(worldId,guard)=>request({type:'inspectWorldTitle',worldId},guard),
        inspectConversation:(worldId,conversationId,guard)=>request({type:'inspectConversationTitle',worldId,conversationId},guard),
        renameWorld:(worldId,title,expectedRevision,guard)=>request({type:'renameWorld',worldId,title,expectedRevision},guard),
        renameConversation:(worldId,conversationId,title,expectedRevision,guard)=>request({type:'renameConversation',worldId,conversationId,title,expectedRevision},guard),
        listCards:(cursor,guard)=>request({type:'listCards',...pageCursor(cursor)},guard),
        listActors:(worldId,cursor,guard)=>request({type:'listActors',worldId,...pageCursor(cursor)},guard),
        attachCard:(worldId,cardId,versionId,guard)=>request({type:'attachCard',worldId,cardId,versionId},guard),
        createGroup:(worldId,title,actorIds,guard)=>request({type:'createGroup',worldId,title,actorIds},guard),
      })
    }
    async function afterReplyOrganizers(execute,scope,current){
      if(productPreset!==true||!current())return
      try{
        const result=await runKanataP7NativePostReplyOrganizers({execute,scope,current})
        if(current())store.organizerNotice=result.failed?'回复已保存；整理未全部成功，原文仍保留。':''
      }catch{
        // The source/reply was already independently verified. Never report
        // it as an ambiguous send or replay it for organizer failure.
        if(store.foreground&&!disposed)store.organizerNotice='回复已保存；整理结果未确认，请重新解锁核对。'
        if(current())void lock()
      }
    }
    if(productPreset===true&&typeof completeForPrepared==='function'){
      const ready=()=>current(token)&&store.isDataLoaded&&store.dueEnabled&&dueAbort!==null&&!dueAbort.signal.aborted
      const guard=()=>{if(!ready())throw denied()}
      const execute=(module,command)=>{if(module!=='chat')throw denied();return request(command,guard)}
      const consumer=createKanataP7NativeDueConsumer({execute,complete:()=>Promise.reject(denied()),selected:()=>false,
        completeForPrepared:prepared=>completeForPrepared({execute,worldId:prepared.worldId,conversationId:prepared.conversationId,ticket:prepared.ticket,current:ready})})
      async function dueTick(){
        if(!ready())return
        if(!store.sendInProgress&&!store.interactiveBusy&&!store.pendingSource&&!store.hintBlocked){
          dueActive=true;store.sendInProgress=true
          try{
            const result=await consumer.run({signal:dueAbort.signal,current:ready,beforeCommit:guard,onVerified:()=>{store.dueVersion++},afterVerified:scope=>afterReplyOrganizers(execute,scope,ready)})
            guard();if(result.succeeded||result.failed)store.dueVersion++
          }catch{if(ready()){stopDue();lock();store.revoked=true}return}
          finally{dueActive=false;if(current(token))store.sendInProgress=false}
        }
        if(ready())dueTimer=setTimeout(dueTick,2000)
      }
      base.due=Object.freeze({
        setInteractiveBusy(value){if(current(token)&&typeof value==='boolean')store.interactiveBusy=value},
        start(){if(!current(token)||!store.isDataLoaded||store.dueEnabled)return;dueAbort=new AbortController();store.dueEnabled=true;dueTimer=setTimeout(dueTick,0)},
        stop(){const active=dueActive;stopDue();consumer.reset();if(active)return lock()},
      })
    }
    if(sourceWriteCandidate===true){
      let active=null,operation=null
      const live=()=>current(token)&&store.isDataLoaded
      inspectPending=async()=>{
        const hint=store.pendingSource
        if(!hint||store.hintBlocked||!live())return false
        const guard=()=>{if(!live()||!sameHint(store.pendingSource,hint))throw denied()}
        try{
          const proof=await request({type:'inspectSourceSend',...hint},guard)
          guard()
          if(proof.status!=='present')return false
          clearHint(hint);if(productPreset===true)base.due?.start();return true
        }catch{return false}
      }
      base.chat=Object.freeze({
        activate(scope){
          if(scope!==null&&(!validId(scope?.worldId)||!validId(scope?.conversationId)))throw denied()
          const next=scope===null?null:Object.freeze({worldId:scope.worldId,conversationId:scope.conversationId})
          if(active?.worldId===next?.worldId&&active?.conversationId===next?.conversationId)return
          active=next
          // Switching scope mid-reservation revokes the exact old native lease;
          // a dispatched but unconfirmed write leaves the recovery hint intact.
          if(operation)lock()
        },
        async send(conversationId,input){
          if(!live()||!active||active.conversationId!==conversationId||operation||store.sendInProgress||store.interactiveBusy||store.hintBlocked)throw denied()
          if(store.pendingSource)throw uncertain(store.pendingSource.messageId)
          if(input?.timing!=='immediate'||typeof input.text!=='string'||!input.text.trim()||input.text.length>4000)throw denied()
          const scope=active,ticket={},text=input.text.trim()
          operation=ticket;store.sendInProgress=true
          let hint,dispatched=false,sourceConfirmed=false
          let controller
          const guard=()=>{if(!live()||active!==scope||operation!==ticket)throw denied()}
          try{
            const reserved=await request({type:'prepareSourceSend',...scope,text},guard)
            guard()
            hint=Object.freeze({...scope,messageId:reserved.messageId})
            // In-memory display only; the native owner now fsyncs an
            // authenticated recovery record before it permits the SQL write.
            store.pendingSource=hint
            const receipt=await request({type:'commitSourceSend',...scope,ticket:reserved.ticket},guard,()=>{dispatched=true})
            guard()
            if(receipt.messageId!==hint.messageId)throw uncertain(hint.messageId)
            const proof=await request({type:'inspectSourceSend',...hint},guard)
            guard()
            if(proof.status!=='present')throw uncertain(hint.messageId)
            clearHint(hint)
            sourceConfirmed=true
            if(productPreset===true){
              const task=await request({type:'inspectDeferredReply',...scope},guard)
              guard()
              if(task.status==='pending'&&task.sourceId===hint.messageId){base.due?.start();return}
              if(task.status==='pending'||task.status==='running')throw denied()
            }
            if(typeof completeForPrepared==='function'){
              const kind=await request({type:'inspectConversationKind',...scope},guard)
              if(!['private','group'].includes(kind.kind))throw denied()
              controller=new AbortController()
              const execute=(module,command)=>{
                if(module!=='chat')throw denied()
                return request(command,guard)
              }
              const stillCurrent=()=>live()&&active===scope&&operation===ticket
              const outcome=await (kind.kind==='group'?runKanataP7NativeGroupReply:runKanataP7NativeFullReply)({
                execute,
                complete:()=>Promise.reject(denied()),
                completeForPrepared:prepared=>completeForPrepared({execute,...scope,ticket:prepared.ticket,current:stillCurrent}),
                scope:{...scope,sourceId:hint.messageId},
                current:stillCurrent,signal:controller.signal,beforeCommit:guard,onReceipt:guard,
              })
              guard()
              if(!outcome.verified)throw denied()
              await afterReplyOrganizers(execute,{...scope,sourceId:hint.messageId},stillCurrent)
              return
            }
          }catch(error){
            if(sourceConfirmed){
              if(live())lock()
              throw Object.assign(Error('P7_SOURCE_SAVED_REPLY_UNCONFIRMED'),{sourceSaved:true,messageId:hint.messageId})
            }
            // If prepare/persistence was interrupted without dispatch, revoke
            // reservation; only clear the display hint if no commit was
            // physically dispatched by this renderer.
            if(hint&&!dispatched&&sameHint(store.pendingSource,hint)){
              try{clearHint(hint)}catch{/* keep opaque unresolved hint */}
            }
            if(live())lock()
            if(dispatched||store.pendingSource)throw uncertain(hint?.messageId)
            throw error
          }finally{controller?.abort();if(operation===ticket){operation=null;if(current(token))store.sendInProgress=false}}
          // Existing shared product UI distinguishes a saved source from an
          // absent reply. No simulated or real provider is called here.
          throw Object.assign(Error('P7_SOURCE_SAVED_WITHOUT_REPLY'),{sourceSaved:true,messageId:hint.messageId})
        },
      })
    }
    return Object.freeze(base)
  }
  return Object.freeze({
    store,
    setForeground(active){if(!disposed&&store.foreground!==(active===true))resetLifecycle(active)},
    resetLifecycle,lock,
    reconcilePending:()=>inspectPending?inspectPending():Promise.resolve(false),
    async unlock(){
      if(disposed||!store.foreground)return false
      if(store.isDataLoaded)return true
      if(adopting)return adopting
      const token=owner
      store.unlocking=true;store.revoked=false;store.hintBlocked=false
      const work=Promise.resolve().then(async()=>{
        // Retiring failure does not permit a newer adopt, and there is no
        // automatic retry after an interrupted native operation.
        await retiring
        if(!current(token))return false
        const ready=await session.adopt('chat')
        if(!current(token)||!ready)return false
        if(sourceWriteCandidate===true){
          let pending
          try{pending=await session.execute('chat',{type:'inspectPendingSourceSend'})}
          catch{if(current(token)){lock();store.hintBlocked=true}return false}
          if(!current(token))return false
          store.pendingSource=pending.status==='pending'?Object.freeze({worldId:pending.worldId,conversationId:pending.conversationId,messageId:pending.messageId}):null
        }
        store.bindings=bindingsFor(token)
        store.isDataLoaded=true
        // Resume only an already persisted, native-authorized pending reply
        // after a new foreground authentication. Native due checks own all
        // policy, lease and expiry; this never sends a new source.
        if(productPreset===true&&!store.pendingSource)store.bindings.due?.start()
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
