// @ts-check
// The native worker supplies only receipts of already committed replies,
// one actor per call. This consumer never supplies actor, owner, prompt or
// external provider and never retries an unknown outcome.
/** @param {{execute:(module:string,command:any)=>Promise<any>,scope:{worldId:string,conversationId:string,sourceId:string},current:()=>boolean}} input */
export async function runKanataP7NativePostReplyOrganizers({execute,scope,current}){
  let summaryCount=0,memoryCount=0,failed=0,previous=8
  for(let index=0;index<8;index++){
    if(!current())throw Error('P7_POST_REPLY_OWNER_CHANGED')
    const result=await execute('chat',{type:'runPostReplyOrganizers',worldId:scope.worldId,conversationId:scope.conversationId,sourceId:scope.sourceId})
    if(!current())throw Error('P7_POST_REPLY_OWNER_CHANGED')
    if(result.worldId!==scope.worldId||result.conversationId!==scope.conversationId||result.sourceId!==scope.sourceId
      ||!['not-needed','completed','failed'].includes(result.status)||!Number.isSafeInteger(result.summaryCount)||result.summaryCount<0||result.summaryCount>1
      ||!Number.isSafeInteger(result.memoryCount)||result.memoryCount<0||result.memoryCount>10||!Number.isSafeInteger(result.remaining)
      ||result.remaining<0||result.remaining>=previous||index>0&&result.remaining!==previous-1
      ||result.status==='not-needed'&&result.summaryCount+result.memoryCount!==0||result.status==='completed'&&result.summaryCount+result.memoryCount===0)
      throw Error('P7_POST_REPLY_SCOPE_REFUSED')
    summaryCount+=result.summaryCount;memoryCount+=result.memoryCount
    if(result.status==='failed')failed++
    previous=result.remaining
    if(result.remaining===0)return {summaryCount,memoryCount,failed}
  }
  throw Error('P7_POST_REPLY_SCOPE_REFUSED')
}
