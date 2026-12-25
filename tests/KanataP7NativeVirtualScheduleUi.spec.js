import {mount,flushPromises} from '@vue/test-utils'
import {beforeEach,expect,it,vi} from 'vitest'
import NativeView from '../src/features/chat/KanataP7NativeChatRehearsalView.vue'
const mocked=vi.hoisted(()=>({chat:{probe:vi.fn(),adopt:vi.fn(),execute:vi.fn(),revoke:vi.fn()},app:{addListener:vi.fn(),getState:vi.fn()}}))
vi.mock('@capacitor/core',()=>({Capacitor:{isPluginAvailable:()=>false},registerPlugin:()=>mocked.chat}))
vi.mock('@capacitor/app',()=>({App:mocked.app}))
const button=name=>`[data-test=p7-native-${name}]`
const W='world-one',W2='world-two',A='actor-one',A2='actor-two',ID='12345678-1234-4234-8234-123456789abc'
const calls=type=>mocked.chat.execute.mock.calls.map(([input])=>input.command).filter(c=>c.type===type)
const event=active=>window.dispatchEvent(new CustomEvent('kanata-p7-native-chat-lifecycle',{detail:active}))
const fields=c=>({daysMask:c.daysMask,startMinute:c.startMinute,endMinute:c.endMinute,location:c.location,activity:c.activity,resting:c.resting})
beforeEach(()=>{
  vi.resetAllMocks()
  mocked.chat.probe.mockResolvedValue({state:'REHEARSAL_FRESH_READY'})
  mocked.chat.revoke.mockResolvedValue({})
  mocked.chat.adopt.mockResolvedValue({state:'READY',lease:'opaque',revision:1})
  mocked.app.addListener.mockResolvedValue({remove:vi.fn(async()=>{})})
  mocked.app.getState.mockResolvedValue({isActive:true})
})
function mockCommands({lost=false,lostEdit=false}={}){
  let rev=1
  const rows=[{id:'existing-schedule',revision:1,daysMask:1,startMinute:300,endMinute:400,location:'原地点',activity:'原活动',resting:false}]
  const other=[{id:'other-schedule',revision:1,daysMask:1,startMinute:600,endMinute:660,location:'其他角色',activity:'原活动',resting:true}]
  mocked.chat.execute.mockImplementation(async({command:c})=>{
    const ok=data=>({state:'OK',data:JSON.parse(JSON.stringify(data))})
    const world={worldId:c.worldId,worldRevision:c.worldId===W?rev:1,lastSimulatedAt:1000,timeZone:'Asia/Shanghai',autonomyEnabled:true,proactiveEnabled:false,notificationsEnabled:false}
    const scope={worldId:c.worldId,actorId:c.actorId,worldRevision:rev}
    const selected=c.actorId===A?rows:other
    switch(c.type){
      case 'listWorlds':return ok({entries:[{id:W,title:'合成一'},{id:W2,title:'合成二'}]})
      case 'listConversations':return ok({entries:[],worldId:c.worldId})
      case 'listActors':return ok({worldId:c.worldId,entries:c.worldId===W?[{id:A,title:'角色一'},{id:A2,title:'角色二'}]:[]})
      case 'inspectWorldActivity':return ok({changed:false,projection:{world}})
      case 'inspectActorActivity':return ok({changed:false,projection:{world,actor:{id:c.actorId,revision:1,autonomyEnabled:true,proactiveEnabled:false}}})
      case 'listActorSchedules':return ok({...scope,entries:[...selected].sort((a,b)=>a.id.localeCompare(b.id,'en'))})
      case 'inspectActorSchedule':{
        const item=selected.find(row=>row.id===c.scheduleId)
        return ok({...scope,present:Boolean(item),...(item&&{item})})
      }
      case 'createActorSchedule':{
        if(lost==='before')throw Error('before create')
        const item={id:ID,revision:1,...fields(c)};selected.push(item);rev++
        if(lost)throw Error('lost after create')
        return ok({...scope,worldRevision:rev,changed:true,item})
      }
      case 'editActorSchedule':{
        const item=selected.find(row=>row.id===c.scheduleId);Object.assign(item,fields(c));item.revision++;rev++
        if(lostEdit)throw Error('lost edit')
        return ok({...scope,worldRevision:rev,changed:true,item})
      }
      case 'deleteActorSchedule':{
        const i=selected.findIndex(row=>row.id===c.scheduleId);selected.splice(i,1);rev++
        return ok({...scope,worldRevision:rev,changed:true,deletedId:c.scheduleId})
      }
      default:throw Error('unexpected '+c.type)
    }
  })
  return {rows,other}
}
async function unlock(view){await flushPromises();await view.get(button('chat-unlock')).trigger('click');await flushPromises()}
async function select(view,id=W){await view.get(button('world')+`[data-id="${id}"]`).trigger('click');await flushPromises()}
async function open(view){
  await unlock(view);await select(view)
  await view.get(button('activity-controls')).trigger('click');await flushPromises()
  await view.get(button('activity-actor')+`[data-id="${A}"]`).trigger('click');await flushPromises()
  await view.get(button('schedule-list')).trigger('click');await flushPromises()
}
async function newDraft(view){
  await view.get(button('schedule-new')).trigger('click')
  await view.get(button('schedule-location')).setValue('测试地点')
  await view.get(button('schedule-activity')).setValue('测试日程')
}
async function save(view){await view.get(button('schedule-save')).trigger('click');await flushPromises()}
it('explicit add edit delete decisions, exact scoped independent readbacks, overlap refuses before dispatch',async()=>{
  const store=mockCommands(),view=mount(NativeView)
  try{
    await open(view);expect(view.findAll(button('schedule-row'))).toHaveLength(1)
    await newDraft(view);await view.get(button('schedule-start')).setValue(350);await view.get(button('schedule-end')).setValue(450)
    expect(view.get(button('schedule-save')).attributes('disabled')).toBeDefined();expect(view.text()).toContain('时段')
    await view.get(button('schedule-cancel')).trigger('click');expect(calls('createActorSchedule')).toHaveLength(0)
    await newDraft(view);await save(view)
    expect(calls('createActorSchedule')).toEqual([{type:'createActorSchedule',worldId:W,actorId:A,worldRevision:1,daysMask:1,startMinute:600,endMinute:660,location:'测试地点',activity:'测试日程',resting:false}])
    expect(calls('inspectActorSchedule')).toEqual([{type:'inspectActorSchedule',worldId:W,actorId:A,scheduleId:ID}])
    expect(view.findAll(button('schedule-row'))).toHaveLength(2)
    const row=()=>view.get(button('schedule-row')+`[data-id="${ID}"]`)
    await row().get(button('schedule-edit')).trigger('click')
    await view.get(button('schedule-resting')).setValue(true)
    await view.get(button('schedule-activity')).setValue('改动日程');await save(view)
    expect(calls('editActorSchedule')).toEqual([{type:'editActorSchedule',worldId:W,actorId:A,worldRevision:2,scheduleId:ID,scheduleRevision:1,daysMask:1,startMinute:600,endMinute:660,location:'测试地点',activity:'改动日程',resting:true}])
    expect(row().text()).toContain('改动日程')
    await row().get(button('schedule-remove')).trigger('click');await view.get(button('schedule-delete-cancel')).trigger('click')
    expect(calls('deleteActorSchedule')).toHaveLength(0)
    await row().get(button('schedule-remove')).trigger('click');await view.get(button('schedule-delete-confirm')).trigger('click');await flushPromises()
    expect(calls('deleteActorSchedule')).toEqual([{type:'deleteActorSchedule',worldId:W,actorId:A,worldRevision:3,scheduleId:ID,scheduleRevision:2}])
    expect(view.findAll(button('schedule-row'))).toHaveLength(1);expect(store.other[0].location).toBe('其他角色')
    expect(calls('prepareFullReply')).toHaveLength(0)
  }finally{view.unmount()}
})
it.each(['before','after'])('lost create %s requires manual exact actor list review, no replay',async lost=>{
  mockCommands({lost});const view=mount(NativeView)
  try{
    await open(view);await newDraft(view);await save(view)
    expect(calls('createActorSchedule')).toHaveLength(1)
    expect(view.text()).toContain('上次目录写入结果未确认')
    event(false);event(true);await flushPromises();await unlock(view);await select(view,W2)
    expect(view.find(button('schedule-review')).exists()).toBe(false)
    expect(view.get(button('directory-review')).attributes('disabled')).toBeDefined()
    await select(view);await view.get(button('schedule-review')).trigger('click');await flushPromises()
    expect(view.findAll(button('schedule-row'))).toHaveLength(lost==='after'?2:1)
    expect(calls('listActorSchedules').at(-1).actorId).toBe(A)
    expect(view.get(button('schedule-new')).attributes('disabled')).toBeDefined()
    await view.get(button('directory-review')).trigger('click')
    expect(view.get(button('schedule-new')).attributes('disabled')).toBeUndefined()
    expect(calls('createActorSchedule')).toHaveLength(1)
  }finally{view.unmount()}
})
it('lost edit reconciles original selected id and exact revision, not another actor or automatic retry',async()=>{
  mockCommands({lostEdit:true});const view=mount(NativeView)
  try{
    await open(view);await view.get(button('schedule-edit')).trigger('click')
    await view.get(button('schedule-activity')).setValue('丢失回执后读回');await save(view)
    expect(calls('editActorSchedule')).toHaveLength(1)
    event(false);event(true);await flushPromises();await unlock(view);await select(view)
    await view.get(button('schedule-review')).trigger('click');await flushPromises()
    expect(calls('inspectActorSchedule').at(-1)).toEqual({type:'inspectActorSchedule',worldId:W,actorId:A,scheduleId:'existing-schedule'})
    expect(view.text()).toContain('已核实上次虚拟日程保存成功')
    expect(view.find(button('directory-review')).exists()).toBe(false)
    expect(calls('editActorSchedule')).toHaveLength(1)
  }finally{view.unmount()}
})
