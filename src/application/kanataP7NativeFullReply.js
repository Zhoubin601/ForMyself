import { splitKanataBubbles } from '../features/chat/domain/kanataConversation.js'

// Shared application-level provider orchestration. It cannot authorize native
// access: callers must supply an already authenticated, lifecycle-fenced session.
// Deliberately no default provider, endpoint, key, legacy storage or retry path.
/** @param {{execute: (module: string, command: unknown) => Promise<any>, complete: (options: import('../platform/ai/completionTypes').CompletionOptions) => Promise<{content:string,attemptId:string}>, completeForPrepared?: (prepared: any) => (options: import('../platform/ai/completionTypes').CompletionOptions) => Promise<{content:string,attemptId:string}>, scope: {worldId:string,conversationId:string,sourceId:string}, signal: AbortSignal, current: ()=>boolean, beforeCommit: ()=>void, onReceipt: (id:string)=>void}} options */
export async function runKanataP7NativeFullReply(options) {
  const {page,verified}=await runOne(options,false)
  return {page,verified}
}

// Native claim is acquired only by prepareDeferredFullReply and never
// exported to the WebView. A non-due/cancelled task does not call a provider.
/** @param {Parameters<typeof runKanataP7NativeFullReply>[0]} options */
export async function runKanataP7NativeDeferredReply(options,immediate=false){
  try{
    const result=await runOne(options,false,undefined,true,immediate)
    return {state:'complete',page:result.page,verified:result.verified}
  }catch(error){
    if(error?.code==='P7_DEFERRED_NOT_READY')return {state:'not-ready'}
    if(error?.code==='P7_DEFERRED_FAILED')return {state:'failed'}
    throw error
  }
}

/** Native worker owns selected order and exact prefix; only one role may have
 * pending provider work, and a missing save receipt never causes replay.
 * @param {Parameters<typeof runKanataP7NativeFullReply>[0]} options */
export async function runKanataP7NativeGroupReply(options){
  return runGroup(options)
}
/** @param {Parameters<typeof runKanataP7NativeFullReply>[0]} options */
export async function runKanataP7NativeDeferredGroupReply(options,immediate=false){
  try{
    const result=await runGroup(options,true,immediate)
    return {state:'complete',...result}
  }catch(error){
    if(error?.code==='P7_DEFERRED_NOT_READY')return {state:'not-ready'}
    if(error?.code==='P7_DEFERRED_FAILED')return {state:'failed'}
    throw error
  }
}
async function runGroup(options,deferred=false,immediate=false){
  let page, count=0
  const speakers=new Set(),receipts=new Set()
  for(let index=0;index<8;index++){
    const result=await runOne(options,true,prepared=>{
      if(prepared.index!==index||!Number.isSafeInteger(prepared.count)||prepared.count<1||prepared.count>8
          ||index>=prepared.count||(index>0&&prepared.count!==count)||speakers.has(prepared.speakerId)||!prepared.speakerId)throw Error('P7_NATIVE_GROUP_ORDER')
      count=prepared.count;speakers.add(prepared.speakerId)
    },deferred,immediate,index===0)
    page=result.page
    if(receipts.has(result.receipt.messageId)||result.receipt.remaining!==count-index-1)throw Error('P7_NATIVE_GROUP_ORDER')
    receipts.add(result.receipt.messageId)
    if(!result.verified)return {page,verified:false}
    if(result.receipt.remaining===0)return {page,verified:true}
  }
  throw Error('P7_NATIVE_GROUP_ORDER')
}

async function runOne({ execute, complete, completeForPrepared, scope, signal, current, beforeCommit, onReceipt }, group, checkPrepared=()=>{}, deferred=false,immediate=false,first=true) {
  const { worldId, conversationId, sourceId } = scope
  const bound = { worldId, conversationId }
  const check = () => {
    if (signal.aborted || !current()) throw new Error('ABORTED')
  }
  const call = async command => {
    check()
    const result = await execute('chat', command)
    check()
    if (result?.worldId !== worldId || result?.conversationId !== conversationId) throw new Error('P7_NATIVE_REPLY_SCOPE')
    return result
  }
  check()
  const prepared = await call({ type: group?(deferred&&first?(immediate?'prepareImmediateDeferredGroupReply':'prepareDeferredGroupReply'):'prepareGroupReply'):deferred?immediate?'prepareImmediateDeferredReply':'prepareDeferredFullReply':'prepareFullReply', ...bound, sourceId })
  if(deferred&&prepared.status==='not-ready'&&prepared.sourceId===sourceId)throw Object.assign(Error('P7_DEFERRED_NOT_READY'),{code:'P7_DEFERRED_NOT_READY'})
  if (prepared.sourceId !== sourceId || !prepared.ticket || !Array.isArray(prepared.messages)) throw new Error('P7_NATIVE_REPLY_SCOPE')
  checkPrepared(prepared)
  let pending = null, succeeded = null, count = 0, recording = false, refused = false, dispatchChecked=null, dispatched=null
  const seen = new Set()
  let commitDispatched=false
  try{
  const completion=completeForPrepared?completeForPrepared(prepared):complete
  const result = await completion({ messages: prepared.messages, signal, stream: true,
    beforeTransport:async()=>{
      check()
      if(refused||recording||!pending||succeeded||dispatchChecked!==null)throw Object.assign(Error('P7_PROVIDER_USAGE_REFUSED'),{code:'P7_PROVIDER_USAGE_REFUSED'})
      const proof=await call({type:group?'verifyGroupReplyDispatch':'verifyFullReplyDispatch',...bound,ticket:prepared.ticket,attemptId:pending})
      if(proof.attemptId!==pending)throw Object.assign(Error('P7_PROVIDER_USAGE_REFUSED'),{code:'P7_PROVIDER_USAGE_REFUSED'})
      dispatchChecked=pending
      if(proof.status!=='ready')throw Object.assign(Error('CHAT_CONTEXT_REVISED'),{code:'CHAT_CONTEXT_REVISED'})
      dispatched=pending
      return proof.attemptId
    },
    onAttempt: async attempt => {
      // Treat the provider callback as an ordered handoff, not as permission
      // for network work or a different native scope. A failure is sticky.
      if (refused || recording || succeeded) { refused = true; throw new Error('P7_PROVIDER_USAGE_REFUSED') }
      recording = true
      try {
        check()
        const { id, status } = attempt
        if (typeof id !== 'string' || !id) throw new Error('P7_PROVIDER_USAGE_REFUSED')
        if (status === 'pending') {
          if (pending || seen.has(id) || ++count > 2) throw new Error('P7_PROVIDER_USAGE_REFUSED')
        } else if (!pending || pending !== id || !['succeeded','failed'].includes(status)
            ||status==='succeeded'&&dispatched!==id) {
          throw new Error('P7_PROVIDER_USAGE_REFUSED')
        }
        const recorded = await call({type:group?'recordGroupReplyAttempt':'recordFullReplyAttempt', ...bound, ticket:prepared.ticket, attemptJson:JSON.stringify(attempt)})
        if (refused || recorded.attemptId !== id || recorded.status !== status) throw new Error('P7_PROVIDER_USAGE_REFUSED')
        if (status === 'pending') { pending = id; dispatchChecked=null;dispatched=null;seen.add(id) }
        else { pending = null; if (status === 'succeeded') succeeded = id }
      } catch (error) { refused = true; throw error }
      finally { recording = false }
    },
  })
  check()
  if (refused || recording || pending || !succeeded || result.attemptId !== succeeded) throw new Error('P7_PROVIDER_USAGE_REFUSED')
  if (typeof result.content !== 'string' || !result.content.trim() || result.content.length > 4000) throw new Error('P7_NATIVE_REPLY_OUTPUT_LIMIT')
  // Once dispatched, a missing receipt is ambiguous. The caller must retain
  // uncertainty even when the native session or readback is revoked.
  beforeCommit()
  commitDispatched=true
  const receipt = await call({type:group?'commitGroupReply':'commitFullReply', ...bound, ticket:prepared.ticket, responseContent:result.content})
  if (receipt.sourceId !== sourceId || !receipt.messageId || group&&receipt.speakerId!==prepared.speakerId) throw new Error('P7_NATIVE_REPLY_SCOPE')
  onReceipt(receipt.messageId)
  const page = await call({type:'readConversation', ...bound})
  const row = page.messages.find(message => message.id === receipt.messageId)
  // The trusted native transaction already rechecks the exact pinned mode and
  // its normalized stored content. The renderer does not receive that mode;
  // accept only the two exact M5 single-bubble normalizations, not arbitrary text.
  const expected = ['daily','roleplay'].map(mode => splitKanataBubbles(result.content, mode, 1)[0])
  return { page, receipt, verified: row?.role === 'assistant' && !row.truncated && expected.includes(row.text) }
  }catch(error){
    // Do not settle or retry a possibly committed reply or unresolved paid
    // attempt. Only an exact native task with no outstanding attempt can
    // record failure; a revoked/closed process lets the lease expire.
    if(deferred&&!commitDispatched&&!pending&&!recording&&!refused&&!signal.aborted&&current()){
      const settled=await call({type:group?'finishDeferredGroupFailure':'finishDeferredFailure',...bound,ticket:prepared.ticket})
      if(settled.sourceId!==sourceId||settled.status!==(immediate?'cancelled':'failed'))throw Error('P7_NATIVE_REPLY_SCOPE')
      throw Object.assign(Error('P7_DEFERRED_FAILED'),{code:'P7_DEFERRED_FAILED'})
    }
    throw error
  }
}
