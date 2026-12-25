// @ts-check
import { cloneKanataJson, validateId } from '../../domain/kanataValidation.js'
import { domainTable, writeOne } from './kanataDomainRows.js'
import { equalDto, pageLimit, requireSqliteValue as need, safeInteger, scopeBindings, validId } from './kanataRepositoryValues.js'
import { createKanataUsageTotals, KANATA_PRICE_GROUPS } from '../../domain/kanataUsage.js'
import { assertWritableWorld } from './kanataWorldRepository.js'

/** @typedef {import('../../domain/kanataTypes').KanataUsageEvent} Usage */
/** @typedef {Omit<Usage,'usage'> & Partial<NonNullable<Usage['usage']>>} Stored */
/** @typedef {import('../../../../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */

const usage = /** @type {ReturnType<typeof domainTable<Stored>>} */ (domainTable('usage_events', {
  world_id: 'worldId', id: 'id', conversation_id: 'conversationId', instance_id: 'instanceId', turn_id: 'turnId', model: 'model',
  official_provider: 'officialProvider:flag', started_at: 'startedAt', finished_at: 'finishedAt', transport: 'transport', status: 'status',
  error_code: 'errorCode', finish_reason: 'finishReason', estimated_input_tokens: 'estimatedInputTokens', estimated_output_tokens: 'estimatedOutputTokens',
  prompt_tokens: 'promptTokens', completion_tokens: 'completionTokens', cache_hit_tokens: 'cacheHitTokens', purpose: 'purpose',
}, ['world_id', 'id']))
const list = `SELECT ${usage.stored} FROM usage_events WHERE world_id=? AND instance_id=? AND (started_at,id)>(?,?)
  ORDER BY started_at,id LIMIT ?`
const conversationCount = 'SELECT count(*) AS count FROM usage_events WHERE world_id=? AND conversation_id=?'
const conversationList = `SELECT ${usage.stored} FROM usage_events WHERE world_id=? AND conversation_id=? AND (started_at,id)>(?,?)
  ORDER BY started_at,id LIMIT ?`
const finalize = `UPDATE usage_events SET finished_at=?,status=?,error_code=?,finish_reason=?,estimated_input_tokens=?,
  estimated_output_tokens=?,prompt_tokens=?,completion_tokens=?,cache_hit_tokens=? WHERE world_id=? AND id=? AND status='pending'`
const ownerDataset = 'SELECT user_id FROM dataset_metadata WHERE singleton=1'
const aggregateOwnerMismatch = `SELECT 1 FROM usage_events u
  LEFT JOIN worlds w ON w.id=u.world_id LEFT JOIN world_identities i ON i.world_id=w.id AND i.id=w.identity_id
  WHERE i.user_id IS NULL OR i.user_id<>? LIMIT 1`
// Bounded number of groups: purpose, status, fixed price tier, measured flag,
// cache-known flag. Unknown model names never increase group count.
const priceCase = Object.entries(KANATA_PRICE_GROUPS).map(([tier,group])=>
  `WHEN official_provider=1 AND model IN (${group.models.map(model=>"'"+model+"'").join(',')}) THEN '${tier}'`).join(' ')
const ownerAggregate = `WITH scoped AS (
  SELECT coalesce(purpose,'legacy') AS purpose,status,
    CASE ${priceCase} ELSE 'unpriced' END AS tier,
    prompt_tokens IS NOT NULL AS measured,cache_hit_tokens IS NOT NULL AS cache_known,
    coalesce(prompt_tokens,estimated_input_tokens) AS input_count,
    coalesce(completion_tokens,estimated_output_tokens) AS output_count,cache_hit_tokens
  FROM usage_events
)
SELECT purpose,status,tier,measured,cache_known,count(*) AS count,
  sum(input_count) AS input_count,sum(output_count) AS output_count,sum(cache_hit_tokens) AS cache_hits
FROM scoped GROUP BY purpose,status,tier,measured,cache_known
ORDER BY purpose,status,tier,measured,cache_known LIMIT ? OFFSET ?`
// The signed native read-only worker uses these exact fixed catalog entries.
// It must verify the owner before returning any compact groups.
export const recordedUsageSql = Object.freeze({ownerDataset,aggregateOwnerMismatch,ownerAggregate})
export const usageQueries = [usage.get, list, conversationCount, conversationList,ownerDataset,aggregateOwnerMismatch,ownerAggregate]
export const usageWrites = [...usage.writeStatements, finalize]

/** @param {Stored} dto @returns {Usage} */
function unpack({ promptTokens, completionTokens, cacheHitTokens, ...fields }) {
  return { ...fields, finishedAt: fields.finishedAt ?? null,
    usage: promptTokens === undefined || completionTokens === undefined ? null : { promptTokens, completionTokens, cacheHitTokens: cacheHitTokens ?? null } }
}

/** @param {Operation} operation */
export function createKanataUsageRepository(operation) {
  return {
    // Owner session only. Includes archived worlds and all recorded purposes.
    // All groups are read inside one pinned transaction for a coherent snapshot.
    aggregateRecorded: () => operation.transaction(async tx=>{
      const owners=await tx.query(ownerDataset)
      need(owners.length===1&&typeof owners[0].user_id==='string','KANATA_USAGE_OWNER_REQUIRED')
      need((await tx.query(aggregateOwnerMismatch,[String(owners[0].user_id)])).length===0,'KANATA_USAGE_OWNER_MISMATCH')
      const totals=createKanataUsageTotals()
      for(let offset=0;;offset+=50){
        const rows=await tx.query(ownerAggregate,[50,offset])
        for(const row of rows){
          need(['pending','succeeded','failed'].includes(String(row.status))&&['flash','pro','unpriced'].includes(String(row.tier))
            &&(row.measured===0||row.measured===1)&&(row.cache_known===0||row.cache_known===1)
            &&safeInteger(row.count,1)&&safeInteger(row.input_count)&&safeInteger(row.output_count)
            &&(row.cache_known===1?safeInteger(row.cache_hits):row.cache_hits===null),'KANATA_USAGE_GROUP_INVALID')
          totals.add({purpose:/** @type {import('../../domain/kanataUsage').UsagePurpose} */ (row.purpose),
            status:/** @type {'pending'|'succeeded'|'failed'} */ (row.status),tier:/** @type {'flash'|'pro'|'unpriced'} */ (row.tier),
            measured:row.measured===1,count:Number(row.count),input:Number(row.input_count),output:Number(row.output_count),
            cacheHits:row.cache_hits===null?null:Number(row.cache_hits)})
        }
        if(rows.length<50)break
        // 7 purposes * 3 statuses * 3 price tiers * 2 measured * 2 cache flags.
        need(offset<250,'KANATA_USAGE_GROUP_LIMIT')
      }
      return totals.result()
    }),
    /** @param {import('./kanataRepositoryTypes').KanataMessageScope} scope
     * @param {{startedAt:number,id:string}} cursor @param {number} limit */
    forConversation: (scope, cursor = { startedAt: -1, id: '' }, limit = 50) => operation.transaction(async tx => {
      need((cursor.startedAt === -1 && cursor.id === '') || (safeInteger(cursor.startedAt) && validId(cursor.id)), 'KANATA_USAGE_CURSOR_INVALID')
      const keys = scopeBindings(scope)
      const [count] = await tx.query(conversationCount, keys)
      const rows = await tx.query(conversationList, [...keys, cursor.startedAt, cursor.id, pageLimit(limit) + 1])
      const last = rows[limit - 1]
      return { count: Number(count.count), attempts: rows.slice(0, limit).map(row => unpack(usage.decode(row))),
        cursor: rows.length > limit ? { startedAt: Number(last.started_at), id: String(last.id) } : null }
    }),
    /** @param {Usage} event */
    record: event => operation.transaction(async tx => {
      const dto = cloneKanataJson(event)
      await assertWritableWorld(tx, dto.worldId)
      need(typeof dto.model === 'string' && /^[a-zA-Z0-9._:/-]{1,100}$/.test(dto.model), 'INVALID_MODEL')
      const previous = await usage.read(tx, [dto.worldId, dto.id])
      const { usage: tokens, ...fields } = dto
      if (!previous) await usage.create(tx, { ...fields, ...tokens })
      else {
        const old = unpack(previous)
        if (equalDto(dto, old)) return old
        need(old.conversationId === dto.conversationId && old.instanceId === dto.instanceId && old.turnId === dto.turnId
          && old.model === dto.model && old.startedAt === dto.startedAt && old.transport === dto.transport
          && old.officialProvider === dto.officialProvider && old.purpose === dto.purpose, 'USAGE_SCOPE_DENIED')
        need(old.status === 'pending' && dto.status !== 'pending', 'USAGE_ALREADY_FINAL')
        await writeOne(tx, finalize, [dto.finishedAt, dto.status, dto.errorCode, dto.finishReason, dto.estimatedInputTokens,
          dto.estimatedOutputTokens, tokens?.promptTokens ?? null, tokens?.completionTokens ?? null, tokens?.cacheHitTokens ?? null, dto.worldId, dto.id])
      }
      return dto
    }),
    /** @param {string} worldId @param {string} actor @param {{startedAt:number,id:string}} cursor @param {number} limit */
    list: (worldId, actor, cursor = { startedAt: -1, id: '' }, limit = 50) => operation.transaction(async tx => {
      validateId(worldId, 'worldId')
      validateId(actor, 'instanceId')
      const rows = await tx.query(list, [worldId, actor, cursor.startedAt, cursor.id, pageLimit(limit) + 1])
      const last = rows[limit - 1]
      return { attempts: rows.slice(0, limit).map(row => unpack(usage.decode(row))),
        cursor: rows.length > limit ? { startedAt: Number(last.started_at), id: String(last.id) } : null }
    }),
  }
}
