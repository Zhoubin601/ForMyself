// @ts-check
import {readKanataAuthorizedLifeData} from '../features/chat/domain/kanataReadPermission.js'
/** @typedef {import('../features/chat/domain/kanataTypes').KanataData} Data */
/** @typedef {import('../features/chat/domain/kanataTypes').LifeModule} LifeModule */
import {STORAGE_KEYS} from '../platform/storage/keys.js'
import {parseStoredJson} from '../platform/storage/storePersistence.js'
import {restoreState} from '../platform/storage/restoreState.js'
import {compareMoodRecordsNewestFirst} from '../features/mood/moodRecords.js'
/** Project only scalar allowlisted fields, never nested store data or
 * credentials. Keep valid Unicode and account for JSON escaping as well as
 * the number of rows. Input is already in the relevant presentation order.
 * @param {Record<string,any>[]} rows @param {string[]} keys @param {number} [budget]
 */
const project=(rows,keys,budget=10500)=>{
  const output=[]
  for(const row of rows.slice(0,14)){
    /** @type {Record<string,string|number|boolean>} */
    const value={}
    for(const key of keys){
      const raw=row[key]
      if(typeof raw==='string'){
        const limit=key==='note'?420:key==='title'||key==='name'?160:120
        value[key]=raw.slice(0,limit).replace(/[\uD800-\uDBFF]$/u,'')
      }else if(typeof raw==='boolean'||typeof raw==='number'&&Number.isFinite(raw))value[key]=raw
    }
    if(JSON.stringify([...output,value]).length>budget)break
    output.push(value)
  }
  return output
}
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
      const {generateOccurrences,formatLocalDate,addDays,parseLocalDate}=await import('../features/schedule/scheduleCore.js')
      /** @type {{version?:number,series?:Record<string,any>[],occurrences?:Record<string,any>[],categories?:Record<string,any>[]}} */
      const data=parseStoredJson((await scheduleRepository.get({key:STORAGE_KEYS.scheduleData})).value,{},'object')
      if((data.version!==undefined&&data.version!==2)||(/** @type {const} */ (['series','occurrences','categories'])).some(key=>
        data[key]!==undefined&&(!Array.isArray(data[key])||data[key]?.some(row=>!row||typeof row!=='object'||Array.isArray(row))))
        ||(data.series||[]).some(row=>typeof row.id!=='string'||!row.id.trim()||row.id.length>80||!parseLocalDate(row.startDate)))
        throw Error('LIFE_SOURCE_NOT_READY')
      const now=new Date(),referenceDate=formatLocalDate(now)
      // Use the same recurrence/override/completion rules as the schedule
      // UI, not raw plan definitions interpreted as actual events.
      const series=data.series||[],statesBySeries=new Map()
      if(new Set(series.map(row=>row.id)).size!==series.length)throw Error('LIFE_SOURCE_NOT_READY')
      for(const item of data.occurrences||[]){
        if(!statesBySeries.has(item.seriesId))statesBySeries.set(item.seriesId,[])
        statesBySeries.get(item.seriesId).push(item)
      }
      /** @type {ReturnType<typeof generateOccurrences>} */
      let rows=[]
      const end=addDays(referenceDate,7)
      // Bounded expansion across the entire persisted list, keeping only
      // the earliest fourteen actual occurrences. No 100k-row result array.
      for(let index=0;index<series.length;index+=200){
        if(restoreState.blocked||restoreState.busy)throw Error('LIFE_SOURCE_NOT_READY')
        const batch=series.slice(index,index+200)
        const occurrences=batch.flatMap(row=>statesBySeries.get(row.id)||[])
        const fresh=generateOccurrences({series:batch,occurrences},referenceDate,end,now).filter(row=>!row.historical)
        rows=[...rows,...fresh].sort((a,b)=>a.startAt-b.startAt||a.title.localeCompare(b.title,'zh-CN')||a.key.localeCompare(b.key)).slice(0,14)
        if(index+200<series.length)await new Promise(resolve=>setTimeout(resolve,0))
      }
      return {referenceDate,upcoming:project(rows,
        ['key','title','occurrenceDate','occurrenceEndDate','startTime','endTime','allDay','note'],10000),
        notice:'未来一周内最多14条尚未结束的实际日程；不表示所有历史或全部未来日程。'}
    }),
    todo:()=>readOnly(async()=>{
      const {todoRepository}=await import('../features/todo/todoRepository.js')
      const {formatLocalDate,getTodoDay}=await import('../features/todo/todoCore.js')
      const data=await todoRepository.read(),referenceDate=formatLocalDate()
      return{referenceDate,todayItems:project(getTodoDay(data,referenceDate),['id','taskId','key','title','note','date','time','completed'],4800),
        planDefinitions:project(data.tasks.filter(/** @param {{archived?:boolean}} task */ task=>!task.archived),['id','title','startDate','time'],4800),
        notice:'今日完成状态来自现有待办仓库规则；计划定义不表示尚未完成的事实。最多展示各14项，不据此推断全部历史。'}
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
