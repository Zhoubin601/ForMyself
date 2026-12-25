import {afterEach,beforeEach,describe,expect,it,vi} from 'vitest'
import {webcrypto} from 'node:crypto'
import {STORAGE_KEYS} from '../src/platform/storage/keys.js'
import {restoreState} from '../src/platform/storage/restoreState.js'
import {createKanataLifeReaders,collectKanataLifeContext} from '../src/application/kanataLifeContext.js'
import {formatLocalDate,addDays} from '../src/shared/date.js'
import {TODO_STORAGE_KEY} from '../src/features/todo/todoRepository.js'

const storage=vi.hoisted(()=>({data:new Map(),get:vi.fn(),set:vi.fn(),remove:vi.fn()}))
vi.mock('../src/platform/storage/preferences.js',()=>({preferenceStorage:{
  get:storage.get,set:storage.set,remove:storage.remove,
}}))
beforeEach(()=>{
  vi.stubGlobal('crypto',webcrypto)
  storage.data.clear();storage.get.mockReset();storage.set.mockReset();storage.remove.mockReset()
  storage.get.mockImplementation(async({key})=>({value:storage.data.get(key)??null}))
  restoreState.blocked=false;restoreState.busy=false
})
afterEach(()=>{restoreState.blocked=false;restoreState.busy=false;vi.unstubAllGlobals()})
const seed=(key,value)=>storage.data.set(key,JSON.stringify(value))
const scope={worldId:'world',instanceId:'role',group:false}
const access=(modules,share=false)=>({worlds:[{id:'world',archived:false}],instances:[{id:'role',worldId:'world'}],
  lifeGrants:modules.map(moduleId=>({id:'grant-'+moduleId,worldId:'world',instanceId:'role',moduleId,revision:1,read:true,remember:false,share}))})
describe('P7 actual persisted life readers',()=>{
  it('only accesses granted real repository keys, never UI load writeback or denied modules',async()=>{
    const rows=Array.from({length:20},(_,i)=>({id:'m'+i,date:'2026-11-'+String(i+1).padStart(2,'0'),mood:'good',note:'synthetic-'+i,privateExtra:'NEVER_PROJECT'}))
    rows.push({id:'automatic',date:'2026-12-20',mood:'normal',autoFilled:true})
    seed(STORAGE_KEYS.moodRecords,rows.reverse())
    seed(STORAGE_KEYS.weightRecords,[{id:'secret',date:'2026-11-20',weight:69,note:'WEIGHT_DENIED'}])
    const original=new Map(storage.data)
    let result=await collectKanataLifeContext(access(['mood']),scope,createKanataLifeReaders())
    expect(result.entries.map(e=>e.moduleId)).toEqual(['mood'])
    expect(result.entries[0].value).toHaveLength(14)
    expect(result.entries[0].value[0].id).toBe('m19')
    expect(result.entries[0].value.at(-1).id).toBe('m6')
    expect(JSON.stringify(result)).not.toContain('automatic')
    expect(JSON.stringify(result)).not.toContain('NEVER_PROJECT')
    expect(storage.get.mock.calls.map(([x])=>x.key)).toEqual([STORAGE_KEYS.moodRecords])
    expect(storage.set).not.toHaveBeenCalled();expect(storage.remove).not.toHaveBeenCalled()
    expect(storage.data).toEqual(original)
    storage.get.mockClear()
    result=await collectKanataLifeContext(access(['mood']),{...scope,group:true},createKanataLifeReaders())
    expect(result.entries).toEqual([]);expect(storage.get).not.toHaveBeenCalled()
  })
  it('uses real schedule recurrence/override and current todo completion without persisting either',async()=>{
    const date=formatLocalDate()
    seed(STORAGE_KEYS.scheduleData,{version:2,series:[
      {id:'actual',title:'daily',startDate:date,allDay:true,recurrence:{type:'daily'}},
      {id:'cancel',title:'cancelled',startDate:date,allDay:true,recurrence:{type:'none'}},
    ],occurrences:[{key:'cancel@'+date,seriesId:'cancel',originalDate:date,status:'cancelled'}]})
    seed(TODO_STORAGE_KEY,{version:1,revision:1,tasks:[
      {id:'task',title:'done',startDate:date,recurrence:{type:'daily'}},
      {id:'archive',title:'archive',startDate:date,archived:true},
    ],completions:[{taskId:'task',date,completedAt:1}]})
    const original=new Map(storage.data),readers=createKanataLifeReaders()
    const result=await collectKanataLifeContext(access(['schedule','todo']),scope,readers)
    const schedule=result.entries.find(e=>e.moduleId==='schedule').value
    const todo=result.entries.find(e=>e.moduleId==='todo').value
    expect(schedule.upcoming.some(row=>row.title==='daily')).toBe(true)
    expect(schedule.upcoming.some(row=>row.title==='cancelled')).toBe(false)
    expect(todo.todayItems.find(row=>row.taskId==='task').completed).toBe(true)
    expect(todo.planDefinitions.map(row=>row.id)).toEqual(['task'])
    expect(new Set(storage.get.mock.calls.map(([x])=>x.key))).toEqual(new Set([STORAGE_KEYS.scheduleData,TODO_STORAGE_KEY]))
    expect(storage.set).not.toHaveBeenCalled();expect(storage.data).toEqual(original)
  })
  it('keeps earliest actual occurrences from every batch rather than only the first 200 series',async()=>{
    const date=formatLocalDate(),later=addDays(date,5)
    seed(STORAGE_KEYS.scheduleData,{version:2,series:[
      ...Array.from({length:401},(_,i)=>({id:'later-'+i,title:'later-'+i,startDate:later,allDay:true})),
      {id:'first-last-batch',title:'first actual',startDate:date,allDay:true},
    ]})
    const result=await createKanataLifeReaders().schedule()
    expect(result.upcoming).toHaveLength(14)
    expect(result.upcoming[0].title).toBe('first actual')
    expect(storage.set).not.toHaveBeenCalled()
  })
  it('orders weights, bounds long escaped strings and exposes no nested savings records',async()=>{
    seed(STORAGE_KEYS.weightRecords,Array.from({length:16},(_,i)=>({id:'w'+i,date:'2026-12-20',time:String(i).padStart(2,'0')+':00',weight:60+i,
      note:'"\\\n'.repeat(2000),credentials:{password:'secret'}})))
    seed(STORAGE_KEYS.debtRecords,[{id:'saving',name:'goal',totalAmount:200,remainingAmount:180,startDate:'2026-11-20',records:[{private:'not included'}]}])
    const result=await collectKanataLifeContext(access(['weight','savings']),scope,createKanataLifeReaders())
    const weights=result.entries.find(e=>e.moduleId==='weight').value
    expect(weights[0].id).toBe('w15')
    expect(weights.length).toBeGreaterThan(0);expect(weights.length).toBeLessThanOrEqual(14)
    expect(JSON.stringify(weights).length).toBeLessThanOrEqual(10500)
    expect(JSON.stringify(result)).not.toContain('credentials')
    expect(JSON.stringify(result)).not.toContain('not included')
    expect(storage.set).not.toHaveBeenCalled()
  })
  it('fails closed if the restore barrier appears before or during actual repository read',async()=>{
    const readers=createKanataLifeReaders()
    restoreState.blocked=true
    await expect(readers.mood()).rejects.toThrow('LIFE_SOURCE_NOT_READY')
    expect(storage.get).not.toHaveBeenCalled()
    restoreState.blocked=false
    storage.get.mockImplementationOnce(async()=>{restoreState.busy=true;return {value:'[]'}})
    await expect(readers.mood()).rejects.toThrow('LIFE_SOURCE_NOT_READY')
    expect(storage.set).not.toHaveBeenCalled()
  })
})
