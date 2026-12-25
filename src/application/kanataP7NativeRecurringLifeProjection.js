// @ts-check
// Typed pure projection for a signed, detached ordinary native worker. The
// caller alone owns source and role admission. No provider, storage or UI.
import {projectKanataSchedule,projectKanataTodo} from './kanataLifeProjection.js'
import {normalizeTodoData} from '../features/todo/todoCore.js'
const refused=()=>Error('P7_RECURRING_LIFE_SOURCE_REFUSED')
/** @param {unknown} row */
const object=row=>!!row&&typeof row==='object'&&!Array.isArray(row)
/** @param {{moduleId:'schedule'|'todo',raw:string|null,referenceMs:number,assertCurrent?:()=>void}} input */
export async function projectKanataP7NativeRecurringLife({moduleId,raw,referenceMs,assertCurrent=()=>{}}){
  if(!['schedule','todo'].includes(moduleId)||!Number.isSafeInteger(referenceMs)||referenceMs<0||referenceMs>8.64e15
    ||(raw!==null&&(typeof raw!=='string'||raw.length>12*1024*1024)))throw refused()
  assertCurrent()
  const now=new Date(referenceMs)
  if(!Number.isFinite(now.getTime()))throw refused()
  let data
  try{data=raw===null?null:JSON.parse(raw)}catch{throw refused()}
  if(raw!==null&&!object(data))throw refused()
  if(raw===null)data=moduleId==='todo'?{version:1,revision:0,tasks:[],overrides:[],completions:[]}:{}
  const fields=moduleId==='todo'?['tasks','overrides','completions']:['series','occurrences','categories']
  let count=0
  for(const field of fields){
    const value=data[field]
    if(value===undefined&&moduleId==='schedule')continue
    if(!Array.isArray(value)||value.some(row=>!object(row)))throw refused()
    count+=value.length;if(count>100000)throw refused()
  }
  if(moduleId==='todo'&&data.version!==1)throw refused()
  assertCurrent()
  const result=moduleId==='schedule'?await projectKanataSchedule(data,now,assertCurrent,async()=>{assertCurrent()}):
    projectKanataTodo(normalizeTodoData(data,referenceMs),now)
  assertCurrent()
  if(JSON.stringify(result).length>12000)throw refused()
  return result
}
