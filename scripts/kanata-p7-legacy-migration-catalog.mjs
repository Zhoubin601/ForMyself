// Fixed P7 migration catalog, independent of the fixture's populated tables.
// Projection order is the exact M5 kanataDataMigrationRows mapper order.
// Trigger projections match recordInsertAndEffects in kanataDataMigrator.
// The caller must compare actual importer commands with these fixed IDs.
export const migrationInsertColumns = Object.freeze({
  archived_message_marks: 'world_id,conversation_id,message_id',
  autonomy_policies: 'world_id,revision,daily_dialogue_limit,max_catch_up_hours,freedom,quiet_start_minute,quiet_end_minute,social_channel,extensions_json',
  background_tasks: 'world_id,id,kind,state,idempotency_key,source_revision,attempt,not_before,lease_until,conversation_id,instance_id,error_code,metadata_json,window_task_id,deferred_message_id,deferred_revision,deferred_expires_at,notification_id,extensions_json',
  card_versions: 'card_id,id,revision,definition_json,raw_data_json,source,imported_json,extensions_json',
  character_cards: 'id,current_version_id,archived,preset_key,extensions_json',
  character_instances: 'world_id,id,card_id,card_version_id,revision,overrides_json,mood,energy,location,autonomy_enabled,proactive_enabled,extensions_json',
  conversation_participants: 'world_id,conversation_id,participant_id,kind,ordinal',
  conversations: 'world_id,id,type,title,mode,revision,last_read_at,max_speakers,max_messages,reply_timing_enabled,reply_wait_ms,extensions_json',
  dataset_metadata: 'singleton,user_id,data_version,extensions_json',
  effect_baselines: 'world_id,id,target_type,target_id,target_instance_id,target_relationship_id,path,value_json,extensions_json',
  event_audits: 'world_id,id,event_id,at,previous_revision,next_revision,previous_json,next_json,extensions_json',
  event_causes: 'world_id,event_id,cause_event_id',
  event_life_sources: 'world_id,event_id,grant_id,instance_id,module_id,grant_revision,fingerprint',
  event_participants: 'world_id,event_id,participant_id',
  event_sources: 'world_id,event_id,message_id,message_revision',
  life_grants: 'world_id,id,instance_id,module_id,can_read,can_remember,can_share,revision,extensions_json',
  lorebook_entries: 'world_id,id,scope,owner_id,owner_instance_id,keys_json,secondary_keys_json,content,priority,activation_rule,visibility,source_tag,revision,enabled,case_sensitive,extensions_json',
  lorebook_known_by: 'world_id,entry_id,participant_id',
  memories: 'world_id,id,owner_type,owner_id,owner_instance_id,layer,memory_key,content,status,revision,visibility,conversation_id,confidence,generation_key,extensions_json',
  memory_events: 'world_id,memory_id,event_id',
  memory_known_by: 'world_id,memory_id,instance_id',
  memory_life_sources: 'world_id,memory_id,grant_id,instance_id,module_id,grant_revision,fingerprint',
  memory_links: 'world_id,memory_id,kind,target_memory_id',
  memory_policies: 'world_id,strategy,enabled,recent_messages,summarize_after,extract_after,context_budget,revision,extensions_json',
  memory_sources: 'world_id,memory_id,message_id,message_revision',
  message_audits: 'world_id,id,message_id,at,previous_revision,next_revision,previous_json,next_json,extensions_json',
  message_life_sources: 'world_id,message_id,grant_id,instance_id,module_id,grant_revision,fingerprint',
  messages: 'world_id,id,conversation_id,role,sender_type,sender_id,sender_name_snapshot,content,created_at,revision,status,turn_id,batch_id,deleted,reply_to_message_id,reply_to_revision,extensions_json',
  preset_applications: 'world_id,id,initialization_key,preset_source_id,preset_version,extensions_json',
  relationship_events: 'world_id,relationship_id,event_id',
  relationships: 'world_id,id,from_id,to_id,kind,trust_baseline,public_summary,trust,intimacy,understanding,dimension_rule_version,revision,extensions_json',
  role_binding_state: 'singleton,revision,extensions_json',
  role_bindings: 'scope,state_id,world_id,instance_id,extensions_json',
  task_result_events: 'world_id,task_id,event_id',
  task_result_memories: 'world_id,task_id,memory_id',
  task_social_participants: 'world_id,task_id,conversation_id,instance_id',
  task_sources: 'world_id,task_id,message_id,message_revision',
  usage_events: 'world_id,id,conversation_id,instance_id,participant_kind,turn_id,model,official_provider,started_at,finished_at,transport,status,error_code,finish_reason,estimated_input_tokens,estimated_output_tokens,prompt_tokens,completion_tokens,cache_hit_tokens,purpose,extensions_json',
  virtual_schedule_days: 'world_id,schedule_id,day',
  virtual_schedules: 'world_id,id,instance_id,start_minute,end_minute,location,activity,resting,revision,extensions_json',
  world_effects: 'world_id,id,event_id,target_type,target_id,target_instance_id,target_relationship_id,operation,path,value_json,rule_version,extensions_json',
  world_events: 'world_id,id,status,visibility,summary,effective_at,recorded_at,revision,causality,kind,action_instance_id,action_relationship_id,action_location,extensions_json',
  world_identities: 'world_id,id,user_id,display_name,background,revision,extensions_json',
  worlds: 'id,name,rules,revision,time_zone,created_at,last_simulated_at,autonomy_enabled,proactive_enabled,notifications_enabled,default_chat_mode,archived,identity_id,extensions_json',
})
const triggerColumns = Object.freeze({
  entity_ids: 'id,table_name',
  participants: 'world_id,id,kind,identity_id,instance_id',
  event_array_order: 'world_id,entity_id,ordinal',
  effect_array_order: 'world_id,entity_id,ordinal',
  baseline_array_order: 'world_id,entity_id,ordinal',
})
const fixedReads = Object.freeze([
  "SELECT cursor_json,imported_count,state FROM data_migrations WHERE collection='messages.archive'",
  "SELECT state,extensions_json FROM data_migrations WHERE collection='__manifest__'",
  "SELECT content,extensions_json FROM messages WHERE id=?",
  "SELECT id,created_at FROM messages WHERE world_id=? AND conversation_id=? ORDER BY created_at DESC,id DESC LIMIT 50",
  "SELECT id,created_at FROM messages WHERE world_id=? AND conversation_id=? AND (created_at,id)<(?,?) ORDER BY created_at DESC,id DESC LIMIT 50",
  "SELECT rowid AS __rowid,world_id,event_id,cause_event_id FROM event_causes WHERE rowid>? ORDER BY rowid LIMIT 50",
  "SELECT user_version FROM pragma_user_version",
  "SELECT application_id FROM pragma_application_id",
  "SELECT foreign_keys FROM pragma_foreign_keys",
  "SELECT id,target_schema_version,source_fingerprint,collection,cursor_json,imported_count,state,extensions_json FROM data_migrations ORDER BY id LIMIT 1025",
  "SELECT id,target_schema_version,source_fingerprint,collection,cursor_json,imported_count,state,extensions_json\n  FROM data_migrations WHERE id=?",
  "SELECT id,target_schema_version,source_fingerprint,collection,cursor_json,imported_count,state,extensions_json\n  FROM data_migrations WHERE id IN (?,?)",
  "SELECT user_id,data_version FROM dataset_metadata WHERE singleton=1",
  "SELECT collection,source_fingerprint,target_schema_version,imported_count,state FROM data_migrations ORDER BY collection LIMIT 1025",
  "SELECT rowid AS __rowid,world_id,id,replaces_event_id FROM world_events\n        WHERE replaces_event_id IS NOT NULL AND rowid>? ORDER BY rowid LIMIT 50",
  "SELECT * FROM pragma_foreign_key_check",
  "SELECT integrity_check FROM pragma_integrity_check",
  "SELECT type,name,sql FROM sqlite_schema WHERE name NOT GLOB 'sqlite_*' ORDER BY name LIMIT 1025",
  "SELECT version,name,checksum FROM schema_migrations ORDER BY version LIMIT 1025",
  "SELECT version,applied_at,time_source FROM schema_migration_applications ORDER BY version LIMIT 1025",
  "SELECT * FROM pragma_foreign_key_check LIMIT 1"
])
const fixedWrites = Object.freeze([
  "UPDATE data_migrations SET cursor_json=?,imported_count=?,state=?,extensions_json=?\n  WHERE id=? AND source_fingerprint=? AND target_schema_version=? AND cursor_json=? AND imported_count=?",
  "UPDATE data_migrations SET state='running',imported_count=imported_count+?,extensions_json=? WHERE id=? AND source_fingerprint=? AND state<>'complete'",
  "UPDATE data_migrations SET state='failed',extensions_json=? WHERE id=? AND source_fingerprint=? AND state<>'complete'",
  "UPDATE data_migrations SET state='complete' WHERE id=? AND source_fingerprint=?",
  "INSERT INTO data_migrations(id,target_schema_version,source_fingerprint,collection,cursor_json,imported_count,state,extensions_json) VALUES(?,?,?,?,?,0,'pending',?)",
  "UPDATE world_events SET replaces_event_id=? WHERE world_id=? AND id=?"
])

export function fixedMigrationStatements(tables) {
  const projections = { ...migrationInsertColumns, ...triggerColumns }
  if (tables.length !== 50 || new Set(tables).size !== tables.length
      || Object.keys(projections).length + 1 !== tables.length
      || tables.some(table => table !== 'domain_command_receipts' && !Object.hasOwn(projections, table))) {
    throw Error('P7_MIGRATION_CATALOG_TABLE_DRIFT')
  }
  const writes = [...fixedWrites]
  for (const [table, columns] of Object.entries(migrationInsertColumns)) {
    writes.push('INSERT INTO ' + table + '(' + columns + ') VALUES(' + columns.split(',').map(() => '?').join(',') + ')')
  }
  const queries = [...fixedReads, 'SELECT count(*) AS count FROM data_migrations']
  for (const table of tables) {
    queries.push('SELECT count(*) AS count FROM ' + table)
    if (Object.hasOwn(projections, table)) {
      queries.push('SELECT rowid AS __rowid,' + projections[table] + ' FROM ' + table + ' WHERE rowid>? ORDER BY rowid LIMIT 100')
    }
  }
  return { queries, writes }
}
