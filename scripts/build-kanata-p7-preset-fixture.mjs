// The app APK and signed disposable instrumentation companion receive this canonical plan.
// Existing domain preset and M5 row mapping remain the only source of its rows.
import { readFileSync } from 'node:fs'
import { mkdir, writeFile } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { createEmptyKanataData } from '../src/features/chat/domain/kanataCore.js'
import { instantiateWorldPreset } from '../src/features/chat/domain/presetCore.js'
import { createKanataDataMigrationCollections, KANATA_MIGRATION_TABLES } from '../src/features/chat/storage/sqlite/kanataDataMigrationRows.js'
import { migrationInsertColumns } from './kanata-p7-legacy-migration-catalog.mjs'
import { sha256Text } from '../src/shared/crypto/sha256Text.js'

const preset = JSON.parse(readFileSync(new URL('../src/features/chat/presets/abydos.v1.json', import.meta.url), 'utf8'))
const initialKey = 'initial-abydos-v1'
const id = (kind, key) => kind + '-' + sha256Text(JSON.stringify(key)).slice(0,32)
export const presetCounts = Object.freeze({
  worlds:1, world_identities:1, character_cards:5, card_versions:5, character_instances:5,
  conversations:6, conversation_participants:16, lorebook_entries:13, lorebook_known_by:5,
  relationships:25, preset_applications:1, participants:6, entity_ids:62,
})
export const presetTables = Object.freeze(Object.keys(presetCounts).filter(t=>!['participants','entity_ids'].includes(t)))
export const seedEmptyTables = Object.freeze([...KANATA_MIGRATION_TABLES.filter(t=>t!=='dataset_metadata'),'data_migrations'])
const sampleOwner='preset-template-owner', sampleNow=123, sampleZone='UTC'
const need=(v)=>{if(!v)throw Error('P7_PRESET_PLAN_INVALID')}
export function actualPresetRows(owner, now, timeZone) {
  need(preset.id==='builtin.abydos-taskforce.v1' && preset.presetVersion===1)
  const data=instantiateWorldPreset(createEmptyKanataData(owner),preset,{
    initializationKey:initialKey, now,timeZone,idFactory:(kind,key)=>kind+'-'+sha256Text(key).slice(0,32),
  })
  const rows=[]
  for (const col of createKanataDataMigrationCollections(data)) {
    if(col.name==='dataset_metadata')continue // actual target already owns metadata
    const page=col.readBatch(col.initialCursor,200)
    need(page.done)
    for (const row of col.map(page.items)) {
      need(row.kind==='insert' && presetTables.includes(row.table) &&
        row.columns.join(',')===migrationInsertColumns[row.table])
      rows.push({table:row.table,params:row.values})
    }
  }
  for(const table of presetTables) need(rows.filter(r=>r.table===table).length===presetCounts[table])
  return rows
}
export function materializePresetRows(plan,owner,now,timeZone) {
  const identity=id('identity',[plan.worldId,owner])
  return plan.rows.map(row=>({table:row.table,params:row.params.map(v=>{
    if(v===null||typeof v!=='object')return v
    if(v.slot==='owner')return owner
    if(v.slot==='identity')return identity
    if(v.slot==='time')return now
    if(v.slot==='zone')return timeZone
    if(v.slot==='teacher')return id('relationship',[plan.worldId,v.from,identity])
    throw Error('P7_PRESET_SLOT_INVALID')
  })}))
}
export function buildPresetSeedPlan() {
  const rows=actualPresetRows(sampleOwner,sampleNow,sampleZone)
  const world=rows.find(r=>r.table==='worlds').params[0]
  const identity=id('identity',[world,sampleOwner])
  const plan={format:'kanata-p7-default-preset-v1', worldId:world,
    rows:rows.map(row=>({table:row.table,params:row.params.map((v,index)=>{
      const column=migrationInsertColumns[row.table].split(',')[index]
      if(row.table==='world_identities'&&column==='user_id'){need(v===sampleOwner);return {slot:'owner'}}
      if(row.table==='worlds'&&['created_at','last_simulated_at'].includes(column)){need(v===sampleNow);return {slot:'time'}}
      if(row.table==='worlds'&&column==='time_zone'){need(v===sampleZone);return {slot:'zone'}}
      if(row.table==='relationships'&&column==='id'&&row.params[4]==='teacher'){
        const from=row.params[2];need(row.params[3]===identity&&v===id('relationship',[world,from,identity]))
        return {slot:'teacher',from}
      }
      // Identity appears only in exact FK columns, never in preset text.
      if(v===identity){need(['identity_id','id','participant_id','to_id'].includes(column));return {slot:'identity'}}
      return v
    })}))}
  // Independently rerun the existing pure initializer with actual dynamic
  // inputs: shape/dynamic mapping drift must fail the build, not alter data.
  const probe=['p7-8157f7dc-5dd6-4eaf-bcd7-926eb5f4d575',987654321,'Asia/Shanghai']
  need(JSON.stringify(materializePresetRows(plan,...probe))===JSON.stringify(actualPresetRows(...probe)))
  return plan
}

if(process.argv[1] && resolve(process.argv[1])===fileURLToPath(import.meta.url)){
  if(!process.argv[2])throw Error('Preset asset output directory required')
  await mkdir(process.argv[2],{recursive:true})
  await writeFile(join(process.argv[2],'kanata-p7-default-preset-v1.json'),JSON.stringify(buildPresetSeedPlan())+'\n','utf8')
}
