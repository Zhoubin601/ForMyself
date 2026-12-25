// @ts-check
// Detached revision computation: only an already authenticated native owner
// may supply the scope pin and transaction. Not a renderer registration.
// Reuse the M2/M6 repository's atomic history, dependency and audit logic.
import { createKanataMessageRepository } from '../features/chat/storage/sqlite/kanataMessageRepository.js'
import { validId } from '../features/chat/storage/sqlite/kanataRepositoryValues.js'

/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {{worldId:string,conversationId:string}} Scope */
/** @typedef {{worldId:string,conversationId:string,messageId:string,expectedRevision:number,content:string,deleted:boolean}} Request */
/** @param {unknown} ok */
function requireRevision(ok) {
  if (!ok) throw Object.assign(Error('P7_MESSAGE_REVISION_REFUSED'), {code:'P7_MESSAGE_REVISION_REFUSED'})
}

/** No password, native session token, arbitrary SQL, actor or audit identity
 * is accepted in the request. The native transaction performs authorization
 * at admission and commit; assertOwner fences every intermediate operation.
 * @param {{request:Request,pinnedScope:Scope,operation:Operation,assertOwner:()=>void,tools:{id:()=>string,clock:()=>number}}} input */
export async function reviseKanataP7NativeMessage({request,pinnedScope,operation,assertOwner,tools}) {
  assertOwner()
  requireRevision(request && Object.keys(request).sort().join(',')==='content,conversationId,deleted,expectedRevision,messageId,worldId')
  const {worldId,conversationId,messageId,expectedRevision,content,deleted}=request
  requireRevision(validId(worldId)&&validId(conversationId)&&validId(messageId)
    &&worldId===pinnedScope?.worldId&&conversationId===pinnedScope?.conversationId
    &&Number.isSafeInteger(expectedRevision)&&expectedRevision>=1&&expectedRevision<Number.MAX_SAFE_INTEGER
    &&typeof deleted==='boolean'&&typeof content==='string'&&content.length<=64000
    &&(deleted?content==='':content.trim().length>0))
  const scope=Object.freeze({worldId,conversationId})
  return operation.transaction(async tx=>{
    assertOwner()
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} */
    const guarded={
      async query(sql,args){assertOwner();const rows=await tx.query(sql,args);assertOwner();return rows},
      async execute(sql,args){assertOwner();const result=await tx.execute(sql,args);assertOwner();return result},
    }
    const messages=createKanataMessageRepository({
      transaction:async action=>{assertOwner();const result=await action(guarded);assertOwner();return result},
      health:()=>{throw Error('P7_MESSAGE_REVISION_HEALTH_NOT_AVAILABLE')},
    },tools)
    const receipt=await messages.revise(scope,messageId,expectedRevision,{content,deleted})
    requireRevision(receipt.id===messageId&&receipt.revision===expectedRevision+1)
    assertOwner()
    // No message body, dependency payload or prior values in the receipt.
    // Independent native readback remains required before acceptance.
    return Object.freeze({id:receipt.id,revision:receipt.revision,deleted})
  })
}
