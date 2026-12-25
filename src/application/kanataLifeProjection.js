// @ts-check
// Pure bounded projection shared by normal product reads and a future detached native read.
import {generateOccurrences,formatLocalDate,addDays,parseLocalDate} from '../features/schedule/scheduleCore.js'
import {getTodoDay} from '../features/todo/todoCore.js'
/** Project only scalar allowlisted fields, never nested store data or
 * credentials. Keep valid Unicode and account for JSON escaping as well as
 * the number of rows. Input is already in the relevant presentation order.
 * @param {Record<string,any>[]} rows @param {string[]} keys @param {number} [budget]
 */
export const project=(rows,keys,budget=10500)=>{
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
/** @param {{version?:number,series?:Record<string,any>[],occurrences?:Record<string,any>[],categories?:Record<string,any>[]}} data
 * @param {Date} now @param {()=>void} assertCurrent @param {()=>Promise<void>} yieldBatch */
export async function projectKanataSchedule(data,now=new Date(),assertCurrent=()=>{},yieldBatch=()=>new Promise(resolve=>setTimeout(resolve,0))){
  if((data.version!==undefined&&data.version!==2)||(/** @type {const} */ (['series','occurrences','categories'])).some(key=>
    data[key]!==undefined&&(!Array.isArray(data[key])||data[key]?.some(row=>!row||typeof row!=='object'||Array.isArray(row))))
    ||(data.series||[]).some(row=>typeof row.id!=='string'||!row.id.trim()||row.id.length>80||!parseLocalDate(row.startDate)))
    throw Error('LIFE_SOURCE_NOT_READY')
  const referenceDate=formatLocalDate(now)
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
    assertCurrent()
    const batch=series.slice(index,index+200)
    const occurrences=batch.flatMap(row=>statesBySeries.get(row.id)||[])
    const fresh=generateOccurrences({series:batch,occurrences},referenceDate,end,now).filter(row=>!row.historical)
    rows=[...rows,...fresh].sort((a,b)=>a.startAt-b.startAt||a.title.localeCompare(b.title,'zh-CN')||a.key.localeCompare(b.key)).slice(0,14)
    if(index+200<series.length)await yieldBatch()
  }
  assertCurrent()
  return {referenceDate,upcoming:project(rows,
    ['key','title','occurrenceDate','occurrenceEndDate','startTime','endTime','allDay','note'],10000),
    notice:'未来一周内最多14条尚未结束的实际日程；不表示所有历史或全部未来日程。'}
}
/** @param {ReturnType<typeof import('../features/todo/todoCore.js').normalizeTodoData>} data @param {Date} now */
export function projectKanataTodo(data, now=new Date()){
  const referenceDate=formatLocalDate(now)
  return {referenceDate,todayItems:project(getTodoDay(data,referenceDate),['id','taskId','key','title','note','date','time','completed'],4800),
    planDefinitions:project(data.tasks.filter(/** @param {{archived?:boolean}} task */ task=>!task.archived),['id','title','startDate','time'],4800),
    notice:'今日完成状态来自现有待办仓库规则；计划定义不表示尚未完成的事实。最多展示各14项，不据此推断全部历史。'}
}
