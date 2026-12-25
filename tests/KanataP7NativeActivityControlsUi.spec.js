import { mount,flushPromises } from '@vue/test-utils'
import { beforeEach,expect,it,vi } from 'vitest'
import NativeView from '../src/features/chat/KanataP7NativeChatRehearsalView.vue'
const mocked=vi.hoisted(()=>({chat:{probe:vi.fn(),adopt:vi.fn(),execute:vi.fn(),revoke:vi.fn()},app:{addListener:vi.fn(),getState:vi.fn()}}))
vi.mock('@capacitor/core',()=>({Capacitor:{isPluginAvailable:()=>false},registerPlugin:()=>mocked.chat}))
vi.mock('@capacitor/app',()=>({App:mocked.app}))
const button=name=>`[data-test=p7-native-${name}]`
const world={id:'world-one',title:'合成一'},second={id:'world-two',title:'合成二'}
const actor={id:'actor-one',title:'角色一'},otherActor={id:'actor-two',title:'角色二'}
const calls=type=>mocked.chat.execute.mock.calls.map(([input])=>input.command).filter(c=>c.type===type)
const event=active=>window.dispatchEvent(new CustomEvent('kanata-p7-native-chat-lifecycle',{detail:active}))
const clone=x=>JSON.parse(JSON.stringify(x))
beforeEach(()=>{
  vi.resetAllMocks()
  mocked.chat.probe.mockResolvedValue({state:'REHEARSAL_FRESH_READY'})
  mocked.chat.revoke.mockResolvedValue({})
  mocked.chat.adopt.mockResolvedValue({state:'READY',lease:'opaque',revision:1})
  mocked.app.addListener.mockResolvedValue({remove:vi.fn(async()=>{})})
  mocked.app.getState.mockResolvedValue({isActive:true})
})
function mockCommands({lost=false,pending=null}={}){
  const worlds={[world.id]:{worldId:world.id,worldRevision:1,lastSimulatedAt:1000,timeZone:'Asia/Shanghai',autonomyEnabled:false,proactiveEnabled:false,notificationsEnabled:false},
    [second.id]:{worldId:second.id,worldRevision:1,lastSimulatedAt:1000,timeZone:'Asia/Shanghai',autonomyEnabled:false,proactiveEnabled:false,notificationsEnabled:false}}
  const actors={[actor.id]:{id:actor.id,revision:1,autonomyEnabled:false,proactiveEnabled:false},[otherActor.id]:{id:otherActor.id,revision:1,autonomyEnabled:false,proactiveEnabled:false}}
  mocked.chat.execute.mockImplementation(async({command:c})=>{
    const ok=data=>({state:'OK',data:clone(data)})
    const w=worlds[c.worldId],a=actors[c.actorId]
    const receipt=changed=>({changed,projection:{world:w,...(c.actorId&&{actor:a})}})
    switch(c.type){
      case 'listWorlds':return ok({entries:[world,second]})
      case 'listConversations':return ok({entries:[],worldId:c.worldId})
      case 'listActors':return ok({entries:c.worldId===world.id?[actor,otherActor]:[],worldId:c.worldId})
      case 'inspectWorldActivity':return ok(receipt(false))
      case 'inspectActorActivity':return ok(receipt(false))
      case 'setWorldActivity':
      case 'setActorActivity':
        if(lost==='before')throw Error('lost before save')
        w.worldRevision++
        if(a){a.revision++;a.autonomyEnabled=c.autonomyEnabled;a.proactiveEnabled=c.proactiveEnabled}
        else {w.autonomyEnabled=c.autonomyEnabled;w.proactiveEnabled=c.proactiveEnabled;w.notificationsEnabled=c.notificationsEnabled}
        if(pending)await pending
        if(lost)throw Error('lost after save')
        return ok(receipt(true))
      default:throw Error('unexpected '+c.type)
    }
  })
  return {worlds,actors}
}
async function unlock(view){await flushPromises();await view.get(button('chat-unlock')).trigger('click');await flushPromises()}
async function selectWorld(view,id=world.id){await view.get(button('world')+`[data-id="${id}"]`).trigger('click');await flushPromises()}
async function open(view){await view.get(button('activity-controls')).trigger('click');await flushPromises()}
async function actorSelect(view,id=actor.id){await view.get(button('activity-actor')+`[data-id="${id}"]`).trigger('click');await flushPromises()}
async function save(view){await view.get(button('activity-save')).trigger('click');await flushPromises()}
it('edits only the selected world or actor after explicit confirmation, with independent readback and no dispatch',async()=>{
  const store=mockCommands(),view=mount(NativeView)
  try{
    await unlock(view);await selectWorld(view);await open(view)
    expect(view.get(button('activity-save')).attributes('disabled')).toBeDefined()
    await view.get(button('activity-autonomy')).setValue(true)
    await view.get(button('activity-close')).trigger('click')
    expect(calls('setWorldActivity')).toHaveLength(0)
    await open(view);await view.get(button('activity-autonomy')).setValue(true);await view.get(button('activity-notifications')).setValue(true)
    await save(view)
    expect(calls('setWorldActivity')).toEqual([{type:'setWorldActivity',worldId:world.id,worldRevision:1,autonomyEnabled:true,proactiveEnabled:false,notificationsEnabled:true}])
    expect(calls('inspectWorldActivity')).toHaveLength(3)
    expect(view.text()).toContain('开关已保存并读回')
    await actorSelect(view)
    expect(view.find(button('activity-notifications')).exists()).toBe(false)
    await view.get(button('activity-autonomy')).setValue(true);await view.get(button('activity-proactive')).setValue(true);await save(view)
    expect(calls('setActorActivity')).toEqual([{type:'setActorActivity',worldId:world.id,worldRevision:2,actorId:actor.id,actorRevision:1,autonomyEnabled:true,proactiveEnabled:true}])
    expect(calls('inspectActorActivity')).toHaveLength(2)
    expect(store.actors[otherActor.id].revision).toBe(1);expect(store.worlds[second.id].worldRevision).toBe(1)
    expect(calls('prepareFullReply')).toHaveLength(0);expect(calls('prepareGroupReply')).toHaveLength(0)
    await selectWorld(view,second.id);expect(view.find(button('activity-editor')).exists()).toBe(false)
    await open(view);expect(view.get(button('activity-autonomy')).element.checked).toBe(false)
  }finally{view.unmount()}
})
it.each(['before','after'])('lost %s commit locks and requires exact scope readback; never auto-retries',async lost=>{
  mockCommands({lost});const view=mount(NativeView)
  try{
    await unlock(view);await selectWorld(view);await open(view);await actorSelect(view)
    await view.get(button('activity-autonomy')).setValue(true);await save(view)
    expect(calls('setActorActivity')).toHaveLength(1)
    expect(view.text()).toContain('上次目录写入结果未确认')
    event(false);event(true);await flushPromises();await unlock(view)
    await selectWorld(view,second.id)
    expect(view.get(button('activity-controls')).attributes('disabled')).toBeDefined()
    expect(view.get(button('directory-review')).attributes('disabled')).toBeDefined()
    await selectWorld(view);await open(view)
    expect(calls('inspectActorActivity').at(-1)).toEqual({type:'inspectActorActivity',worldId:world.id,actorId:actor.id})
    expect(calls('setActorActivity')).toHaveLength(1)
    if(lost==='after'){
      expect(view.text()).toContain('已核实上次自主活动开关保存成功')
      expect(view.find(button('directory-review')).exists()).toBe(false)
    }else{
      expect(view.get(button('activity-save')).attributes('disabled')).toBeDefined()
      await view.get(button('directory-review')).trigger('click')
      expect(view.find(button('directory-review')).exists()).toBe(false)
    }
    expect(calls('setActorActivity')).toHaveLength(1)
  }finally{view.unmount()}
})
it('backgrounded flag receipt cannot publish stale state',async()=>{
  let release;const pending=new Promise(resolve=>{release=resolve})
  mockCommands({pending});const view=mount(NativeView)
  try{
    await unlock(view);await selectWorld(view);await open(view)
    await view.get(button('activity-autonomy')).setValue(true)
    await view.get(button('activity-save')).trigger('click');await flushPromises()
    expect(calls('setWorldActivity')).toHaveLength(1)
    event(false);event(true);await flushPromises()
    release();await flushPromises()
    expect(view.find(button('activity-editor')).exists()).toBe(false)
    expect(view.text()).toContain('上次目录写入结果未确认')
    expect(calls('setWorldActivity')).toHaveLength(1)
  }finally{view.unmount()}
})
