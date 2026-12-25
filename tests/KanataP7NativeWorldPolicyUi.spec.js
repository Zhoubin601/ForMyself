import {mount,flushPromises} from '@vue/test-utils'
import {beforeEach,expect,it,vi} from 'vitest'
import NativeView from '../src/features/chat/KanataP7NativeChatRehearsalView.vue'
const mocked=vi.hoisted(()=>({chat:{probe:vi.fn(),adopt:vi.fn(),execute:vi.fn(),revoke:vi.fn()},app:{addListener:vi.fn(),getState:vi.fn()}}))
vi.mock('@capacitor/core',()=>({Capacitor:{isPluginAvailable:()=>false},registerPlugin:()=>mocked.chat}))
vi.mock('@capacitor/app',()=>({App:mocked.app}))
const W='world-one',W2='world-two',button=name=>`[data-test=p7-native-${name}]`
const calls=type=>mocked.chat.execute.mock.calls.map(([input])=>input.command).filter(c=>c.type===type)
const event=active=>window.dispatchEvent(new CustomEvent('kanata-p7-native-chat-lifecycle',{detail:active}))
beforeEach(()=>{
  vi.resetAllMocks();mocked.chat.probe.mockResolvedValue({state:'REHEARSAL_FRESH_READY'})
  mocked.chat.revoke.mockResolvedValue({});mocked.chat.adopt.mockResolvedValue({state:'READY',lease:'opaque',revision:1})
  mocked.app.addListener.mockResolvedValue({remove:vi.fn(async()=>{})});mocked.app.getState.mockResolvedValue({isActive:true})
})
function mock({lost=false}={}){
  let fields={dailyDialogueLimit:0,maxCatchUpHours:3,freedom:'strict',quietStartMinute:1320,quietEndMinute:480,socialChannel:'private'},rev=1,pr=1,persisted=false
  mocked.chat.execute.mockImplementation(async({command:c})=>{
    const ok=data=>({state:'OK',data:JSON.parse(JSON.stringify(data))})
    const world={worldId:c.worldId,worldRevision:c.worldId===W?rev:1,lastSimulatedAt:1000,timeZone:'Asia/Shanghai',autonomyEnabled:true,proactiveEnabled:false,notificationsEnabled:false}
    const projection=()=>({world:{...world,worldRevision:rev},policyRevision:pr,persisted,fields})
    switch(c.type){
      case 'listWorlds':return ok({entries:[{id:W,title:'合成一'},{id:W2,title:'合成二'}]})
      case 'listConversations':return ok({entries:[],worldId:c.worldId})
      case 'listActors':return ok({entries:[],worldId:c.worldId})
      case 'inspectWorldActivity':return ok({changed:false,projection:{world}})
      case 'inspectWorldPolicy':return ok({changed:false,projection:projection()})
      case 'setWorldPolicy':
        if(lost==='before')throw Error('lost before commit')
        fields={dailyDialogueLimit:c.dailyDialogueLimit,maxCatchUpHours:c.maxCatchUpHours,freedom:c.freedom,
          quietStartMinute:c.quietStartMinute,quietEndMinute:c.quietEndMinute,socialChannel:c.socialChannel}
        rev++;pr++;persisted=true
        if(lost)throw Error('lost after commit')
        return ok({changed:true,projection:projection()})
      default:throw Error('unexpected '+c.type)
    }
  })
}
async function unlock(v){await flushPromises();await v.get(button('chat-unlock')).trigger('click');await flushPromises()}
async function select(v,id=W){await v.get(button('world')+`[data-id="${id}"]`).trigger('click');await flushPromises()}
async function open(v){await unlock(v);await select(v);await v.get(button('activity-controls')).trigger('click');await flushPromises();await v.get(button('policy-open')).trigger('click');await flushPromises()}
it('defaults and explicit bounded world policy save/cancel never trigger actor flags, schedules, model or notifications',async()=>{
  mock();const v=mount(NativeView)
  try{
    await open(v);expect(v.get(button('policy-daily')).element.value).toBe('0')
    await v.get(button('policy-daily')).setValue(5);expect(v.get(button('policy-save')).attributes('disabled')).toBeDefined()
    await v.get(button('policy-cancel')).trigger('click');expect(calls('setWorldPolicy')).toHaveLength(0)
    await v.get(button('policy-open')).trigger('click');await flushPromises()
    await v.get(button('policy-daily')).setValue(2);await v.get(button('policy-catchup')).setValue(6)
    await v.get(button('policy-channel')+'[data-value=group]').trigger('click');await v.get(button('policy-save')).trigger('click');await flushPromises()
    expect(calls('setWorldPolicy')).toEqual([{type:'setWorldPolicy',worldId:W,worldRevision:1,policyRevision:1,dailyDialogueLimit:2,maxCatchUpHours:6,freedom:'strict',quietStartMinute:1320,quietEndMinute:480,socialChannel:'group'}])
    expect(v.get(button('policy-editor')).attributes('data-policy-revision')).toBe('2')
    expect(v.text()).toContain('策略已保存并读回')
    expect(calls('setActorActivity')).toHaveLength(0);expect(calls('createActorSchedule')).toHaveLength(0);expect(calls('prepareGroupReply')).toHaveLength(0)
  }finally{v.unmount()}
})
it.each(['before','after'])('lost policy receipt %s requires exact world readback and no replay',async lost=>{
  mock({lost});const v=mount(NativeView)
  try{
    await open(v);await v.get(button('policy-daily')).setValue(1);await v.get(button('policy-save')).trigger('click');await flushPromises()
    expect(calls('setWorldPolicy')).toHaveLength(1);expect(v.text()).toContain('上次目录写入结果未确认')
    event(false);event(true);await flushPromises();await unlock(v);await select(v,W2)
    expect(v.find(button('policy-review')).exists()).toBe(false);expect(v.get(button('directory-review')).attributes('disabled')).toBeDefined()
    await select(v);await v.get(button('policy-review')).trigger('click');await flushPromises()
    expect(calls('inspectWorldPolicy').at(-1)).toEqual({type:'inspectWorldPolicy',worldId:W})
    if(lost==='after'){expect(v.text()).toContain('已核实上次世界活动策略保存成功');expect(v.find(button('directory-review')).exists()).toBe(false)}
    else{await v.get(button('directory-review')).trigger('click');expect(v.find(button('directory-review')).exists()).toBe(false)}
    expect(calls('setWorldPolicy')).toHaveLength(1)
  }finally{v.unmount()}
})
