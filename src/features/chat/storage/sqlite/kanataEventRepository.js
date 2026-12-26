// @ts-check
import { assertKanataEffectExecutable, eventEffects } from '../../experience/kanataEvents.js'
import { cloneKanataJson, validateId } from '../../domain/kanataValidation.js'
import { authorizeEventProof, storeEventProof, storeEventProofLinks, withEventProof } from './kanataEventProof.js'
import { correctionCauses, correctionSourceRefs, correctionTags, eventAuditSupport, eventCorrectionLinks,
  insertEventCorrection, updateEventFromAudit, writeEventCommitAudit } from './kanataEventSnapshot.js'
import { createEventRead } from './kanataEventRead.js'
import { createEventRevocation } from './kanataEventRevocation.js'
import { instanceTable, unpackInstance } from './kanataCharacterRepository.js'
import { domainTable, executeOnce, found, writeOne } from './kanataDomainRows.js'
import { rebuildEventEffects, visitRows } from './kanataMessageDependents.js'
import { dependentQueries } from './kanataMessageDependentsSql.js'
import { assertActor, grantAccess, grantAllowed, grantBindings, requireSourceGrants, sourceConversation, visitSourceGrants } from './kanataProvenance.js'
import { nonemptyText, pageLimit, requireSqliteValue as need, safeInteger } from './kanataRepositoryValues.js'
import { assertWritableWorld } from './kanataWorldRepository.js'
import { assertDomainArrayOrder } from './kanataArrayOrder.js'

/** @typedef {import('../../domain/kanataTypes').WorldEvent} Event */
/** @typedef {import('../../domain/kanataTypes').WorldEffect} Effect */
/** @typedef {import('../../domain/kanataTypes').Relationship} Relationship */
/** @typedef {import('../../domain/kanataTypes').LifeSource} LifeSource */
/** @typedef {Omit<Relationship,'dimensions'|'sourceEventIds'> & Relationship['dimensions']} StoredRelation */
/** @typedef {import('../../../../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {import('../../../../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} Tx */
/** @typedef {{id:()=>string, clock:()=>number}} Tools */

const pathHasEffects = 'SELECT 1 FROM world_effects WHERE world_id=? AND target_type=? AND target_id=? AND path=? LIMIT 1'
const contextCandidates = `WITH scope(world,actor,group_mode,before_id) AS (VALUES(?,?,?,?))
  SELECT e.id,o.ordinal FROM scope JOIN event_array_order o ON o.world_id=scope.world
  CROSS JOIN world_events e ON e.world_id=o.world_id AND e.id=o.entity_id
  WHERE e.status='committed' AND o.ordinal<scope.before_id AND (scope.group_mode=0 OR e.visibility='public')
    AND EXISTS (SELECT 1 FROM event_participants p WHERE p.world_id=e.world_id AND p.event_id=e.id AND p.participant_id=scope.actor)
  ORDER BY o.ordinal DESC LIMIT 50`
// Owner-facing projection only. Character/group context always uses its own
// participant and provenance checks; it never consumes this management view.
export const ownerActivityIdentity = `SELECT i.id FROM worlds w JOIN world_identities i
  ON i.world_id=w.id AND i.id=w.identity_id JOIN dataset_metadata d
  ON d.singleton=1 AND d.user_id=i.user_id WHERE w.id=?`
// Never let an unrelated conversation ID select private history. Resolve the
// actual succeeded social task from its committed event and exact source rows.
const privateSceneJoin = `FROM task_result_events r JOIN background_tasks t ON t.world_id=r.world_id AND t.id=r.task_id
  JOIN conversations c ON c.world_id=t.world_id AND c.id=t.conversation_id
  WHERE r.world_id=e.world_id AND r.event_id=e.id AND e.status='committed'
    AND t.kind='world' AND t.state='succeeded' AND json_type(t.metadata_json,'$.social')='object'
    AND c.type='character'`
export const ownerPrivateScene = `SELECT t.id,t.conversation_id FROM world_events e JOIN task_result_events r
  ON r.world_id=e.world_id AND r.event_id=e.id
  JOIN background_tasks t ON t.world_id=r.world_id AND t.id=r.task_id
  JOIN conversations c ON c.world_id=t.world_id AND c.id=t.conversation_id
  WHERE e.world_id=? AND e.id=? AND e.status='committed' AND t.kind='world' AND t.state='succeeded'
    AND json_type(t.metadata_json,'$.social')='object' AND c.type='character' LIMIT 2`
// God-view group navigation is separate from the private scene and cannot
// name arbitrary conversations. The owner must still be a group member.
const groupSceneJoin = `FROM task_result_events r JOIN background_tasks t ON t.world_id=r.world_id AND t.id=r.task_id
  JOIN conversations c ON c.world_id=t.world_id AND c.id=t.conversation_id
  JOIN conversation_participants p ON p.world_id=c.world_id AND p.conversation_id=c.id
  WHERE r.world_id=e.world_id AND r.event_id=e.id AND e.status='committed'
    AND t.kind='world' AND t.state='succeeded' AND json_type(t.metadata_json,'$.social')='object'
    AND c.type='group' AND p.kind='user' AND p.participant_id=scope.identity`
export const ownerGroupScene = `WITH scope(world,identity,event) AS (VALUES(?,?,?))
  SELECT t.id,t.conversation_id FROM scope JOIN world_events e ON e.world_id=scope.world AND e.id=scope.event
  JOIN task_result_events r ON r.world_id=e.world_id AND r.event_id=e.id
  JOIN background_tasks t ON t.world_id=r.world_id AND t.id=r.task_id
  JOIN conversations c ON c.world_id=t.world_id AND c.id=t.conversation_id
  JOIN conversation_participants p ON p.world_id=c.world_id AND p.conversation_id=c.id
  WHERE e.status='committed' AND t.kind='world' AND t.state='succeeded'
    AND json_type(t.metadata_json,'$.social')='object' AND c.type='group'
    AND p.kind='user' AND p.participant_id=scope.identity LIMIT 2`
export const ownerPrivateSceneMessages = `SELECT m.id,substr(m.sender_name_snapshot,1,257) AS sender_name_snapshot,substr(m.content,1,4001) AS preview,m.created_at
  FROM event_sources s JOIN messages m ON m.world_id=s.world_id AND m.id=s.message_id AND m.revision=s.message_revision
  JOIN task_sources ts ON ts.world_id=s.world_id AND ts.message_id=s.message_id AND ts.message_revision=s.message_revision
  WHERE s.world_id=? AND s.event_id=? AND ts.task_id=? AND m.conversation_id=?
    AND m.turn_id=ts.task_id AND m.batch_id=ts.task_id AND m.role='assistant' AND m.status='complete' AND coalesce(m.deleted,0)=0
  ORDER BY m.created_at,m.rowid LIMIT 3`
const ownerActivityQuery = (/** @type {boolean} */ management) => `WITH scope(world,identity,before_ordinal) AS (VALUES(?,?,?))
  SELECT e.id,e.status,e.visibility,e.effective_at,e.revision,o.ordinal,
    substr(e.summary,1,2001) AS preview,
    ${management ? `EXISTS(SELECT 1 ${privateSceneJoin})` : '0'} AS private_scene,
    ${management ? `EXISTS(SELECT 1 ${groupSceneJoin})` : '0'} AS group_scene
  FROM scope JOIN event_array_order o ON o.world_id=scope.world
  JOIN world_events e ON e.world_id=o.world_id AND e.id=o.entity_id
  WHERE (scope.before_ordinal IS NULL OR o.ordinal<scope.before_ordinal)
    ${management ? '' : "AND (e.visibility='public' OR EXISTS(SELECT 1 FROM event_participants p WHERE p.world_id=e.world_id AND p.event_id=e.id AND p.participant_id=scope.identity))"}
  ORDER BY o.ordinal DESC LIMIT 31`
export const ownerActivityQueries = {ordinary:ownerActivityQuery(false),god:ownerActivityQuery(true)}
const contextBody = 'SELECT id,summary,effective_at,revision FROM world_events WHERE world_id=? AND id=?'
const eventMembership = 'SELECT 1 FROM event_participants WHERE world_id=? AND event_id=? AND participant_id=?'
const targetEvents = `SELECT DISTINCT f.event_id FROM world_effects f JOIN world_events e ON e.world_id=f.world_id AND e.id=f.event_id
  WHERE f.world_id=? AND f.target_id=? AND f.event_id>? AND e.status='committed' ORDER BY f.event_id LIMIT 128`
const deniedContext = new Set(['EVENT_CONTEXT_DENIED', 'EVENT_CAUSE_UNAVAILABLE', 'EVENT_UNAVAILABLE',
  'KANATA_CONTEXT_SCOPE_DENIED', 'KANATA_SOURCE_STALE', 'KANATA_LIFE_PERMISSION_DENIED'])
const eventCharacters = `SELECT l.participant_id FROM event_participants l JOIN participants p
  ON p.world_id=l.world_id AND p.id=l.participant_id AND p.kind='character'
  WHERE l.world_id=? AND l.event_id=? AND l.participant_id>? ORDER BY l.participant_id LIMIT 50`
const effectInput = `SELECT status,revision,kind,visibility,effective_at,action_instance_id,action_relationship_id,action_location
  FROM world_events WHERE world_id=? AND id=?`
const eventIdentity = 'SELECT id FROM world_events WHERE world_id=? AND id=?'
const originRows = `WITH RECURSIVE args(world,root) AS (VALUES(?,?)), origins(id) AS (
  SELECT root FROM args UNION SELECT c.cause_event_id FROM origins o CROSS JOIN args CROSS JOIN event_causes c
  WHERE c.world_id=args.world AND c.event_id=o.id
) SELECT e.id,e.status,e.visibility,
  EXISTS(SELECT 1 FROM event_sources s WHERE s.world_id=e.world_id AND s.event_id=e.id)
    OR EXISTS(SELECT 1 FROM event_life_sources s WHERE s.world_id=e.world_id AND s.event_id=e.id) AS has_proof
  FROM origins o JOIN world_events e ON e.id=o.id JOIN args ON e.world_id=args.world
  WHERE e.id>? ORDER BY e.id LIMIT 50`
const graphPageSql = (/** @type {'cause'|'consequence'} */ direction) => {
  const [from, to] = direction === 'cause' ? ['event_id', 'cause_event_id'] : ['cause_event_id', 'event_id']
  return `WITH RECURSIVE scope(world,root) AS (VALUES(?,?)), nodes(id) AS (
    SELECT root FROM scope UNION
    SELECT l.${to} FROM nodes n CROSS JOIN scope CROSS JOIN event_causes l WHERE l.world_id=scope.world AND l.${from}=n.id
  )
  SELECT e.id,e.revision,e.status,e.effective_at FROM scope JOIN nodes n
  JOIN world_events e ON e.world_id=scope.world AND e.id=n.id
  WHERE e.id<>scope.root AND e.id>? ORDER BY e.id LIMIT ?`
}
const graphQueries = { cause: graphPageSql('cause'), consequence: graphPageSql('consequence') }
const graphRoot = 'SELECT revision FROM world_events WHERE world_id=? AND id=?'
const relation = /** @type {ReturnType<typeof domainTable<StoredRelation>>} */ (domainTable('relationships', {
  world_id: 'worldId', id: 'id', from_id: 'fromId', to_id: 'toId', kind: 'kind', trust_baseline: 'trustBaseline',
  public_summary: 'publicSummary', trust: 'trust', intimacy: 'intimacy', understanding: 'understanding',
  dimension_rule_version: 'dimensionRuleVersion', revision: 'revision',
}, ['world_id', 'id'], ['sourceEventIds']))
const eventInsert = `INSERT INTO world_events(world_id,id,status,visibility,summary,effective_at,recorded_at,revision,causality,
  kind,action_instance_id,action_relationship_id,action_location,replaces_event_id,extensions_json) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)`
const eventStatus = 'UPDATE world_events SET status=?,revision=revision+1 WHERE world_id=? AND id=? AND revision=?'
const eventParticipant = 'INSERT INTO event_participants(world_id,event_id,participant_id) VALUES(?,?,?)'
const eventSource = 'INSERT INTO event_sources(world_id,event_id,message_id,message_revision) VALUES(?,?,?,?)'
const eventCause = 'INSERT INTO event_causes(world_id,event_id,cause_event_id) VALUES(?,?,?)'
const eventLifeClear = 'DELETE FROM event_life_sources WHERE world_id=? AND event_id=?'
const effectInsert = `INSERT INTO world_effects(world_id,id,event_id,target_type,target_id,target_instance_id,target_relationship_id,
  operation,path,value_json,rule_version) VALUES(?,?,?,?,?,?,?,?,?,?,?)`
const baselineInsert = `INSERT INTO effect_baselines(world_id,id,target_type,target_id,target_instance_id,target_relationship_id,path,value_json)
  VALUES(?,?,?,?,?,?,?,?)`
const relationLink = 'INSERT INTO relationship_events(world_id,relationship_id,event_id) VALUES(?,?,?)'
const outgoing = `SELECT id,from_id,to_id,kind,public_summary FROM relationships
  WHERE world_id=? AND from_id=? AND id>? ORDER BY id LIMIT 50`
const managedEventRelations = `SELECT id,from_id,to_id,kind,substr(public_summary,1,120) AS public_summary FROM relationships
  WHERE world_id=? AND id>? ORDER BY id LIMIT 51`
const managedEventCauses = `SELECT id,substr(summary,1,120) AS summary FROM world_events
  WHERE world_id=? AND status='committed' AND id>? ORDER BY id LIMIT 51`
const relationDimensions = 'SELECT trust,intimacy,understanding FROM relationships WHERE world_id=? AND id=?'
const relationEvents = 'SELECT event_id FROM relationship_events WHERE world_id=? AND relationship_id=? AND event_id>? ORDER BY event_id LIMIT ?'
const relationshipHeader = `SELECT id,world_id,revision,from_id,to_id,kind,public_summary,trust_baseline,dimension_rule_version,
  trust,intimacy,understanding FROM relationships WHERE world_id=? AND id=?`
const baselineValue = `SELECT mood,energy,location FROM character_instances WHERE world_id=? AND id=?`
const provenanceSources = dependentQueries.eventSources.replace('LIMIT 128','LIMIT 50')
const provenanceGrants = dependentQueries.eventLifeSources.replace('LIMIT 128','LIMIT 50')
const deniedEventGrant = `WITH ${grantAccess}
  SELECT 1 FROM event_life_sources s CROSS JOIN access WHERE s.world_id=? AND s.event_id=?
    AND NOT ${grantAllowed} LIMIT 1`
export const eventQueries = [ownerActivityIdentity, ownerPrivateScene, ownerPrivateSceneMessages, ...Object.values(ownerActivityQueries), ownerGroupScene, graphRoot, ...Object.values(graphQueries), outgoing, managedEventRelations, managedEventCauses, relationDimensions, pathHasEffects, contextCandidates, contextBody, eventMembership, targetEvents, eventCharacters, effectInput, eventIdentity, originRows, provenanceSources, provenanceGrants, deniedEventGrant, relation.get, relationEvents, relationshipHeader, baselineValue]
export const eventWrites = [eventInsert, eventStatus, eventParticipant, eventSource, eventCause, eventLifeClear,
  effectInsert, baselineInsert, relationLink, ...relation.writeStatements]

/** @param {Event} event */
function eventExtensions(event) {
  const { id: _id, worldId: _worldId, status: _status, visibility: _visibility, summary: _summary,
    effectiveAt: _effectiveAt, recordedAt: _recordedAt, revision: _revision, causality: _causality,
    kind: _kind, replacesEventId: _replacesEventId, ...extensions } = event
  return JSON.stringify(extensions)
}


/** @param {Tx} tx @param {string} worldId @param {string} eventId @param {'committed'|'commit'|'propose'} mode */
async function* visitOrigins(tx, worldId, eventId, mode) {
  let present = false
  for await (const origin of visitRows(tx, originRows, [worldId, eventId], ['id'], 50)) {
    present ||= origin.id === eventId
    need(origin.status === 'committed' || (origin.status === 'candidate' && (mode === 'propose' || (mode === 'commit' && origin.id === eventId))), 'EVENT_CAUSE_UNAVAILABLE')
    if(origin.has_proof)yield String(origin.id)
  }
  need(present, 'EVENT_UNAVAILABLE')
}

/** @param {Tx} tx @param {string} worldId @param {string} id */
async function* visitEventRefs(tx, worldId, id) {
  for await (const row of visitRows(tx, provenanceSources, [worldId, id], ['message_id'], 50)) {
    const ref = { messageId: String(row.message_id), revision: Number(row.message_revision) }
    await sourceConversation(tx, worldId, ref)
    yield ref
  }
}

/** Collect proof without accessing event summaries or transcripts.
 * @param {Tx} tx @param {string} worldId @param {string} eventId @param {'committed'|'commit'|'propose'} mode */
export async function* visitEventProvenance(tx, worldId, eventId, mode = 'committed') {
  for await (const id of visitOrigins(tx, worldId, eventId, mode)) {
    for await (const ref of visitEventRefs(tx, worldId, id)) yield* visitSourceGrants(tx, worldId, ref)
    for await (const grant of visitRows(tx, provenanceGrants, [worldId, id], ['grant_id', 'grant_revision', 'fingerprint'], 50)) {
      yield { grantId: String(grant.grant_id), instanceId: String(grant.instance_id), moduleId: /** @type {LifeSource['moduleId']} */ (grant.module_id),
        revision: Number(grant.grant_revision), fingerprint: String(grant.fingerprint) }
    }
  }
}

/** @param {Tx} tx @param {string} worldId @param {string} eventId @param {{instanceId:string,group:boolean,sharedMemory?:boolean}} scope */
async function assertEventAudience(tx, worldId, eventId, scope) {
  await assertActor(tx, worldId, scope.instanceId)
  const [metadata] = await tx.query(eventRole, [worldId, eventId])
  need(metadata?.status === 'committed' && (!scope.group || metadata.visibility === 'public'), 'EVENT_CONTEXT_DENIED')
  if (!scope.sharedMemory) {
    const [member] = await tx.query(eventMembership, [worldId, eventId, scope.instanceId])
    need(member, 'EVENT_CONTEXT_DENIED')
  }
}

/** @param {Tx} tx @param {string} worldId @param {string} eventId @param {{instanceId:string,group:boolean,sharedMemory?:boolean}} scope */
export async function assertEventProvenance(tx, worldId, eventId, scope) {
  await assertDomainArrayOrder(tx,worldId)
  await assertEventAudience(tx, worldId, eventId, scope)
  const access = { worldId, ...scope, remember: true }
  for await (const id of visitOrigins(tx, worldId, eventId, 'committed')) {
    for await (const ref of visitEventRefs(tx, worldId, id)) await requireSourceGrants(tx, ref, access)
    const denied = await tx.query(deniedEventGrant, [...grantBindings(access), worldId, id])
    need(denied.length === 0, 'KANATA_LIFE_PERMISSION_DENIED')
  }
}

/** @param {Tx} tx @param {string} worldId @param {string} eventId @param {{instanceId:string,group:boolean,sharedMemory?:boolean}} scope */
export async function* visitAuthorizedEventSources(tx, worldId, eventId, scope) {
  await assertEventProvenance(tx, worldId, eventId, scope)
  yield* visitEventProvenance(tx, worldId, eventId)
}

const eventRole = 'SELECT status,visibility,revision FROM world_events WHERE world_id=? AND id=?'
/** @param {Tx} tx @param {string} worldId @param {{id:string,revision:number}} entry
 * @param {{instanceId:string,group:boolean}} scope @param {(source:LifeSource)=>Promise<void>} visit */
export async function visitEventPromptGrants(tx, worldId, entry, scope, visit) {
  const [row] = await tx.query(eventRole, [worldId, entry.id])
  need(row?.revision === entry.revision, 'EVENT_CONTEXT_DENIED')
  for await (const source of visitAuthorizedEventSources(tx, worldId, entry.id, scope)) await visit(source)
}
const managedEvent = 'SELECT id,summary,status,revision,kind,effective_at FROM world_events WHERE world_id=? AND id=?'
eventQueries.push(eventRole,managedEvent)

/** @param {Tx} tx @param {Event} event */
export async function insertEvent(tx, event) {
  await assertDomainArrayOrder(tx,event.worldId)
  const { id, worldId, effectiveAt, recordedAt, participantIds, causedByEventIds, sourceRefs } = event
  validateId(id, 'eventId')
  need(nonemptyText(event.summary) && event.summary.length <= 2000 && safeInteger(effectiveAt) && safeInteger(recordedAt),
    'INVALID_EVENT_FIELDS')
  await withEventProof(tx, proposalSources(tx, event), async () => {
    await authorizeEventProof(tx, worldId, characterParticipants(tx, event), event.visibility !== 'private')
    await writeOne(tx, eventInsert, [worldId, id, event.status, event.visibility, event.summary, effectiveAt, recordedAt, event.revision,
      event.causality ?? null, event.kind ?? null, event.action?.instanceId ?? null, event.action?.relationshipId ?? null,
      event.action?.location ?? null, event.replacesEventId ?? null, eventExtensions(event)])
    for (const member of participantIds) await writeOne(tx, eventParticipant, [worldId, id, member])
    for (const ref of sourceRefs) await writeOne(tx, eventSource, [worldId, id, ref.messageId, ref.revision])
    for (const cause of causedByEventIds) await writeOne(tx, eventCause, [worldId, id, cause])
    await storeEventProof(tx, worldId, id)
  })
  return event
}

/** @param {Tx} tx @param {Event} event */
async function* proposalSources(tx, event) {
  yield* event.lifeSources ?? []
  for (const ref of event.sourceRefs) {
    await sourceConversation(tx, event.worldId, ref)
    yield* visitSourceGrants(tx, event.worldId, ref)
  }
  for (const cause of event.causedByEventIds) yield* visitEventProvenance(tx, event.worldId, cause, 'propose')
}

/** @param {Tx} tx @param {string} worldId @param {string} id @param {string} sql */
async function* correctionItems(tx, worldId, id, sql) {
  let after = -1
  for (;;) {
    const page = await tx.query(sql,[worldId,id,after])
    for (const row of page) yield JSON.parse(String(row.item))
    if (page.length < 50) return
    after = Number(page[page.length-1].position)
  }
}

/** @param {Tx} tx @param {string} worldId @param {string} id */
async function* correctedSources(tx, worldId, id) {
  yield* correctionItems(tx,worldId,id,correctionTags)
  for await (const ref of correctionItems(tx,worldId,id,correctionSourceRefs)) {
    await sourceConversation(tx,worldId,ref)
    yield* visitSourceGrants(tx,worldId,ref)
  }
  for await (const cause of correctionItems(tx,worldId,id,correctionCauses)) {
    yield* visitEventProvenance(tx,worldId,cause,'propose')
  }
}

/** @param {Tx} tx @param {string} worldId @param {string} id @param {string} summary @param {Tools} tools */
async function prepareCorrection(tx,worldId,id,summary,tools) {
  const original = found((await tx.query(effectInput,[worldId,id]))[0],'EVENT_UNAVAILABLE')
  const [audit] = await tx.query(eventAuditSupport,[worldId,id,original.revision])
  need(audit && Number(audit.supported)>=0,'KANATA_SQLITE_INTEGRITY_FAILED')
  return async () => {
    const replacementId = tools.id(), recordedAt = tools.clock()
    validateId(replacementId,'eventId')
    need(safeInteger(recordedAt) && safeInteger(Number(original.effective_at)),'INVALID_EVENT_FIELDS')
    await withEventProof(tx,correctedSources(tx,worldId,id),async () => {
      await authorizeEventProof(tx,worldId,storedCharacters(tx,worldId,id),original.visibility!=='private')
      await writeOne(tx,insertEventCorrection,[replacementId,summary,recordedAt,worldId,id])
      for (const sql of eventCorrectionLinks) await tx.execute(sql,[replacementId,worldId,id])
      await storeEventProof(tx,worldId,replacementId)
    })
    return replacementId
  }
}

/** @param {Tx} tx @param {Event} event */
async function* characterParticipants(tx, event) {
  for (const id of event.participantIds) {
    const [person] = await tx.query(participantKind, [event.worldId, id])
    if (person?.kind === 'character') yield id
  }
}
const participantKind = 'SELECT kind FROM participants WHERE world_id=? AND id=?'
eventQueries.push(participantKind)

/** @param {Effect} effect */
function targetValues({ targetType, targetId }) {
  return [targetType, targetId, targetType === 'instance' ? targetId : null, targetType === 'relationship' ? targetId : null]
}

/** @param {Tx} tx @param {Effect} effect @param {Tools} tools */
async function insertEffect(tx, effect, tools) {
  assertKanataEffectExecutable(effect)
  const values = [effect.worldId, effect.targetType, effect.targetId, effect.path]
  const [baseline] = await tx.query(dependentQueries.baseline, values)
  if (!baseline) {
    const [existing] = await tx.query(pathHasEffects, values)
    need(!existing, 'EVENT_BASELINE_REQUIRED')
    const target = effect.targetType === 'instance'
      ? (await tx.query(baselineValue, [effect.worldId, effect.targetId]))[0]
      : await relation.read(tx, [effect.worldId, effect.targetId])
    const field = effect.path.split('.')[1]
    const record = /** @type {Record<string, unknown>|null|undefined} */ (target)
    need(record && Object.hasOwn(record, field), 'EVENT_TARGET_UNAVAILABLE')
    await writeOne(tx, baselineInsert, [effect.worldId, tools.id(), ...targetValues(effect), effect.path, JSON.stringify(record?.[field])])
  }
  await writeOne(tx, effectInsert, [effect.worldId, effect.id, effect.eventId, ...targetValues(effect), effect.operation, effect.path,
    JSON.stringify(effect.value), effect.ruleVersion])
}

/** @param {Tx} tx @param {Pick<Event,'id'|'worldId'|'revision'>} previous @param {Tools} tools */
export async function commitEvent(tx, {id,worldId,revision}, tools) {
  await assertDomainArrayOrder(tx,worldId)
  const row = found((await tx.query(effectInput, [worldId,id]))[0], 'EVENT_UNAVAILABLE')
  need(row.status === 'candidate' && row.revision === revision, 'EVENT_COMMIT_CONFLICT')
  const scope = [worldId,id,revision]
  const [audit] = await tx.query(eventAuditSupport, scope)
  need(audit && Number(audit.supported) >= 0, 'KANATA_SQLITE_INTEGRITY_FAILED')
  const action = {
    ...(row.action_instance_id !== null && {instanceId:String(row.action_instance_id)}),
    ...(row.action_relationship_id !== null && {relationshipId:String(row.action_relationship_id)}),
    ...(row.action_location !== null && {location:String(row.action_location)}),
  }
  const effects = await withEventProof(tx, visitEventProvenance(tx,worldId,id,'commit'), async () => {
    await authorizeEventProof(tx,worldId,storedCharacters(tx,worldId,id),row.visibility !== 'private')
    const effects = await calculateEffects(tx, {id,worldId,kind:/** @type {Event['kind']} */ (row.kind),action}, tools)
    const auditId = tools.id()
    await writeOne(tx,eventStatus,['committed',...scope])
    const committed = [worldId,id,revision+1]
    need((await tx.execute(writeEventCommitAudit,[auditId,tools.clock(),'candidate',...committed])).affectedRows === 1,
      'KANATA_SQLITE_INTEGRITY_FAILED')
    await writeOne(tx, updateEventFromAudit, [auditId,...committed])
    await tx.execute(eventLifeClear, [worldId,id])
    await tx.execute(storeEventProofLinks,[worldId,id])
    return effects
  })
  await publishEffects(tx,worldId,id,effects,tools)
}

/** @param {Tx} tx @param {string} worldId @param {string} id */
async function* storedCharacters(tx, worldId, id) {
  for await (const row of visitRows(tx,eventCharacters,[worldId,id],['participant_id'],50)) yield String(row.participant_id)
}

/** @param {Tx} tx @param {Pick<Event,'id'|'worldId'|'kind'|'action'>} event @param {Tools} tools */
export async function calculateEffects(tx, event, tools) {
  const { worldId, id, action } = event
  const relationships = []
  const instances = []
  const target = action?.relationshipId ? await relation.read(tx, [worldId, action.relationshipId]) : null
  if (target) {
    const { trust, intimacy, understanding, ...fields } = target
    relationships.push({ ...fields, dimensions: { trust, intimacy, understanding }, sourceEventIds: [] })
  }
  for (const instanceId of new Set([action?.instanceId, target?.fromId])) {
    const row = instanceId && await instanceTable.read(tx, [worldId, instanceId])
    if (row) instances.push(unpackInstance(row))
  }
  const participantIds = []
  for (const member of new Set([action?.instanceId,target?.fromId,target?.toId])) {
    if (member && (await tx.query(eventMembership,[worldId,id,member])).length) participantIds.push(member)
  }
  return eventEffects({ relationships, instances }, {...event,participantIds}, tools.id)
}

/** @param {Tx} tx @param {string} worldId @param {string} id @param {Effect[]} effects @param {Tools} tools */
async function publishEffects(tx, worldId, id, effects, tools) {
  for (const effect of effects) await insertEffect(tx, effect, tools)
  await rebuildEventEffects(tx, dependentQueries.eventEffectPaths, [worldId, id])
  for (const targetId of new Set(effects.filter(effect => effect.targetType === 'relationship').map(effect => effect.targetId))) {
    await writeOne(tx, relationLink, [worldId, targetId, id])
  }
}

/** @param {Tx} tx @param {string} worldId @param {string} id @param {{instanceId:string,group:boolean}} scope */
async function authorizedEventProof(tx, worldId, id, scope) {
  try {
    await assertEventProvenance(tx, worldId, id, scope)
    return true
  }
  catch (error) {
    if (!deniedContext.has(/** @type {{code?:string}} */ (error).code ?? '')) throw error
    return null
  }
}

/** @param {Tx} tx @param {string} worldId @param {string} targetId @param {{instanceId:string,group:boolean}} scope */
async function targetVisible(tx, worldId, targetId, scope) {
  for await (const row of visitRows(tx, targetEvents, [worldId, targetId], ['event_id'])) {
    try {
      await assertEventProvenance(tx, worldId, String(row.event_id), scope)
    } catch (error) {
      if (!deniedContext.has(/** @type {{code?:string}} */ (error).code ?? '')) throw error
      return false
    }
  }
  return true
}
/** @param {Operation} operation @param {Tools} tools */
export function createKanataEventRepository(operation, tools) {
  /** @param {Tx} tx @param {Omit<Event,'id'|'status'|'revision'|'recordedAt'>} fields @param {string} commandId */
  async function proposeCommand(tx, fields, commandId) {
    await assertWritableWorld(tx, fields.worldId)
    return executeOnce(tx, ['event:propose', fields.worldId, commandId], fields, async () => {
      const event = await insertEvent(tx, { ...cloneKanataJson(fields), id: tools.id(), revision: 1, status: 'candidate',
        recordedAt: tools.clock(), causality: fields.causality ?? 'explicit' })
      return event.id
    })
  }
  /** @param {Tx} tx @param {string} worldId @param {string} id @param {number} revision */
  async function commitCommand(tx, worldId, id, revision) {
    await assertWritableWorld(tx, worldId)
    return executeOnce(tx, ['event:commit', worldId, id, String(revision)], revision, async () => {
      await commitEvent(tx, {id,worldId,revision}, tools)
      return id
    })
  }
  /** @param {Tx} tx @param {string} worldId @param {string} id
   * @returns {Promise<import('./kanataDomainTypes').KanataEventAcknowledgement>} */
  async function acknowledgement(tx, worldId, id) {
    found((await tx.query(eventIdentity,[worldId,id]))[0],'EVENT_UNAVAILABLE')
    return {id}
  }
  return {
    ...createEventRead(operation, assertEventProvenance),
    /** Owner-only, bounded view; no raw transcript or character context.
     * @param {string} worldId @param {'ordinary'|'god'} mode
     * @param {{worldId:string,mode:'ordinary'|'god',before:number}|null} [cursor] */
    userActivityPage: (worldId,mode,cursor=null) => operation.transaction(async tx=>{
      need(mode==='ordinary'||mode==='god','EVENT_ACTIVITY_MODE_INVALID')
      validateId(worldId,'worldId')
      if(cursor) need(cursor.worldId===worldId&&cursor.mode===mode&&safeInteger(cursor.before),'EVENT_ACTIVITY_CURSOR_INVALID')
      const [identity]=await tx.query(ownerActivityIdentity,[worldId])
      need(identity,'EVENT_ACTIVITY_OWNER_REQUIRED')
      await assertDomainArrayOrder(tx,worldId)
      const rows=await tx.query(ownerActivityQueries[mode],[worldId,String(identity.id),cursor?.before??null])
      const entries=rows.slice(0,30).map(row=>{
        const preview=Array.from(String(row.preview))
        return {id:String(row.id),status:String(row.status),visibility:String(row.visibility),
          effectiveAt:Number(row.effective_at),revision:Number(row.revision),
          summary:preview.slice(0,2000).join(''),truncated:preview.length>2000,privateScene:row.private_scene===1,groupScene:row.group_scene===1}
      })
      return {entries,cursor:rows.length>30?{worldId,mode,before:Number(rows[29].ordinal)}:null}
    }),
    /** Explicit owner management read for one committed event, not a conversation reader.
     * @param {string} worldId @param {'ordinary'|'god'} mode @param {string} eventId */
    userActivityPrivateScene: (worldId,mode,eventId)=>operation.transaction(async tx=>{
      need(mode==='god','EVENT_ACTIVITY_SCENE_DENIED')
      validateId(worldId,'worldId')
      validateId(eventId,'eventId')
      const [identity]=await tx.query(ownerActivityIdentity,[worldId])
      need(identity,'EVENT_ACTIVITY_OWNER_REQUIRED')
      await assertDomainArrayOrder(tx,worldId)
      const tasks=await tx.query(ownerPrivateScene,[worldId,eventId])
      need(tasks.length===1,'EVENT_ACTIVITY_SCENE_DENIED')
      const rows=await tx.query(ownerPrivateSceneMessages,[worldId,eventId,String(tasks[0].id),String(tasks[0].conversation_id)])
      // Do not publish a partial or stale scene after edits/deletion/revocation.
      need(rows.length===2&&rows.every(row=>Array.from(String(row.preview)).length<=4000&&Array.from(String(row.sender_name_snapshot)).length<=256),'EVENT_ACTIVITY_SCENE_UNAVAILABLE')
      return {eventId,entries:rows.map(row=>({id:String(row.id),senderName:String(row.sender_name_snapshot),
        content:String(row.preview),createdAt:Number(row.created_at)}))}
    }),
    /** Resolve only the current social event's group. Never expose a private
     * character conversation or a stale/deleted source as a navigation target.
     * @param {string} worldId @param {'ordinary'|'god'} mode @param {string} eventId */
    userActivityGroup: (worldId,mode,eventId)=>operation.transaction(async tx=>{
      need(mode==='god','EVENT_ACTIVITY_GROUP_DENIED')
      validateId(worldId,'worldId');validateId(eventId,'eventId')
      const [identity]=await tx.query(ownerActivityIdentity,[worldId])
      need(identity,'EVENT_ACTIVITY_OWNER_REQUIRED')
      await assertDomainArrayOrder(tx,worldId)
      const tasks=await tx.query(ownerGroupScene,[worldId,String(identity.id),eventId])
      need(tasks.length===1,'EVENT_ACTIVITY_GROUP_DENIED')
      const task=tasks[0],conversationId=String(task.conversation_id)
      const current=await tx.query(ownerPrivateSceneMessages,[worldId,eventId,String(task.id),conversationId])
      need(current.length===2,'EVENT_ACTIVITY_GROUP_UNAVAILABLE')
      return {worldId,conversationId,eventId}
    }),
    ...createEventRevocation(operation,tools,(tx,plan,summary)=>
      prepareCorrection(tx,plan.worldId,plan.eventId,summary,tools)),
    /** @param {string} worldId @param {string} after */
    proposalRelations: (worldId,after='') => operation.transaction(async tx=>{
      await assertWritableWorld(tx,worldId)
      if(after)validateId(after,'cursor')
      const rows=await tx.query(managedEventRelations,[worldId,after])
      const entries=rows.slice(0,50).map(row=>({id:String(row.id),fromId:String(row.from_id),toId:String(row.to_id),
        title:String(row.public_summary||row.kind)}))
      return {entries,cursor:rows.length>50?entries[49].id:null}
    }),
    /** @param {string} worldId @param {string} after */
    proposalCauses: (worldId,after='') => operation.transaction(async tx=>{
      await assertWritableWorld(tx,worldId)
      if(after)validateId(after,'cursor')
      const rows=await tx.query(managedEventCauses,[worldId,after])
      const entries=rows.slice(0,50).map(row=>({id:String(row.id),title:String(row.summary)}))
      return {entries,cursor:rows.length>50?entries[49].id:null}
    }),
    /** @param {string} worldId @param {string} eventId */
    managedEvent: (worldId,eventId) => operation.transaction(async tx=>{
      await assertDomainArrayOrder(tx,worldId)
      validateId(worldId,'worldId')
      validateId(eventId,'eventId')
      const [row]=await tx.query(managedEvent,[worldId,eventId])
      return row?{id:String(row.id),summary:String(row.summary),revision:Number(row.revision),
        status:String(row.status),kind:row.kind??'note',effectiveAt:Number(row.effective_at)}:null
    }),
    /** @param {string} worldId @param {string} eventId @param {'cause'|'consequence'} direction
     * @param {import('./kanataDomainTypes').KanataEventGraphCursor} [cursor] */
    graphPage: (worldId, eventId, direction, cursor) => operation.transaction(async tx => {
      await assertDomainArrayOrder(tx,worldId)
      validateId(worldId, 'worldId')
      validateId(eventId, 'eventId')
      need(Object.hasOwn(graphQueries, direction), 'EVENT_GRAPH_DIRECTION_INVALID')
      const [root] = await tx.query(graphRoot, [worldId, eventId])
      need(root, 'EVENT_UNAVAILABLE')
      const rootRevision = Number(root.revision)
      if (cursor) {
        validateId(cursor.after, 'cursor')
        need(cursor.worldId === worldId && cursor.eventId === eventId && cursor.direction === direction
          && cursor.rootRevision === rootRevision, 'EVENT_GRAPH_CURSOR_STALE')
      }
      const rows = await tx.query(graphQueries[direction], [worldId, eventId, cursor?.after ?? '', 51])
      const entries = rows.slice(0, 50).map(row => ({
        id: String(row.id), revision: Number(row.revision), effectiveAt: Number(row.effective_at),
        status: /** @type {Event['status']} */ (row.status),
      }))
      return { entries, cursor: rows.length > 50 ? { worldId, eventId, direction, rootRevision, after: entries[49].id } : null }
    }),
    /** @param {string} worldId @param {{instanceId:string,group:boolean}} scope @param {readonly string[]} targets */
    context: (worldId, scope, targets) => operation.transaction(async tx => {
      await assertDomainArrayOrder(tx,worldId)
      await assertActor(tx, worldId, scope.instanceId)
      const events = []
      let before = Number.MAX_SAFE_INTEGER
      while (events.length < 12) {
        const page = await tx.query(contextCandidates, [worldId, scope.instanceId, Number(scope.group), before])
        for (const row of page) {
          const id = String(row.id)
          if (!await authorizedEventProof(tx, worldId, id, scope)) continue
          const [event] = await tx.query(contextBody, [worldId, id])
          const body = found(event, 'EVENT_UNAVAILABLE')
          events.unshift({ id, summary: String(body.summary), effectiveAt: Number(body.effective_at), revision: Number(body.revision) })
          if (events.length === 12) break
        }
        if (page.length < 50) break
        before = Number(page[page.length - 1].ordinal)
      }
      const hiddenTargetIds = new Set()
      for (const targetId of targets) {
        if (!await targetVisible(tx, worldId, targetId, scope)) hiddenTargetIds.add(targetId)
      }
      return { events, hiddenTargetIds }
    }),
    /** @param {string} worldId @param {{instanceId:string,group:boolean}} scope @param {number} byteBudget */
    relationshipContext: (worldId, scope, byteBudget) => operation.transaction(async tx => {
      await assertDomainArrayOrder(tx,worldId)
      await assertActor(tx, worldId, scope.instanceId)
      need(safeInteger(byteBudget, 1) && byteBudget <= 64000, 'INVALID_CONTEXT_BUDGET')
      const relationships = []
      const hiddenTargetIds = new Set()
      const encoder = new TextEncoder()
      let bytes = 2
      let cursor = ''
      for (;;) {
        const page = await tx.query(outgoing, [worldId, scope.instanceId, cursor])
        for (const row of page) {
          const id = String(row.id), toId = String(row.to_id), publicSummary = String(row.public_summary)
          const kind = /** @type {Relationship['kind']} */ (row.kind)
          const visible = await targetVisible(tx, worldId, id, scope)
          const [state] = visible ? await tx.query(relationDimensions, [worldId, id]) : []
          const dimensions = state ? { trust: Number(state.trust), intimacy: Number(state.intimacy), understanding: Number(state.understanding) } : undefined
          bytes += Number(relationships.length > 0) + encoder.encode(JSON.stringify({
            target: toId, kind, summary: publicSummary, ...(dimensions ? { dimensions } : { dynamicStateUnavailable: true }),
          })).length
          need(bytes <= byteBudget, 'CONTEXT_BUDGET_EXCEEDED')
          if (!visible) hiddenTargetIds.add(id)
          relationships.push({ id, worldId, fromId: scope.instanceId, toId, kind, publicSummary, dimensions })
        }
        if (page.length < 50) return { relationships, hiddenTargetIds }
        cursor = String(page[page.length - 1].id)
      }
    }),
    /** @param {Omit<Event,'id'|'status'|'revision'|'recordedAt'>} fields @param {string} commandId */
    proposeAcknowledged: (fields, commandId) => operation.transaction(async tx =>
      acknowledgement(tx,fields.worldId,await proposeCommand(tx,fields,commandId))),
    /** @param {string} worldId @param {string} id @param {number} revision */
    commitAcknowledged: (worldId,id,revision) => operation.transaction(async tx =>
      acknowledgement(tx,worldId,await commitCommand(tx,worldId,id,revision))),
    /** @param {Relationship} value */
    createRelationship: value => operation.transaction(async tx => {
      await assertWritableWorld(tx, value.worldId)
      need(value.revision === 1 && !value.sourceEventIds.length, 'KANATA_RELATIONSHIP_INVALID')
      const { dimensions, sourceEventIds: _sourceEventIds, ...fields } = value
      await executeOnce(tx, ['relation:create', value.worldId, value.id], value, async () => {
        await relation.create(tx, { ...fields, ...dimensions })
        return value.id
      })
    }),
    /** @param {string} worldId @param {string} id */
    relationship: (worldId,id) => operation.transaction(async tx=>{
      await assertDomainArrayOrder(tx,worldId)
      validateId(worldId,'worldId')
      validateId(id,'relationshipId')
      const [row]=await tx.query(relationshipHeader,[worldId,id])
      if(!row)return null
      return {id,worldId,fromId:String(row.from_id),toId:String(row.to_id),kind:row.kind,
        revision:Number(row.revision),publicSummary:String(row.public_summary),trustBaseline:row.trust_baseline,
        dimensionRuleVersion:Number(row.dimension_rule_version),
        dimensions:{trust:Number(row.trust),intimacy:Number(row.intimacy),understanding:Number(row.understanding)}}
    }),
    /** @param {string} worldId @param {string} id @param {import('./kanataDomainTypes').KanataRelationshipEventCursor} [cursor]
     * @param {number} [limit] */
    relationshipEvents: (worldId,id,cursor,limit=50) => operation.transaction(async tx=>{
      await assertDomainArrayOrder(tx,worldId)
      validateId(worldId,'worldId')
      validateId(id,'relationshipId')
      const [row]=await tx.query(relationshipHeader,[worldId,id])
      need(row,'RELATIONSHIP_UNAVAILABLE')
      const relationshipRevision=Number(row.revision)
      if(cursor){
        validateId(cursor.after,'cursor')
        need(cursor.worldId===worldId&&cursor.relationshipId===id&&cursor.relationshipRevision===relationshipRevision,
          'RELATIONSHIP_EVENT_CURSOR_STALE')
      }
      const rows=await tx.query(relationEvents,[worldId,id,cursor?.after??'',pageLimit(limit)+1])
      const entries=rows.slice(0,limit).map(link=>String(link.event_id))
      return {entries,cursor:rows.length>limit?{worldId,relationshipId:id,relationshipRevision,after:entries[limit-1]}:null}
    }),
  }
}
