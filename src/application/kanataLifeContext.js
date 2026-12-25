// @ts-check
import {readKanataAuthorizedLifeData} from '../features/chat/domain/kanataReadPermission.js'
/** @typedef {import('../features/chat/domain/kanataTypes').KanataData} Data */
/** @typedef {import('../features/chat/domain/kanataTypes').LifeModule} LifeModule */
import {STORAGE_KEYS} from '../platform/storage/keys.js'
import {parseStoredJson} from '../platform/storage/storePersistence.js'
import {restoreState} from '../platform/storage/restoreState.js'
import {compareMoodRecordsNewestFirst} from '../features/mood/moodRecords.js'
import {project,projectKanataSchedule,projectKanataTodo} from './kanataLifeProjection.js'
/** @template T @param {()=>Promise<T>} action */
async function readOnly(action){
  if(restoreState.blocked||restoreState.busy)throw Error('LIFE_SOURCE_NOT_READY')
  const value=await action()
  if(restoreState.blocked||restoreState.busy)throw Error('LIFE_SOURCE_NOT_READY')
  return value
}
/** Read the persisted module repository directly, not the UI store load
 * path. In particular mood load auto-fills and persists, and schedule load
 * writes normalization/widget state. A granted AI read must never mutate
 * the user's life records or flush/retry a pending UI draft.
 */
export function createKanataLifeReaders() {
  return {
    mood:()=>readOnly(async()=>{
      const {moodRepository}=await import('../features/mood/moodRepository.js')
      /** @type {Record<string,any>[]} */
      const rows=parseStoredJson((await moodRepository.get({key:STORAGE_KEYS.moodRecords})).value,[],'records')
      // Auto-filled baseline is not a user-reported mood.
      return project(rows.filter(row=>row.autoFilled!==true).sort(compareMoodRecordsNewestFirst),['id','date','mood','note'])
    }),
    weight:()=>readOnly(async()=>{
      const {weightRepository}=await import('../features/weight/weightRepository.js')
      /** @type {Record<string,any>[]} */
      const rows=await weightRepository.read()
      return project([...rows].sort((a,b)=>String(b.date||'').localeCompare(String(a.date||''))||
        String(b.time||'').localeCompare(String(a.time||''))||String(b.id||'').localeCompare(String(a.id||''))),
        ['id','date','time','weight','note'])
    }),
    savings:()=>readOnly(async()=>{
      const {savingsRepository}=await import('../features/savings/savingsRepository.js')
      /** @type {Record<string,any>[]} */
      const rows=parseStoredJson((await savingsRepository.get({key:STORAGE_KEYS.debtRecords})).value,[],'records')
      return project(rows.sort((a,b)=>Number(Boolean(a.isCleared))-Number(Boolean(b.isCleared))||
        String(b.startDate||'').localeCompare(String(a.startDate||''))||String(a.id||'').localeCompare(String(b.id||''))),
        ['id','name','totalAmount','remainingAmount','startDate','isCleared'])
    }),
    schedule:()=>readOnly(async()=>{
      const {scheduleRepository}=await import('../features/schedule/scheduleRepository.js')
      const data=parseStoredJson((await scheduleRepository.get({key:STORAGE_KEYS.scheduleData})).value,{},'object')
      return projectKanataSchedule(data,new Date(),()=>{
        if(restoreState.blocked||restoreState.busy)throw Error('LIFE_SOURCE_NOT_READY')
      })
    }),
    todo:()=>readOnly(async()=>{
      const {todoRepository}=await import('../features/todo/todoRepository.js')
      return projectKanataTodo(await todoRepository.read())
    })
  }
}
/** @param {unknown} value */
const fingerprint=async value=>{
  const bytes=new TextEncoder().encode(JSON.stringify(value)),digest=await crypto.subtle.digest('SHA-256',bytes)
  return [...new Uint8Array(digest)].map(v=>v.toString(16).padStart(2,'0')).join('')
}
/** Check before invoking even a lazy reader. Caller rechecks session and grant snapshot after
 * awaits and before using these results. No denied source is loaded "to check" its content.
 * @param {Pick<Data,'worlds'|'instances'|'lifeGrants'>} data @param {{worldId:string,instanceId:string,group:boolean,moduleId?:LifeModule}} scope
 * @param {Partial<Record<LifeModule,()=>Promise<unknown>>>} readers @param {()=>void} [assertOwner]
 */
export async function collectKanataLifeContext(data,scope,readers,assertOwner=()=>{}) {
  /** @type {{moduleId:LifeModule,value:unknown}[]} */
  const entries=[]
  /** @type {import('../features/chat/domain/kanataTypes').LifeSource[]} */
  const lifeSources=[]
  for(const moduleId of /** @type {LifeModule[]} */(Object.keys(readers))){
    if(scope.moduleId&&!['home','reports'].includes(scope.moduleId)&&moduleId!==scope.moduleId)continue
    const reader=readers[moduleId];if(!reader)continue
    assertOwner()
    const allowed=readKanataAuthorizedLifeData(data,{...scope,moduleId},reader)
    if(!allowed.allowed)continue
    const value=await allowed.value
    assertOwner()
    const serialized=JSON.stringify(value)
    if(typeof serialized!=='string'||serialized.length>12000)throw Error('LIFE_PROJECTION_TOO_LARGE')
    const grant=data.lifeGrants.find(g=>g.worldId===scope.worldId&&g.instanceId===scope.instanceId&&g.moduleId===moduleId)
    if(!grant)throw Error('LIFE_PERMISSION_REVISED')
    const sourceFingerprint=await fingerprint(value);assertOwner()
    entries.push({moduleId,value});lifeSources.push({grantId:grant.id,revision:grant.revision,moduleId,instanceId:scope.instanceId,fingerprint:sourceFingerprint})
  }
  const signature=await fingerprint([entries,lifeSources]);assertOwner()
  return{entries,lifeSources,signature}
}
