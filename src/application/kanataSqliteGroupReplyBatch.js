// @ts-check
// Atomic, offline rehearsal of an already selected group. The native caller
// owns the entire SQLite write transaction and rolls it back on any failure.
// This is NOT a provider or renderer grant; never reselect after partial work.
import { readKanataSqliteGroupReplyPlan } from './kanataSqliteGroupReplyPlan.js'
import { readKanataSqliteGroupRoleContext } from './kanataSqliteGroupRoleContext.js'
import { commitKanataSqlitePreparedReply } from './kanataSqliteReplyCommit.js'
/** @typedef {Parameters<typeof readKanataSqliteGroupReplyPlan>[0]} PlanInput */
/** @param {PlanInput & {expectedFingerprint:string, seed:string, clock:()=>number}} input */
export async function commitKanataSqliteGroupFixtureBatch(input) {
  const {scope,source,conversationRevision,messages,domains,assertOwner,expectedFingerprint,seed,clock}=input
  assertOwner()
  if(!/^[a-f0-9]{64}$/.test(expectedFingerprint)||!/^[a-zA-Z0-9-]{1,100}$/.test(seed))throw Error('P7_GROUP_BATCH_REFUSED')
  const plan=await readKanataSqliteGroupReplyPlan(input)
  if(plan.fingerprint!==expectedFingerprint||plan.speakers.length>plan.maxMessages)throw Error('P7_GROUP_BATCH_STALE')
  const replies=[]
  for(const [index,instanceId] of plan.speakers.entries()){
    assertOwner()
    const readCurrent=async()=>{const role=await readKanataSqliteGroupRoleContext({...input,plan,prefix:replies});if(role.instanceId!==instanceId)throw Error('P7_GROUP_BATCH_PREFIX_CHANGED');return role.context}
    const context=await readCurrent()
    // No hidden prior or substituted speaker may enter the batch. Each role
    // sees the committed prefix, including preceding role replies if permitted.
    if(context.done.length!==replies.length||!replies.every(reply=>context.done.some(row=>row.id===reply.messageId&&row.senderId===reply.speakerId)))
      throw Error('P7_GROUP_BATCH_PREFIX_CHANGED')
    const responseContent='群聊原生专项合成回复 '+(index+1)
    const receipt=await commitKanataSqlitePreparedReply({
      scope,source:{...source,turnId:plan.turnId},conversationRevision,instanceId,
      expectedFingerprint:context.fingerprint,readCurrent,messages,responseContent,bubbleLimit:1,
      clock,id:()=>seed+'-'+index,assertOwner,
    })
    if(receipt.sourceId!==plan.sourceId||receipt.messageIds.length!==1||receipt.messageIds[0]!=='message-batch-'+seed+'-'+index+'-0')throw Error('P7_GROUP_BATCH_RECEIPT_REFUSED')
    replies.push({speakerId:instanceId,messageId:receipt.messageIds[0],contextFingerprint:context.fingerprint})
  }
  assertOwner()
  const done=await messages.completedReplies(scope,source.id)
  assertOwner()
  if(done.length!==replies.length||!replies.every(reply=>done.some(row=>row.id===reply.messageId&&row.senderId===reply.speakerId)))throw Error('P7_GROUP_BATCH_RECEIPT_REFUSED')
  return {plan,replies}
}
