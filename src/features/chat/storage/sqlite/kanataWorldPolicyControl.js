// @ts-check
// A policy-only edit must not rewrite actor flags or virtual schedules.
import {readActivityControl,changeActivityWorldRevision} from './kanataAutonomyRepository.js'
import {createEmptyKanataData} from '../../domain/kanataCore.js'
import {kanataAutonomyPolicy,kanataLocalTime} from '../../autonomy/kanataAutonomy.js'
import {safeInteger,requireSqliteValue as need} from './kanataRepositoryValues.js'
import {writeOne} from './kanataDomainRows.js'
/** @typedef {import('../../../../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} Tx */
/** @typedef {import('../../../../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {Required<Pick<import('../../domain/kanataTypes').AutonomyPolicy,'dailyDialogueLimit'|'maxCatchUpHours'|'freedom'|'quietStartMinute'|'quietEndMinute'|'socialChannel'>>} Fields */
export const worldPolicyRead='SELECT revision,daily_dialogue_limit,max_catch_up_hours,freedom,quiet_start_minute,quiet_end_minute,social_channel FROM autonomy_policies WHERE world_id=?'
export const worldPolicyInsert='INSERT INTO autonomy_policies(world_id,revision,daily_dialogue_limit,max_catch_up_hours,freedom,quiet_start_minute,quiet_end_minute,social_channel,extensions_json) VALUES(?,?,?,?,?,?,?,?,?)'
export const worldPolicyUpdate=`UPDATE autonomy_policies SET daily_dialogue_limit=?,max_catch_up_hours=?,freedom=?,quiet_start_minute=?,quiet_end_minute=?,social_channel=?,revision=revision+1
  WHERE world_id=? AND revision=?`
export const worldPolicyControlQueries=[worldPolicyRead]
export const worldPolicyControlWrites=[worldPolicyInsert,worldPolicyUpdate]
/** @param {unknown} v @param {string} keys */
const exact=(v,keys)=>!!v&&typeof v==='object'&&!Array.isArray(v)&&Object.keys(v).sort().join(',')===keys
/** @param {unknown} v @returns {v is number} */
const revision=v=>safeInteger(v,1)&&Number(v)<Number.MAX_SAFE_INTEGER
/** @param {Fields} fields */
function validate(fields){
  need(exact(fields,'dailyDialogueLimit,freedom,maxCatchUpHours,quietEndMinute,quietStartMinute,socialChannel')
    &&safeInteger(fields.dailyDialogueLimit)&&fields.dailyDialogueLimit<=4
    &&safeInteger(fields.maxCatchUpHours,1)&&fields.maxCatchUpHours<=24
    &&['strict','standard','free','unrestricted'].includes(fields.freedom)
    &&safeInteger(fields.quietStartMinute)&&fields.quietStartMinute<=1439
    &&safeInteger(fields.quietEndMinute)&&fields.quietEndMinute<=1439
    &&['private','group'].includes(fields.socialChannel),'INVALID_AUTONOMY_POLICY')
}
/** @param {Fields} a @param {Fields} b */
const same=(a,b)=>a.dailyDialogueLimit===b.dailyDialogueLimit&&a.maxCatchUpHours===b.maxCatchUpHours&&a.freedom===b.freedom
  &&a.quietStartMinute===b.quietStartMinute&&a.quietEndMinute===b.quietEndMinute&&a.socialChannel===b.socialChannel
/** @param {Tx} tx @param {string} worldId */
export async function readWorldPolicyControl(tx,worldId){
  const scope=await readActivityControl(tx,worldId)
  const rows=await tx.query(worldPolicyRead,[worldId])
  need(rows.length<=1,'WORLD_ACTIVITY_CONFLICT')
  const row=rows[0],fallback=kanataAutonomyPolicy(createEmptyKanataData('policy-default'),worldId)
  /** @type {Fields} */
  const fields=row?{
    dailyDialogueLimit:Number(row.daily_dialogue_limit),maxCatchUpHours:Number(row.max_catch_up_hours),
    freedom:/** @type {Fields['freedom']} */(row.freedom),quietStartMinute:Number(row.quiet_start_minute),quietEndMinute:Number(row.quiet_end_minute),
    socialChannel:/** @type {Fields['socialChannel']} */(row.social_channel??'private')
  }:{dailyDialogueLimit:fallback.dailyDialogueLimit,maxCatchUpHours:fallback.maxCatchUpHours,
    freedom:fallback.freedom,quietStartMinute:fallback.quietStartMinute,quietEndMinute:fallback.quietEndMinute,socialChannel:fallback.socialChannel??'private'}
  if(row)need(safeInteger(row.revision,1)&&safeInteger(row.daily_dialogue_limit)&&safeInteger(row.max_catch_up_hours,1)
    &&safeInteger(row.quiet_start_minute)&&safeInteger(row.quiet_end_minute),'INVALID_AUTONOMY_POLICY')
  validate(fields)
  return {world:scope.world,policyRevision:row?Number(row.revision):fallback.revision,persisted:Boolean(row),fields}
}
/** @param {{worldId:string,worldRevision:number,policyRevision:number,fields:Fields,operation:Operation,now:number,assertOwner:()=>void}} options */
export async function mutateWorldPolicyControl({worldId,worldRevision,policyRevision,fields,operation,now,assertOwner}){
  assertOwner();need(revision(worldRevision)&&revision(policyRevision)&&safeInteger(now),'WORLD_ACTIVITY_CONFLICT')
  validate(fields)
  return operation.transaction(async raw=>{
    /** @type {Tx} */
    const tx={async query(sql,args){assertOwner();const v=await raw.query(sql,args);assertOwner();return v},
      async execute(sql,args){assertOwner();const v=await raw.execute(sql,args);assertOwner();return v}}
    const before=await readWorldPolicyControl(tx,worldId)
    need(before.world.worldRevision===worldRevision&&before.policyRevision===policyRevision,'WORLD_ACTIVITY_CONFLICT')
    kanataLocalTime(now,before.world.timeZone)
    if(same(before.fields,fields))return {changed:false,projection:before}
    const values=[fields.dailyDialogueLimit,fields.maxCatchUpHours,fields.freedom,fields.quietStartMinute,fields.quietEndMinute,fields.socialChannel]
    if(before.persisted)await writeOne(tx,worldPolicyUpdate,[...values,worldId,policyRevision])
    else await writeOne(tx,worldPolicyInsert,[worldId,policyRevision+1,...values,'{}'])
    await writeOne(tx,changeActivityWorldRevision,[Math.max(before.world.lastSimulatedAt,now),worldId,worldRevision])
    const after=await readWorldPolicyControl(tx,worldId)
    need(after.world.worldRevision===worldRevision+1&&after.policyRevision===policyRevision+1&&after.persisted
      &&same(after.fields,fields)&&after.world.autonomyEnabled===before.world.autonomyEnabled
      &&after.world.proactiveEnabled===before.world.proactiveEnabled&&after.world.notificationsEnabled===before.world.notificationsEnabled
      &&after.world.lastSimulatedAt===Math.max(before.world.lastSimulatedAt,now),'WORLD_ACTIVITY_CONFLICT')
    return {changed:true,projection:after}
  })
}
