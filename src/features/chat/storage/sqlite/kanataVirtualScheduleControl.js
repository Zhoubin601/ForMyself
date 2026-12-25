// @ts-check
// Narrow per-actor schedule editor: never rewrites another actor's schedule,
// world policy, flag, persona or history. The caller owns the pinned transaction.
import {readActivityControl,changeActivityWorldRevision} from './kanataAutonomyRepository.js'
import {validateId} from '../../domain/kanataValidation.js'
import {kanataLocalTime} from '../../autonomy/kanataAutonomy.js'
import {writeOne,found} from './kanataDomainRows.js'
import {safeInteger,requireSqliteValue as need} from './kanataRepositoryValues.js'
/** @typedef {import('../../../../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} Tx */
/** @typedef {import('../../../../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {{daysMask:number,startMinute:number,endMinute:number,location:string,activity:string,resting:boolean}} Fields */
/** @typedef {Fields & {id:string,revision:number}} Item */
/** @typedef {{type:'create',worldId:string,actorId:string,worldRevision:number,fields:Fields}|{type:'edit',worldId:string,actorId:string,worldRevision:number,scheduleId:string,scheduleRevision:number,fields:Fields}|{type:'delete',worldId:string,actorId:string,worldRevision:number,scheduleId:string,scheduleRevision:number}} Request */
export const scheduleControlList="SELECT id,revision,start_minute,end_minute,location,activity,resting FROM virtual_schedules WHERE world_id=? AND instance_id=? AND id>? ORDER BY id LIMIT ?"
export const scheduleControlOne="SELECT id,revision,start_minute,end_minute,location,activity,resting FROM virtual_schedules WHERE world_id=? AND instance_id=? AND id=?"
export const scheduleControlDays='SELECT day FROM virtual_schedule_days WHERE world_id=? AND schedule_id=? ORDER BY day'
export const scheduleControlCount='SELECT count(*) AS count FROM virtual_schedules WHERE world_id=?'
export const scheduleControlOverlap=`SELECT 1 AS conflict FROM virtual_schedules s JOIN virtual_schedule_days d
  ON d.world_id=s.world_id AND d.schedule_id=s.id WHERE s.world_id=? AND s.instance_id=? AND s.id<>? AND d.day=?
  AND s.start_minute<? AND ?<s.end_minute LIMIT 1`
export const scheduleControlInsert='INSERT INTO virtual_schedules(world_id,id,instance_id,start_minute,end_minute,location,activity,resting,revision,extensions_json) VALUES(?,?,?,?,?,?,?,?,?,?)'
export const scheduleControlUpdate=`UPDATE virtual_schedules SET start_minute=?,end_minute=?,location=?,activity=?,resting=?,revision=revision+1
  WHERE world_id=? AND instance_id=? AND id=? AND revision=?`
export const scheduleControlClearDays='DELETE FROM virtual_schedule_days WHERE world_id=? AND schedule_id=?'
export const scheduleControlAddDay='INSERT INTO virtual_schedule_days(world_id,schedule_id,day) VALUES(?,?,?)'
export const scheduleControlDelete='DELETE FROM virtual_schedules WHERE world_id=? AND instance_id=? AND id=? AND revision=?'
export const virtualScheduleControlQueries=[scheduleControlList,scheduleControlOne,scheduleControlDays,scheduleControlCount,scheduleControlOverlap]
export const virtualScheduleControlWrites=[scheduleControlInsert,scheduleControlUpdate,scheduleControlClearDays,scheduleControlAddDay,scheduleControlDelete]
const refused=()=>Error('P7_VIRTUAL_SCHEDULE_CONTROL_REFUSED')
/** @param {unknown} value @param {string} keys */
function exact(value,keys){return !!value&&typeof value==='object'&&!Array.isArray(value)&&Object.keys(value).sort().join(',')===keys}
/** @param {unknown} value @returns {value is number} */
const mutableRevision=value=>safeInteger(value,1)&&Number(value)<Number.MAX_SAFE_INTEGER
/** @param {unknown} text @returns {text is string} */
const textField=text=>typeof text==='string'&&text.length<=200&&text.trim().length>0&&!/[\u0000\ud800-\udfff]/u.test(text)
/** @param {Fields} f */
function validateFields(f){
  need(exact(f,'activity,daysMask,endMinute,location,resting,startMinute')
    &&safeInteger(f.daysMask,1)&&f.daysMask<=127&&safeInteger(f.startMinute)&&f.startMinute<1440
    &&safeInteger(f.endMinute,1)&&f.endMinute<=1440&&f.startMinute<f.endMinute
    &&textField(f.location)&&textField(f.activity)&&typeof f.resting==='boolean','INVALID_VIRTUAL_SCHEDULE_FIELDS')
}
/** @param {number} mask */
const days=mask=>Array.from({length:7},(_,i)=>i+1).filter(day=>(mask&(1<<(day-1)))!==0)
/** @param {Tx} tx @param {string} worldId @param {import('./kanataSchemaTypes').KanataSqlRow} row @returns {Promise<Item>} */
async function projection(tx,worldId,row){
  need(typeof row.id==='string','INVALID_VIRTUAL_SCHEDULE_ROW');const id=String(row.id);validateId(id,'scheduleId')
  need(safeInteger(row.revision,1)&&[0,1].includes(Number(row.resting))&&(row.resting===0||row.resting===1),'INVALID_VIRTUAL_SCHEDULE_ROW')
  const selected=await tx.query(scheduleControlDays,[worldId,id])
  let daysMask=0
  for(const day of selected){
    need(safeInteger(day.day,1)&&Number(day.day)<=7,'INVALID_SCHEDULE_DAYS')
    const bit=1<<(Number(day.day)-1);need(!(daysMask&bit),'INVALID_SCHEDULE_DAYS');daysMask|=bit
  }
  const fields={daysMask,startMinute:Number(row.start_minute),endMinute:Number(row.end_minute),location:String(row.location),activity:String(row.activity),resting:row.resting===1}
  need(typeof row.location==='string'&&typeof row.activity==='string'&&safeInteger(row.start_minute)&&safeInteger(row.end_minute,1),'INVALID_VIRTUAL_SCHEDULE_ROW')
  validateFields(fields);return {id,revision:Number(row.revision),...fields}
}
/** @param {Tx} tx @param {string} worldId @param {string} actorId @param {string} cursor */
export async function readVirtualScheduleControlPage(tx,worldId,actorId,cursor=''){
  validateId(actorId,'actorId')
  if(cursor)validateId(cursor,'cursor')
  const scope=await readActivityControl(tx,worldId,actorId)
  const raw=await tx.query(scheduleControlList,[worldId,actorId,cursor,51])
  need(raw.length<=51,'INVALID_VIRTUAL_SCHEDULE_PAGE')
  const entries=[]
  for(const row of raw.slice(0,50))entries.push(await projection(tx,worldId,row))
  return {worldId,actorId,worldRevision:scope.world.worldRevision,entries,...(raw.length===51&&{cursor:entries[49].id})}
}
/** @param {Tx} tx @param {string} worldId @param {string} actorId @param {string} id */
async function readOne(tx,worldId,actorId,id){
  return projection(tx,worldId,found((await tx.query(scheduleControlOne,[worldId,actorId,id]))[0],'VIRTUAL_SCHEDULE_SCOPE'))
}
/** @param {Item} item @param {Fields} f */
const same=(item,f)=>item.daysMask===f.daysMask&&item.startMinute===f.startMinute&&item.endMinute===f.endMinute&&item.location===f.location&&item.activity===f.activity&&item.resting===f.resting
/** @param {{request:Request,operation:Operation,clock:()=>number,id:()=>string,assertOwner:()=>void}} options */
export async function mutateVirtualScheduleControl({request,operation,clock,id,assertOwner}){
  assertOwner()
  need(request&&mutableRevision(request.worldRevision),'WORLD_ACTIVITY_CONFLICT')
  if(request.type==='create')need(exact(request,'actorId,fields,type,worldId,worldRevision'),'VIRTUAL_SCHEDULE_SCOPE')
  else{
    need((request.type==='edit'&&exact(request,'actorId,fields,scheduleId,scheduleRevision,type,worldId,worldRevision')||
      request.type==='delete'&&exact(request,'actorId,scheduleId,scheduleRevision,type,worldId,worldRevision'))&&mutableRevision(request.scheduleRevision),'VIRTUAL_SCHEDULE_SCOPE')
    validateId(request.scheduleId,'scheduleId')
  }
  if(request.type!=='delete')validateFields(request.fields)
  const {worldId,actorId,worldRevision}=request
  validateId(actorId,'actorId')
  const now=clock();need(safeInteger(now),'INVALID_ACTIVITY_CLOCK')
  return operation.transaction(async raw=>{
    /** @type {Tx} */
    const tx={async query(sql,args){assertOwner();const v=await raw.query(sql,args);assertOwner();return v},
      async execute(sql,args){assertOwner();const v=await raw.execute(sql,args);assertOwner();return v}}
    const scope=await readActivityControl(tx,worldId,actorId)
    need(scope.world.worldRevision===worldRevision,'WORLD_ACTIVITY_CONFLICT')
    kanataLocalTime(now,scope.world.timeZone)
    const prior=request.type==='create'?null:await readOne(tx,worldId,actorId,request.scheduleId)
    if(request.type!=='create')need(prior?.revision===request.scheduleRevision,'VIRTUAL_SCHEDULE_CONFLICT')
    if(request.type==='edit'&&prior&&same(prior,request.fields))return {changed:false,worldId,actorId,worldRevision,item:prior}
    const scheduleId=request.type==='create'?id():request.scheduleId;validateId(scheduleId,'scheduleId')
    if(request.type==='create'){
      const count=found((await tx.query(scheduleControlCount,[worldId]))[0],'VIRTUAL_SCHEDULE_LIMIT')
      need(safeInteger(count.count)&&Number(count.count)<1000,'VIRTUAL_SCHEDULE_LIMIT')
    }
    if(request.type!=='delete'){
      const f=request.fields
      for(const day of days(f.daysMask))need(!(await tx.query(scheduleControlOverlap,[worldId,actorId,scheduleId,day,f.endMinute,f.startMinute])).length,'VIRTUAL_SCHEDULE_CONFLICT')
      if(request.type==='create')await writeOne(tx,scheduleControlInsert,[worldId,scheduleId,actorId,f.startMinute,f.endMinute,f.location,f.activity,Number(f.resting),1,'{}'])
      else{
        await writeOne(tx,scheduleControlUpdate,[f.startMinute,f.endMinute,f.location,f.activity,Number(f.resting),worldId,actorId,scheduleId,request.scheduleRevision])
        await tx.execute(scheduleControlClearDays,[worldId,scheduleId])
      }
      for(const day of days(f.daysMask))await writeOne(tx,scheduleControlAddDay,[worldId,scheduleId,day])
    }else{
      await tx.execute(scheduleControlClearDays,[worldId,scheduleId])
      await writeOne(tx,scheduleControlDelete,[worldId,actorId,scheduleId,request.scheduleRevision])
    }
    await writeOne(tx,changeActivityWorldRevision,[Math.max(now,scope.world.lastSimulatedAt),worldId,worldRevision])
    const after=await readActivityControl(tx,worldId,actorId)
    need(after.world.worldRevision===worldRevision+1&&after.world.autonomyEnabled===scope.world.autonomyEnabled
      &&after.world.proactiveEnabled===scope.world.proactiveEnabled&&after.world.notificationsEnabled===scope.world.notificationsEnabled
      &&after.actor?.revision===scope.actor?.revision,'WORLD_ACTIVITY_CONFLICT')
    if(request.type==='delete'){
      need(!(await tx.query(scheduleControlOne,[worldId,actorId,scheduleId])).length&&!(await tx.query(scheduleControlDays,[worldId,scheduleId])).length,'VIRTUAL_SCHEDULE_CONFLICT')
      return {changed:true,worldId,actorId,worldRevision:worldRevision+1,deletedId:scheduleId}
    }
    const item=await readOne(tx,worldId,actorId,scheduleId)
    if(!same(item,request.fields)||item.revision!==(request.type==='create'?1:request.scheduleRevision+1))throw refused()
    return {changed:true,worldId,actorId,worldRevision:worldRevision+1,item}
  })
}
