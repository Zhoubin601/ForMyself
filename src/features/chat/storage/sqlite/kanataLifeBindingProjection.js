// @ts-check
import {validateId} from '../../domain/kanataValidation.js'
import {requireSqliteValue as need} from './kanataRepositoryValues.js'

export const LIFE_BINDING_MODULES = Object.freeze(/** @type {const} */ (['home','mood','weight','savings','schedule','todo','reports']))
/** A single bounded observation under the caller's authenticated SQLite
 * transaction. Explicit NULL module binding suppresses global inheritance.
 * A stale selection never resolves by name. No life record, raw card,
 * avatar, history or account credential is returned. The style projection is
 * allowed only after the exact read grant AND private-conversation check. */
export const lifeBindingProjectionSql = `WITH selected AS (
  SELECT scope,world_id,instance_id FROM role_bindings
  WHERE scope IN (?,'global') ORDER BY CASE WHEN scope='global' THEN 1 ELSE 0 END LIMIT 1
)
SELECT coalesce(bs.revision,0) AS binding_revision,s.scope,s.world_id,s.instance_id,
  CASE WHEN v.id IS NOT NULL THEN 1 ELSE 0 END AS available,
  CASE WHEN json_type(i.overrides_json,'$.name') IS NULL THEN json_type(v.definition_json,'$.name') ELSE json_type(i.overrides_json,'$.name') END AS name_type,
  substr(CASE WHEN json_type(i.overrides_json,'$.name') IS NULL THEN json_extract(v.definition_json,'$.name') ELSE json_extract(i.overrides_json,'$.name') END,1,128) AS role_name,
  i.revision AS actor_revision,i.card_version_id,g.id AS grant_id,g.revision AS grant_revision,
  coalesce(g.can_read,0) AS can_read,coalesce(g.can_remember,0) AS can_remember,coalesce(g.can_share,0) AS can_share,
  c.id AS conversation_id,c.revision AS conversation_revision,wi.id AS identity_id,
  CASE WHEN g.can_read=1 AND c.id IS NOT NULL THEN CASE WHEN json_type(i.overrides_json,'$.speechStyle') IS NULL THEN json_type(v.definition_json,'$.speechStyle') ELSE json_type(i.overrides_json,'$.speechStyle') END END AS style_type,
  CASE WHEN g.can_read=1 AND c.id IS NOT NULL THEN substr(CASE WHEN json_type(i.overrides_json,'$.speechStyle') IS NULL THEN json_extract(v.definition_json,'$.speechStyle') ELSE json_extract(i.overrides_json,'$.speechStyle') END,1,500) END AS speech_style
FROM dataset_metadata d
LEFT JOIN role_binding_state bs ON bs.singleton=1
LEFT JOIN selected s ON 1=1
LEFT JOIN worlds w ON w.id=s.world_id AND coalesce(w.archived,0)=0
LEFT JOIN world_identities wi ON wi.world_id=w.id AND wi.id=w.identity_id AND wi.user_id=d.user_id
LEFT JOIN participants up ON up.world_id=w.id AND up.id=wi.id AND up.kind='user' AND up.identity_id=wi.id
LEFT JOIN character_instances i ON i.world_id=w.id AND i.id=s.instance_id AND up.id IS NOT NULL
LEFT JOIN participants ap ON ap.world_id=w.id AND ap.id=i.id AND ap.kind='character' AND ap.instance_id=i.id
LEFT JOIN card_versions v ON v.card_id=i.card_id AND v.id=i.card_version_id AND ap.id IS NOT NULL
LEFT JOIN life_grants g ON g.world_id=w.id AND g.instance_id=i.id AND g.module_id=? AND v.id IS NOT NULL
LEFT JOIN conversations c ON c.world_id=w.id AND c.type='private' AND g.can_read=1
  AND EXISTS(SELECT 1 FROM conversation_participants p WHERE p.world_id=c.world_id AND p.conversation_id=c.id AND p.kind='user' AND p.participant_id=wi.id)
  AND EXISTS(SELECT 1 FROM conversation_participants p WHERE p.world_id=c.world_id AND p.conversation_id=c.id AND p.kind='character' AND p.participant_id=i.id)
  AND (SELECT count(*) FROM conversation_participants p WHERE p.world_id=c.world_id AND p.conversation_id=c.id)=2
WHERE d.singleton=1 LIMIT 2`

/** @typedef {import('../../../../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} Tx */
/** @typedef {import('../../domain/kanataTypes').LifeModule} LifeModule */
/** @param {unknown} value @param {number} min */
const revision=(value,min)=>{need(typeof value==='number'&&Number.isSafeInteger(value)&&value>=min,'P7_LIFE_PROJECTION_INVALID');return /** @type {number} */(value)}
/** @param {unknown} value */
const identifier=value=>{validateId(value,'lifeProjection');return /** @type {string} */(value)}
/** @param {unknown} value */
const flag=value=>{need(value===0||value===1,'P7_LIFE_PROJECTION_INVALID');return value===1}
/** @param {unknown} value @param {number} units */
const text=(value,units)=>{
  need(typeof value==='string'&&value.length<=units&&value.trim().length>0&&!/[\u0000\ud800-\udfff]/u.test(value),'P7_LIFE_PROJECTION_INVALID')
  return /** @type {string} */(value)
}

/** @param {Tx} tx @param {LifeModule} moduleId */
export async function readLifeBindingProjection(tx,moduleId){
  return readSelectionProjection(tx,moduleId,moduleId)
}
/** Read one role binding and a possibly different module grant for THAT role.
 * The separate catalog parameters already exist; only explicit aggregate
 * callers can select a submodule and they must recheck the full aggregate.
 * @param {Tx} tx @param {LifeModule} selection @param {LifeModule} moduleId */
async function readSelectionProjection(tx,selection,moduleId){
  need(LIFE_BINDING_MODULES.includes(selection)&&LIFE_BINDING_MODULES.includes(moduleId)
    &&(selection===moduleId||['home','reports'].includes(selection)&&['mood','weight','savings','schedule','todo'].includes(moduleId)),'KANATA_BINDING_SCOPE_INVALID')
  const rows=await tx.query(lifeBindingProjectionSql,[selection,moduleId])
  need(rows.length===1||rows.length===2,'P7_LIFE_PROJECTION_INVALID')
  const row=rows[0]
  const bindingRevision=revision(row.binding_revision,0)
  need(row.scope===null||row.scope===selection||row.scope==='global','P7_LIFE_PROJECTION_INVALID')
  const source=row.scope===null?/** @type {const} */('none'):row.scope==='global'?/** @type {const} */('global'):/** @type {const} */('module')
  const base={moduleId,source,bindingRevision}
  if(row.scope!==null)need(bindingRevision>0,'P7_LIFE_PROJECTION_INVALID')
  if(row.world_id===null&&row.instance_id===null)return {...base,status:/** @type {const} */('unselected')}
  need(row.scope!==null,'P7_LIFE_PROJECTION_INVALID')
  const worldId=identifier(row.world_id),instanceId=identifier(row.instance_id)
  if(rows.length!==1||row.available!==1)return {...base,status:/** @type {const} */('unavailable')}
  need(row.name_type==='text','P7_LIFE_PROJECTION_INVALID')
  const role={worldId,instanceId,name:text(row.role_name,256)}
  const read=flag(row.can_read),remember=flag(row.can_remember),share=flag(row.can_share)
  const grantRevision=row.grant_id===null?0:revision(row.grant_revision,1)
  if(!grantRevision)need(!read&&!remember&&!share&&row.grant_revision===null,'P7_LIFE_PROJECTION_INVALID')
  const observed={...base,role,read,remember,share,grantRevision}
  if(!read){
    need(row.speech_style===null&&row.style_type===null&&row.conversation_id===null,'P7_LIFE_PROJECTION_INVALID')
    return {...observed,status:/** @type {const} */('permission-required')}
  }
  if(row.conversation_id===null)return {...base,status:/** @type {const} */('unavailable')}
  need(row.style_type==='text'&&grantRevision>0,'P7_LIFE_PROJECTION_INVALID')
  const identityId=identifier(row.identity_id)
  need(identityId!==instanceId,'P7_LIFE_PROJECTION_INVALID')
  return {...observed,status:/** @type {const} */('ready'),
    grantId:identifier(row.grant_id),actorRevision:revision(row.actor_revision,1),cardVersionId:identifier(row.card_version_id),
    conversationId:identifier(row.conversation_id),conversationRevision:revision(row.conversation_revision,1),
    identityId,speechStyle:text(row.speech_style,1000)}
}


/** @param {Tx} tx @param {Awaited<ReturnType<typeof readLifeBindingProjection>>} aggregate @param {LifeModule} moduleId */
export async function readAggregateLifeSourceProjection(tx,aggregate,moduleId){
  if(aggregate?.status!=='ready')throw Error('KANATA_BINDING_SCOPE_INVALID')
  need(['home','reports'].includes(aggregate.moduleId)&&['mood','weight','savings','schedule','todo'].includes(moduleId),'KANATA_BINDING_SCOPE_INVALID')
  const current=await readLifeBindingProjection(tx,aggregate.moduleId)
  need(JSON.stringify(current)===JSON.stringify(aggregate),'LIFE_PERMISSION_REVISED')
  const source=await readSelectionProjection(tx,aggregate.moduleId,moduleId)
  need(source.bindingRevision===aggregate.bindingRevision&&source.source===aggregate.source
    &&'role' in source&&source.role.worldId===aggregate.role.worldId&&source.role.instanceId===aggregate.role.instanceId
    &&source.role.name===aggregate.role.name,'LIFE_PERMISSION_REVISED')
  if(source.status==='ready'){
    need(source.actorRevision===aggregate.actorRevision&&source.cardVersionId===aggregate.cardVersionId&&source.conversationId===aggregate.conversationId
      &&source.conversationRevision===aggregate.conversationRevision&&source.identityId===aggregate.identityId&&source.speechStyle===aggregate.speechStyle,'LIFE_PERMISSION_REVISED')
  }else need(source.status==='permission-required'&&!source.read,'LIFE_PERMISSION_REVISED')
  const after=await readLifeBindingProjection(tx,aggregate.moduleId)
  need(JSON.stringify(after)===JSON.stringify(aggregate),'LIFE_PERMISSION_REVISED')
  return source
}
