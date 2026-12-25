import test from 'node:test'
import assert from 'node:assert/strict'
import { applyTodoCommand, buildTodoBackup, buildTodoNotifications, getTodoDay, normalizeTodoData, readTodoBackup, todoProgress } from '../src/features/todo/todoCore.js'
import { FULL_BACKUP_VERSION, buildFullBackupSnapshot, normalizeFullBackupSnapshot } from '../src/services/fullBackup.js'
const task = (extra = {}) => ({ id:'water', title:'每天喝水', startDate:'2026-10-01', recurrence:{ type:'daily' }, ...extra })
const create = (extra = {}) => normalizeTodoData({ tasks:[task(extra)] })

test('每日、星期与间隔规则按日期独立生成，跨月不漂移', () => {
  const data = normalizeTodoData({ tasks:[task(), task({ id:'week', recurrence:{ type:'weekly', weekdays:[1,4] } }), task({ id:'gap', recurrence:{ type:'custom', intervalDays:3 } })] })
  assert.deepEqual(getTodoDay(data,'2026-10-01').map(i=>i.id).sort(), ['gap','water','week'])
  assert.equal(getTodoDay(data,'2026-11-03').some(i=>i.id==='gap'),true)
  assert.equal(getTodoDay(data,'2026-11-02').some(i=>i.id==='gap'),false)
})
test('未来修改原子拆分，完成记录保持旧键与历史标题', () => {
  let data=create()
  data=applyTodoCommand(data,{ type:'complete', taskId:'water', date:'2026-10-02', completed:true })
  const original=structuredClone(data.completions)
  data=applyTodoCommand(data,{ type:'edit', taskId:'water', date:'2026-10-05', scope:'future', newId:'coffee', changes:{ title:'每天喝咖啡' } })
  assert.equal(data.tasks[0].endsOn,'2026-10-04')
  assert.equal(data.tasks[1].parentTaskId,'water')
  assert.deepEqual(data.completions,original)
  assert.equal(getTodoDay(data,'2026-10-02')[0].title,'每天喝水')
  assert.equal(getTodoDay(data,'2026-10-05')[0].title,'每天喝咖啡')
  data=applyTodoCommand(data,{ type:'edit', taskId:'coffee', date:'2026-10-10', scope:'future', newId:'tea', changes:{ title:'喝茶' } })
  assert.equal(data.tasks[2].parentTaskId,'coffee')
  assert.deepEqual(readTodoBackup(buildTodoBackup(data)),data)
})
test('仅本次编辑不丢完成记录，撤销不丢单次覆盖', () => {
  let data=applyTodoCommand(create(),{ type:'complete',taskId:'water',date:'2026-10-01',completed:true })
  data=applyTodoCommand(data,{ type:'edit',taskId:'water',date:'2026-10-01',scope:'single',changes:{ title:'喝温水' } })
  assert.equal(getTodoDay(data,'2026-10-01')[0].completed,true)
  data=applyTodoCommand(data,{ type:'complete',taskId:'water',date:'2026-10-01',completed:false })
  assert.equal(getTodoDay(data,'2026-10-01')[0].title,'喝温水')
  assert.equal(getTodoDay(data,'2026-10-02')[0].title,'每天喝水')
})
test('打卡保护拒绝未来范围改写，不改变输入快照', () => {
  const data=applyTodoCommand(create(),{ type:'complete',taskId:'water',date:'2026-10-07',completed:true })
  const before=JSON.stringify(data)
  assert.throws(()=>applyTodoCommand(data,{ type:'edit',taskId:'water',date:'2026-10-05',scope:'future',newId:'coffee',changes:{title:'咖啡'} }), e=>e.code==='TODO_HISTORY_PROTECTED' && e.earliestDate==='2026-10-08')
  assert.equal(JSON.stringify(data),before)
})
test('名称修改保持间隔锚点，首日拆分旧版归档', () => {
  let data=create({ recurrence:{ type:'custom', intervalDays:3 } })
  data=applyTodoCommand(data,{type:'edit',taskId:'water',date:'2026-10-07',scope:'future',newId:'next',changes:{title:'新名字'}})
  assert.equal(data.tasks[1].recurrenceAnchorDate,'2026-10-01')
  assert.equal(getTodoDay(data,'2026-10-10')[0].id,'next')
  const first=applyTodoCommand(create(),{type:'edit',taskId:'water',date:'2026-10-01',scope:'future',newId:'next',changes:{title:'新名字'}})
  assert.equal(first.tasks[0].archived,true)
  assert.equal(getTodoDay(first,'2026-10-01').length,1)
})
test('取消单次不计入进度，零任务不当成100%，日期各自独立', () => {
  const data=applyTodoCommand(create(),{type:'delete',taskId:'water',date:'2026-10-01',scope:'single'})
  assert.deepEqual(todoProgress(getTodoDay(data,'2026-10-01')),{total:0,done:0,ratio:0,percent:0})
  assert.equal(getTodoDay(data,'2026-10-02').length,1)
})
test('完成取消当次提醒，撤销只恢复尚未到点的提醒', () => {
  const initial=create({time:'09:00',reminder:true})
  const now=new Date('2026-10-01T08:00:00')
  const data=applyTodoCommand(initial,{type:'complete',taskId:'water',date:'2026-10-01',completed:true})
  assert.ok(buildTodoNotifications(initial,now).some(n=>n.schedule.at.getDate()===1 && n.schedule.at.getMonth()===9))
  assert.ok(!buildTodoNotifications(data,now).some(n=>n.schedule.at.getDate()===1 && n.schedule.at.getMonth()===9))
  const undone=applyTodoCommand(data,{type:'complete',taskId:'water',date:'2026-10-01',completed:false})
  assert.ok(!buildTodoNotifications(undone,new Date('2026-10-01T10:00:00')).some(n=>n.schedule.at.getDate()===1 && n.schedule.at.getMonth()===9))
})
test('完整备份v10保留任务；v9缺失待办保持缺失语义', () => {
  const full=buildFullBackupSnapshot({todos:create()})
  assert.equal(full.version,FULL_BACKUP_VERSION)
  assert.deepEqual(normalizeFullBackupSnapshot(full).data.todos,full.data.todos)
  const old=buildFullBackupSnapshot({}); old.version=9
  assert.equal(Object.hasOwn(normalizeFullBackupSnapshot(old).data,'todos'),false)
})
test('损坏版本链与未来未知格式不静默清空数据', () => {
  assert.throws(()=>normalizeTodoData({version:2}),/UNSUPPORTED_TODO_VERSION/)
  assert.throws(()=>normalizeTodoData({tasks:[task({parentTaskId:'missing'})]}),/INVALID_TODO_PARENT/)
  assert.throws(()=>normalizeTodoData({tasks:[task({parentTaskId:'water'})]}),/INVALID_TODO_PARENT/)
  assert.throws(()=>readTodoBackup({type:'formyself-todo-backup',version:1}),/INVALID_TODO_BACKUP/)
  assert.throws(()=>readTodoBackup({...buildTodoBackup(create()),version:2}),/INVALID_TODO_BACKUP/)
})

test('large independent and deep todo version graphs normalize without quadratic scans or recursion',()=>{
  const make=(id,extra={})=>({id,title:'fixture',startDate:'2026-12-26',recurrence:{type:'none'},createdAt:1,updatedAt:1,...extra})
  const independent=Array.from({length:100000},(_,n)=>make('t'+n))
  const begin=performance.now()
  assert.equal(normalizeTodoData({tasks:independent},1).tasks.length,100000)
  console.log(JSON.stringify({todoNormalizationHostCount:100000,elapsedMs:Math.round(performance.now()-begin)}))
  const chain=Array.from({length:50000},(_,n)=>make('v'+n,{parentTaskId:n?'v'+(n-1):null,archived:n!==49999}))
  assert.equal(normalizeTodoData({tasks:chain},1).tasks.length,50000)
  chain[0].parentTaskId='v49999'
  assert.throws(()=>normalizeTodoData({tasks:chain},1),/INVALID_TODO_PARENT/)
})
test('inclusive interval overlap uses exact active parent version, while archived versions remain valid',()=>{
  let seed=501
  const random=()=>((seed=Math.imul(seed,1664525)+1013904223>>>0)/2**32)
  const date=n=>'2026-12-'+String(n).padStart(2,'0')
  // Independent small all-pairs oracle for the optimized parent and overlap check.
  const expected=tasks=>{
    const root=task=>{
      const seen=new Set([task.id]);let p=task.parentTaskId
      while(p){
        if(seen.has(p))throw Error('INVALID_TODO_PARENT')
        seen.add(p);const next=tasks.find(t=>t.id===p);if(!next)throw Error('INVALID_TODO_PARENT')
        if(!next.parentTaskId)return next.id;p=next.parentTaskId
      }
      return task.id
    }
    const roots=tasks.map(root),end=t=>t.recurrence.type==='none'?t.startDate:t.endsOn||'9999-12-31'
    for(let i=0;i<tasks.length;i++)for(let j=i+1;j<tasks.length;j++){
      const a=tasks[i],b=tasks[j]
      if(!a.archived&&!b.archived&&roots[i]===roots[j]&&a.startDate<=end(b)&&b.startDate<=end(a))throw Error('TODO_VERSION_OVERLAP')
    }
    return 'PASS'
  }
  const outcome=fn=>{try{return fn()}catch(e){return e.message}}
  for(let run=0;run<100;run++){
    const tasks=[]
    for(let n=0;n<15;n++){
      const day=1+Math.floor(random()*25)
      tasks.push({id:'t'+n,title:'fixture',startDate:date(day),createdAt:1,updatedAt:1,
        parentTaskId:n&&random()>.5?'t'+Math.floor(random()*n):null,archived:random()<.3,
        recurrence:{type:random()<.5?'none':'daily'},endsOn:date(Math.min(31,day+Math.floor(random()*5)))})
    }
    if(run%13===0)tasks[0].parentTaskId='t0'
    if(run%17===0)tasks[0].parentTaskId='missing'
    assert.equal(outcome(()=>{normalizeTodoData({tasks},1);return 'PASS'}),outcome(()=>expected(tasks)))
  }
})
