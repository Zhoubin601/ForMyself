import {nativeMemoryReviewQueries} from '../src/application/kanataP7NativeMemoryReview.js'
import {nativeActualContactQueries} from '../src/application/kanataP7NativeActualContact.js'
import {sqliteMemoryPlanQueries} from '../src/application/kanataP7SqliteMemoryPlan.js'
import {sqliteSummaryQueries} from '../src/application/kanataP7SqliteSummaryPlan.js'
import {nativeSocialSceneQueries} from '../src/application/kanataP7NativeSocialScene.js'
import {effectAuditQueries} from '../src/features/chat/storage/sqlite/kanataEffectAuditRead.js'
import {effectAuditStorageQueries,effectAuditStorageWrites} from '../src/features/chat/storage/sqlite/kanataEffectAuditStorage.js'
import { createHash } from 'node:crypto'
import { mkdir, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import {
  KANATA_SCHEMA_APPLICATION_ID, KANATA_SCHEMA_MIGRATIONS,
  KANATA_SCHEMA_VERSION, KANATA_REGISTRY_VALIDATION_QUERIES,
} from '../src/features/chat/storage/sqlite/kanataSchema.js'
import { KANATA_AUDIT_VALIDATION_QUERIES } from '../src/features/chat/storage/sqlite/kanataSchemaHardening.js'
import { arrayOrderQueries } from '../src/features/chat/storage/sqlite/kanataArrayOrder.js'
import { eventWorldSignatureQueries } from '../src/features/chat/storage/sqlite/kanataEventWorldSignature.js'
import { eventPlanDdl, eventPlanWrites, eventPlanQueries } from '../src/features/chat/storage/sqlite/kanataEventPlanOrder.js'
import { KANATA_SCHEMA_SQL as schema, kanataSchemaObjectsAt } from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import { conversationQueries, conversationWrites, messageQueries, messageWrites } from '../src/features/chat/storage/sqlite/kanataRepositorySql.js'
import { dependentQueries, dependentWrites, updateEffectValue } from '../src/features/chat/storage/sqlite/kanataMessageDependentsSql.js'
import { historyArchiveQueries, historyArchiveWrites } from '../src/features/chat/storage/sqlite/kanataHistoryArchive.js'
import { deferredReplyQueries, deferredReplyWrites } from '../src/features/chat/storage/sqlite/kanataDeferredReplySql.js'

import { replyProofDdl, replyProofQueries, replyProofWrites } from '../src/features/chat/storage/sqlite/kanataReplyProvenance.js'
import { messageSnapshotQueries, messageSnapshotWrites, messageSnapshotDdl } from '../src/features/chat/storage/sqlite/kanataMessageSnapshot.js'
import { messageDetailQueries } from '../src/features/chat/storage/sqlite/kanataMessageDetailRead.js'
import { receiptQuery, receiptWrite } from '../src/features/chat/storage/sqlite/kanataDomainRows.js'
import { worldCopyDdl, worldQueries, worldWrites } from '../src/features/chat/storage/sqlite/kanataWorldRepository.js'
import { characterQueries, characterWrites } from '../src/features/chat/storage/sqlite/kanataCharacterRepository.js'
import { lorebookQueries, lorebookWrites } from '../src/features/chat/storage/sqlite/kanataLorebookRepository.js'
import { provenanceQueries } from '../src/features/chat/storage/sqlite/kanataProvenance.js'
import { memoryQueries, memoryWrites } from '../src/features/chat/storage/sqlite/kanataMemoryRepository.js'
import { eventRevocationQueries, eventRevocationWrites } from '../src/features/chat/storage/sqlite/kanataEventRevocation.js'
import { eventReadQueries } from '../src/features/chat/storage/sqlite/kanataEventRead.js'
import { eventSnapshotQueries, eventSnapshotWrites, eventIntegrityDdl } from '../src/features/chat/storage/sqlite/kanataEventSnapshot.js'
import { eventProofDdl, eventProofQueries, eventProofWrites } from '../src/features/chat/storage/sqlite/kanataEventProof.js'
import { eventQueries, eventWrites } from '../src/features/chat/storage/sqlite/kanataEventRepository.js'
import { autonomyQueries, autonomyWrites } from '../src/features/chat/storage/sqlite/kanataAutonomyRepository.js'
import { virtualScheduleControlQueries,virtualScheduleControlWrites } from '../src/features/chat/storage/sqlite/kanataVirtualScheduleControl.js'
import {worldPolicyControlQueries,worldPolicyControlWrites} from '../src/features/chat/storage/sqlite/kanataWorldPolicyControl.js'
import {candidateEventPreviewSql,candidateEventActorSql,candidateEventRelationshipSql,candidateEventAuditSql,candidateEventEffectCountSql,candidateEventRelationOriginSql,candidateEventCommittedEffectsSql} from '../src/application/kanataP7NativeCandidateEvent.js'
import {eventManagementReplacementProof,eventManagementAuditProof,eventManagementOutcomeAuditProof,eventManagementOutcomeReplacementProof} from '../src/application/kanataP7NativeEventManagement.js'
import {manualWindowProof} from '../src/application/kanataP7NativeManualWindow.js'
import {taskReadDdl,taskReadQueries,taskReadWrites} from '../src/features/chat/storage/sqlite/kanataTaskRead.js'
import {taskSourceProofQueries} from '../src/features/chat/storage/sqlite/kanataTaskSourceProof.js'
import { usageQueries, usageWrites } from '../src/features/chat/storage/sqlite/kanataUsageRepository.js'

import { chatViewQueries } from '../src/features/chat/storage/sqlite/kanataChatViewRepository.js'

import { managementViewQueries } from '../src/features/chat/storage/sqlite/kanataManagementViewRepository.js'

import { bindingQueries, bindingWrites } from '../src/features/chat/storage/sqlite/kanataRoleBindingRepository.js'

const output = process.argv[2]
if (!output) throw new Error('Catalog output directory required')
const statements = {}
const fingerprint = sql => createHash('sha256').update(sql, 'utf8').digest('hex')
function add(mode, phase, queries) {
  for (const sql of queries) {
    const id = fingerprint(sql)
    const previous = statements[id]
    if (previous && (previous.mode !== mode || previous.phase !== phase || previous.sql !== sql)) {
      throw new Error('Ambiguous SQLite catalog statement')
    }
    const tokens = sql.match(/'(?:''|[^'])*'|"(?:""|[^"])*"|\?/g) ?? []
    statements[id] = { mode, phase, sql, arity: tokens.filter(token => token === '?').length }
  }
}
add('query', 'schema', [
  schema.version, schema.foreignKeys, schema.applicationId, schema.objects, schema.journal, schema.times,
  schema.foreignKeyCheck, ...KANATA_AUDIT_VALIDATION_QUERIES, ...KANATA_REGISTRY_VALIDATION_QUERIES,
])
add('write', 'schema', [schema.insertJournal, schema.insertTime])
add('ddl', 'schema', [
  schema.setApplicationId,
  ...KANATA_SCHEMA_MIGRATIONS.flatMap(migration => [...migration.statements, schema.setVersion(migration.version)]),
])
add('ddl', 'business', [...eventPlanDdl, ...replyProofDdl, ...eventProofDdl, ...eventIntegrityDdl,...messageSnapshotDdl,...taskReadDdl, ...worldCopyDdl])
add('query', 'business', eventProofQueries)
add('query','business',taskSourceProofQueries)
add('write', 'business', eventProofWrites)
add('query', 'business', [...replyProofQueries,...messageSnapshotQueries,...messageDetailQueries])
// Bounded native foreground directory projection; no wide world rules or private settings.
add('query', 'business', [
  "SELECT id,substr(name,1,256) AS title FROM worlds WHERE coalesce(archived,0)=0 AND id>? ORDER BY id LIMIT ?",
  "SELECT c.id,c.world_id,substr(c.title,1,256) AS title FROM conversations c JOIN worlds w ON w.id=c.world_id WHERE c.world_id=? AND c.id>? AND coalesce(w.archived,0)=0 AND c.type IN ('private','group') ORDER BY c.id LIMIT ?",
])
// Scoped native directory edits; exact revision CAS and active world checks.
add('query', 'business', [
  "SELECT id,name AS title,revision FROM worlds WHERE id=? AND coalesce(archived,0)=0",
  "SELECT c.id,c.title,c.revision FROM conversations c JOIN worlds w ON w.id=c.world_id WHERE c.world_id=? AND c.id=? AND coalesce(w.archived,0)=0 AND c.type IN ('private','group')"
])
add('write', 'business', [
  "UPDATE worlds SET name=?,revision=revision+1 WHERE id=? AND revision=? AND coalesce(archived,0)=0",
  "UPDATE conversations SET title=?,revision=revision+1 WHERE world_id=? AND id=? AND revision=? AND type IN ('private','group') AND EXISTS (SELECT 1 FROM worlds w WHERE w.id=conversations.world_id AND coalesce(w.archived,0)=0)"
])
// Native creation verifies the registered world, identity and user participant.
add('query', 'business', ["SELECT w.id,w.name AS title,w.revision FROM worlds w JOIN world_identities i ON i.world_id=w.id AND i.id=w.identity_id JOIN participants p ON p.world_id=w.id AND p.id=i.id AND p.identity_id=i.id AND p.kind='user' AND p.instance_id IS NULL JOIN entity_ids ew ON ew.id=w.id AND ew.table_name='worlds' JOIN entity_ids ei ON ei.id=i.id AND ei.table_name='world_identities' WHERE w.id=? AND i.id=? AND i.user_id=? AND w.name=? AND w.time_zone=? AND w.created_at=? AND w.last_simulated_at=w.created_at AND w.rules='' AND w.revision=1 AND w.autonomy_enabled=0 AND w.proactive_enabled=0 AND w.notifications_enabled=0 AND w.default_chat_mode='daily' AND w.archived=0 AND w.extensions_json='{}' AND i.display_name='旅人' AND i.background='' AND i.revision=1 AND i.extensions_json='{}'"])
// Native character attachment selects a current card and verifies isolated private scope.
add('query', 'business', [
  "SELECT i.id AS identity_id FROM worlds w JOIN world_identities i ON i.world_id=w.id AND i.id=w.identity_id JOIN participants p ON p.world_id=w.id AND p.id=i.id AND p.kind='user' AND p.identity_id=i.id WHERE w.id=? AND coalesce(w.archived,0)=0 AND i.user_id=(SELECT user_id FROM dataset_metadata WHERE singleton=1)",
  "SELECT c.id,v.id AS version_id,substr(json_extract(v.definition_json,'$.name'),1,513) AS title FROM character_cards c JOIN card_versions v ON v.card_id=c.id AND v.id=c.current_version_id WHERE c.id=? AND v.id=? AND c.archived=0 AND json_type(v.definition_json,'$.name')='text'",
  "SELECT c.id,c.title,c.revision FROM conversations c JOIN worlds w ON w.id=c.world_id JOIN character_instances i ON i.world_id=w.id JOIN participants p ON p.world_id=w.id AND p.id=i.id AND p.kind='character' AND p.instance_id=i.id JOIN conversation_participants u ON u.world_id=w.id AND u.conversation_id=c.id AND u.participant_id=w.identity_id AND u.kind='user' AND u.ordinal=0 JOIN conversation_participants a ON a.world_id=w.id AND a.conversation_id=c.id AND a.participant_id=i.id AND a.kind='character' AND a.ordinal=1 JOIN entity_ids ei ON ei.id=i.id AND ei.table_name='character_instances' JOIN entity_ids ec ON ec.id=c.id AND ec.table_name='conversations' WHERE w.id=? AND i.id=? AND c.id=? AND i.card_id=? AND i.card_version_id=? AND c.title=? AND coalesce(w.archived,0)=0 AND i.revision=1 AND i.overrides_json='{}' AND i.mood='平静' AND i.energy=1 AND i.location='' AND i.autonomy_enabled=0 AND i.proactive_enabled=0 AND i.extensions_json='{}' AND c.type='private' AND c.mode='inherit' AND c.revision=1 AND c.last_read_at=0 AND c.max_speakers IS NULL AND c.max_messages IS NULL AND c.reply_timing_enabled IS NULL AND c.reply_wait_ms IS NULL AND c.extensions_json='{}' AND (SELECT count(*) FROM conversation_participants cp WHERE cp.world_id=w.id AND cp.conversation_id=c.id)=2 AND NOT EXISTS(SELECT 1 FROM messages m WHERE m.world_id=w.id AND m.conversation_id=c.id)"
])
// Only bounded active card/version labels reach the native picker.
add('query', 'business', ["SELECT c.id,v.id AS version_id,substr(json_extract(v.definition_json,'$.name'),1,513) AS title,json_type(v.definition_json,'$.name') AS name_type FROM character_cards c JOIN card_versions v ON v.card_id=c.id AND v.id=c.current_version_id WHERE c.archived=0 AND c.id>? ORDER BY c.id LIMIT ?"])
// Native group checks only selected same-world members and exact private-free group readback.
add('query', 'business', [
  "SELECT i.id FROM character_instances i JOIN participants p ON p.world_id=i.world_id AND p.id=i.id AND p.kind='character' AND p.instance_id=i.id WHERE i.world_id=? AND i.id=?",
  "SELECT c.id,c.title,c.revision FROM conversations c JOIN worlds w ON w.id=c.world_id JOIN entity_ids e ON e.id=c.id AND e.table_name='conversations' JOIN conversation_participants u ON u.world_id=w.id AND u.conversation_id=c.id AND u.participant_id=w.identity_id AND u.kind='user' AND u.ordinal=0 WHERE w.id=? AND c.id=? AND c.title=? AND coalesce(w.archived,0)=0 AND c.type='group' AND c.mode='inherit' AND c.revision=1 AND c.last_read_at=0 AND c.max_speakers IS NULL AND c.max_messages IS NULL AND c.reply_timing_enabled IS NULL AND c.reply_wait_ms IS NULL AND c.extensions_json='{}' AND (SELECT count(*) FROM conversation_participants p WHERE p.world_id=w.id AND p.conversation_id=c.id)=? AND NOT EXISTS(SELECT 1 FROM messages m WHERE m.world_id=w.id AND m.conversation_id=c.id)",
  "SELECT participant_id AS id FROM conversation_participants WHERE world_id=? AND conversation_id=? AND participant_id=? AND kind='character' AND ordinal=?"
])
// Native group picker: bounded labels of actors from the selected world only.
add('query', 'business', ["SELECT i.id,substr(coalesce(json_extract(i.overrides_json,'$.name'),json_extract(v.definition_json,'$.name')),1,513) AS title FROM character_instances i JOIN worlds w ON w.id=i.world_id JOIN card_versions v ON v.card_id=i.card_id AND v.id=i.card_version_id JOIN participants p ON p.world_id=i.world_id AND p.id=i.id AND p.kind='character' AND p.instance_id=i.id WHERE i.world_id=? AND coalesce(w.archived,0)=0 AND i.id>? ORDER BY i.id LIMIT ?"])
// Explicit authenticated conversation capability: type only.
add('query', 'business', ["SELECT c.type FROM conversations c JOIN worlds w ON w.id=c.world_id WHERE c.world_id=? AND c.id=? AND coalesce(w.archived,0)=0 AND c.type IN ('private','group')"])
add('write', 'business', [...replyProofWrites,...messageSnapshotWrites])
add('query', 'business', [...Object.values(messageQueries), ...Object.values(conversationQueries), ...Object.values(dependentQueries),
  ...Object.values(deferredReplyQueries), ...historyArchiveQueries])
add('write', 'business', [...Object.values(messageWrites), ...Object.values(conversationWrites),
  ...Object.values(dependentWrites), ...Object.values(updateEffectValue), ...Object.values(deferredReplyWrites), ...historyArchiveWrites])
add('query', 'business', [...taskReadQueries, ...eventPlanQueries, ...effectAuditStorageQueries, ...effectAuditQueries, ...arrayOrderQueries, ...eventWorldSignatureQueries, receiptQuery, ...worldQueries, ...characterQueries, ...lorebookQueries, ...provenanceQueries,
  ...memoryQueries, ...eventReadQueries, ...eventSnapshotQueries, ...eventQueries, ...eventRevocationQueries, ...autonomyQueries, ...virtualScheduleControlQueries, ...worldPolicyControlQueries, manualWindowProof, eventManagementReplacementProof,eventManagementAuditProof,eventManagementOutcomeAuditProof,eventManagementOutcomeReplacementProof,candidateEventPreviewSql,candidateEventActorSql,candidateEventRelationshipSql,candidateEventAuditSql,candidateEventEffectCountSql,candidateEventRelationOriginSql,candidateEventCommittedEffectsSql, ...Object.values(nativeSocialSceneQueries), ...Object.values(sqliteSummaryQueries), ...Object.values(sqliteMemoryPlanQueries), ...Object.values(nativeActualContactQueries), ...Object.values(nativeMemoryReviewQueries), ...usageQueries, ...chatViewQueries, ...managementViewQueries, ...bindingQueries])
add('write', 'business', [...taskReadWrites, ...effectAuditStorageWrites, ...eventPlanWrites, receiptWrite, ...worldWrites, ...characterWrites, ...lorebookWrites, ...memoryWrites,
  ...eventSnapshotWrites, ...eventWrites, ...eventRevocationWrites, ...autonomyWrites, ...virtualScheduleControlWrites, ...worldPolicyControlWrites, ...usageWrites, ...bindingWrites])
if (process.argv.includes('--synthetic')) {
  const {taskFixtureWrites,taskProofPlanQuery}=await import('../docs/qa/kanata-sqlite-m4/m4-r/event-compat/final-closeout/task-read-device.mjs')
  add('query','business',[taskProofPlanQuery])
  add('write','business',taskFixtureWrites)
  const {messageAuditSummary,messageAuditCount,messageFixtureWrites}=await import('../docs/qa/kanata-sqlite-m4/m4-r/event-compat/final-closeout/message-bounded-device.mjs')
  add('query','business',[messageAuditSummary,messageAuditCount])
  add('write','business',messageFixtureWrites)
  const {messageTextAppendSql}=await import('../docs/qa/kanata-sqlite-m4/m4-r/event-compat/final-closeout/message-text-device.mjs')
  add('write','business',[messageTextAppendSql])
  const {actionFixtureWrite,orderFixtureWrites,longAuditFixtureWrites}=await import('../docs/qa/kanata-sqlite-m4/m4-r/event-compat/final-closeout/event-semantics-device.mjs')
  add('write','business',[actionFixtureWrite,...orderFixtureWrites,...longAuditFixtureWrites])
  const { orderLegacyCounts, orderCounts, orderSchemaOrphan, orderBusinessOrphan, orderMutations } =
    await import('../docs/qa/kanata-sqlite-m4/m4-r/event-compat/final-closeout/schema005-device.mjs')
  add('query', 'schema', [orderLegacyCounts])
  add('write', 'schema', [orderSchemaOrphan])
  add('query', 'business', [orderCounts])
  add('write', 'business', [orderBusinessOrphan, ...orderMutations])
  const { m2FixtureCommands, auditInspection, fixtureWrites, futureSchema } = await import('../tests/helpers/kanataSqliteM2Fixture.js')
  const { growthSeedSql } = await import('../docs/qa/kanata-sqlite-m4/fixture.mjs')
  add('query', 'business', Object.values(auditInspection))
  add('query', 'business', [...eventRevocationQueries.slice(1,6), ...eventRevocationWrites]
    .map(sql => 'EXPLAIN QUERY PLAN ' + sql))
  const { memoryRows, memoryEdges, memoryWideSources, eventRows, eventEdges, eventFanout, replayEventRows, replayEffectRows, fanoutAuditInspection,
    fanoutAnalyze, fanoutClearStats, fanoutReloadStats, fanoutCyclePlan, grantOriginActors, grantOrigins, grantMessageTags,
    chatEventActor, chatEventSource, chatReplyTagCheck, eventReadEffects, eventReadAudits, eventReadRevision, eventReadShapeEdges, eventReadPublic } = await import('../docs/qa/kanata-sqlite-m4/completion/fixture.mjs')
  add('write', 'business', [eventReadEffects, eventReadAudits, eventReadRevision, eventReadShapeEdges, eventReadPublic])
  add('query', 'business', [fanoutAuditInspection, fanoutCyclePlan, chatReplyTagCheck])
  add('write', 'business', [fanoutClearStats])
  add('ddl', 'business', [fanoutAnalyze, fanoutReloadStats])
  add('write', 'business', [growthSeedSql, memoryRows, memoryEdges, memoryWideSources, eventRows, eventEdges, eventFanout, replayEventRows, replayEffectRows, grantOriginActors, grantOrigins, grantMessageTags, chatEventActor, chatEventSource])
  add('write', 'business', [...m2FixtureCommands().map(command => command.sql), ...Object.values(fixtureWrites)])
  add('ddl', 'business', [futureSchema])
}
if (process.argv.includes('--m5-synthetic')) {
  if (!process.argv.includes('--synthetic')) throw new Error('M5 requires the isolated synthetic catalog')
  const { m5Catalog } = await import('../docs/qa/kanata-sqlite-m5/catalog.mjs')
  const migration = await m5Catalog()
  add('query', 'business', migration.queries)
  add('write', 'business', migration.writes)
}
await mkdir(output, { recursive: true })
await writeFile(join(output, 'kanata-sqlite-catalog.json'), JSON.stringify({
  applicationId: KANATA_SCHEMA_APPLICATION_ID,
  version: KANATA_SCHEMA_VERSION,
  statements,
  schemas: Array.from({ length: KANATA_SCHEMA_VERSION + 1 }, (_, version) =>
    Object.fromEntries(kanataSchemaObjectsAt(version).map(({ name, type, sql }) => [name, [type, fingerprint(sql)]]))),
  journal: KANATA_SCHEMA_MIGRATIONS.map(({ version, name, statements }) => ({
    version, name, checksum: fingerprint(JSON.stringify([version, name, statements])),
  })),
  legacyAuditChecks: KANATA_AUDIT_VALIDATION_QUERIES,
  legacyRegistryChecks: KANATA_REGISTRY_VALIDATION_QUERIES,
}) + '\n')

