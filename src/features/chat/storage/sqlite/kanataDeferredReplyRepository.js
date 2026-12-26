// @ts-check
import { validateId } from '../../domain/kanataValidation.js'
import { deferredReplyQueries as query, deferredReplyWrites as write } from './kanataDeferredReplySql.js'
import { messageQueries } from './kanataRepositorySql.js'
import { requireSqliteValue as need, safeInteger, scopeBindings } from './kanataRepositoryValues.js'

/** @typedef {import('./kanataRepositoryTypes').KanataMessageScope} Scope */
/** @typedef {import('./kanataRepositoryTypes').KanataDeferredReply} Task */
/** @typedef {import('./kanataSchemaTypes').KanataSqlRow} Row */
/** @typedef {import('../../../../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} Transaction */

/** @param {Row} row @returns {Task} */
function taskFromRow(row) {
  const metadata = JSON.parse(String(row.metadata_json))
  return {
    id: String(row.id), sourceId: String(row.deferred_message_id), sourceRevision: Number(row.deferred_revision),
    notBefore: Number(row.not_before), expiresAt: Number(row.deferred_expires_at),
    activityDelay: metadata.deferredReply?.activityDelay === true,
  }
}

/** @param {Transaction} tx @param {string[]} bindings @param {Pick<Task,'sourceId'|'sourceRevision'>} expected */
async function currentSource(tx, bindings, expected) {
  const [source] = await tx.query(messageQueries.latestState, [...bindings, 'user'])
  return source?.id === expected.sourceId && source.revision === expected.sourceRevision
    && source.status === 'complete' && source.deleted !== 1
}

/** @typedef {Task & {readonly attempt:number,readonly leaseUntil:number}} OwnedTask */
/** @param {Transaction} tx @param {string[]} bindings @param {number} now */
async function claimTask(tx,bindings,now){
  need(safeInteger(now)&&safeInteger(now+120000),'KANATA_DEFERRED_INVALID')
  await tx.execute(write.expireLease,[...bindings,now])
  const [row]=await tx.query(query.pending,bindings)
  if(!row)return null
  const task=taskFromRow(row)
  if(task.notBefore>now)return null
  if(task.expiresAt<now||!await currentSource(tx,bindings,task)){
    await tx.execute(write.abandon,[...bindings,task.id])
    return null
  }
  need((await tx.execute(write.claim,[now+120000,...bindings,task.id])).affectedRows===1,'KANATA_DEFERRED_INVALID')
  return task
}
/** @param {Transaction} tx @param {string[]} bindings @param {OwnedTask} task @param {number} now */
async function requireLease(tx,bindings,task,now){
  need(safeInteger(now)&&safeInteger(task.attempt,1)&&safeInteger(task.leaseUntil)&&task.leaseUntil>now,'KANATA_DEFERRED_LEASE_EXPIRED')
  const [row]=await tx.query(query.lease,[...bindings,task.id])
  need(row?.state==='running'&&row.attempt===task.attempt&&row.lease_until===task.leaseUntil
    &&row.deferred_message_id===task.sourceId&&row.deferred_revision===task.sourceRevision
    &&row.deferred_expires_at===task.expiresAt,'KANATA_DEFERRED_LEASE_CHANGED')
}

/** Only reply delays owned by this message slice. Other task kinds have no access here.
 * @param {import('../../../../platform/storage/kanataSqliteTypes').KanataSqliteOperation} operation */
export function createKanataDeferredReplyRepository(operation) {
  const run = operation.transaction
  return {
    /** Bounded owner-only due scope projection. No message or task body crosses bridge.
     * @param {number} now @param {Scope|null} [after] */
    dueScopesPage:(now,after=null)=>run(async tx=>{
      need(safeInteger(now),'KANATA_DEFERRED_INVALID')
      const cursor=after?scopeBindings(after):['','']
      const rows=await tx.query(query.dueScopes,[now,now,cursor[0],cursor[0],cursor[1]])
      need(rows.length<=3,'KANATA_DEFERRED_INVALID')
      const entries=rows.slice(0,2).map(row=>{
        validateId(row.world_id,'worldId');validateId(row.conversation_id,'conversationId')
        return {worldId:String(row.world_id),conversationId:String(row.conversation_id)}
      })
      return {entries,cursor:rows.length===3?entries[1]:null}
    }),
    /** @param {Scope} scope */
    pending: scope => run(async tx => {
      const [row] = await tx.query(query.pending, scopeBindings(scope))
      return row ? taskFromRow(row) : null
    }),
    /** @param {Scope} scope @param {Task} task @param {boolean} retry */
    schedule: (scope, task, retry) => run(async tx => {
      validateId(task.id, 'taskId')
      validateId(task.sourceId, 'messageId')
      need(safeInteger(task.sourceRevision, 1) && safeInteger(task.notBefore) && safeInteger(task.expiresAt, task.notBefore),
        'KANATA_DEFERRED_INVALID')
      const bindings = scopeBindings(scope)
      need(await currentSource(tx, bindings, task), 'STALE_TURN')
      await tx.execute(write.superseded, [...bindings, task.sourceId])
      const key = `deferred-reply-v1:${task.sourceId}:${task.sourceRevision}`
      const [previous] = await tx.query(query.prior, [...bindings, key])
      const metadata = JSON.stringify({ deferredReply: { activityDelay: task.activityDelay } })
      if (!previous) {
        need((await tx.execute(write.create, [task.id, ...bindings, key, task.sourceRevision, task.notBefore,
          task.sourceId, task.sourceRevision, task.expiresAt, metadata])).affectedRows === 1, 'KANATA_DEFERRED_INVALID')
        need((await tx.execute(write.source, [scope.worldId, task.id, task.sourceId, task.sourceRevision])).affectedRows === 1,
          'KANATA_DEFERRED_INVALID')
      } else if (retry && (previous.state === 'failed' || previous.state === 'cancelled')) {
        await tx.execute(write.reschedule, [task.notBefore, task.expiresAt, metadata, ...bindings, previous.id])
      }
    }),
    /** @param {Scope} scope */
    cancel: scope => run(async tx => { await tx.execute(write.cancel, scopeBindings(scope)) }),
    /** @param {Scope} scope @param {number} now */
    accelerate: (scope, now) => run(async tx => { await tx.execute(write.accelerate, [now, ...scopeBindings(scope)]) }),
    /** @param {Scope} scope @param {number} now */
    claim: (scope,now) => run(tx=>claimTask(tx,scopeBindings(scope),now)),
    /** Immutable claim identity for actual foreground consumers. Legacy/native
     * frozen statement semantics remain unchanged; all proof/finish shares one transaction.
     * @param {Scope} scope @param {number} now */
    claimOwned: (scope,now)=>run(async tx=>{
      const bindings=scopeBindings(scope),task=await claimTask(tx,bindings,now)
      if(!task)return null
      const [row]=await tx.query(query.lease,[...bindings,task.id])
      need(row?.state==='running'&&safeInteger(row.attempt,1)&&row.lease_until===now+120000,'KANATA_DEFERRED_INVALID')
      const owned=Object.freeze({...task,attempt:Number(row.attempt),leaseUntil:Number(row.lease_until)})
      await requireLease(tx,bindings,owned,now)
      return owned
    }),
    /** @param {Scope} scope @param {OwnedTask} task @param {number} now */
    verifyOwned:(scope,task,now)=>run(async tx=>{
      const bindings=scopeBindings(scope)
      await requireLease(tx,bindings,task,now)
      need(now<=task.expiresAt&&await currentSource(tx,bindings,task),'STALE_TURN')
    }),
    /** @param {Scope} scope @param {OwnedTask} task @param {number} now @param {boolean} success */
    finishOwned:(scope,task,now,success)=>run(async tx=>{
      const bindings=scopeBindings(scope)
      await requireLease(tx,bindings,task,now)
      if(success)need(now<=task.expiresAt&&await currentSource(tx,bindings,task),'STALE_TURN')
      need((await tx.execute(write.finish,[success?'succeeded':'failed',success?'':'DEFERRED_REPLY_FAILED',...bindings,task.id])).affectedRows===1,'KANATA_DEFERRED_LEASE_CHANGED')
    }),
    /** @param {Scope} scope @param {string} sourceId @param {number} sourceRevision @param {number} now */
    runningSource:(scope,sourceId,sourceRevision,now)=>run(async tx=>{
      validateId(sourceId,'messageId')
      need(safeInteger(sourceRevision,1)&&safeInteger(now),'KANATA_DEFERRED_INVALID')
      return (await tx.query(query.runningSource,[...scopeBindings(scope),sourceId,sourceRevision,now])).length>0
    }),
    /** @param {Scope} scope @param {string} taskId @param {boolean} success */
    finish: (scope, taskId, success) => run(async tx => {
      await tx.execute(write.finish, [success ? 'succeeded' : 'failed',
        success ? '' : 'DEFERRED_REPLY_FAILED', ...scopeBindings(scope), taskId])
    }),
  }
}
