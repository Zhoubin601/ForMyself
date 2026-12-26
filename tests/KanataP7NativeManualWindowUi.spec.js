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
function mock({due=8,lostAt=0,pending=null,auto=true}={}){
  let watermark=1000,attempt=0
  mocked.chat.execute.mockImplementation(async({command:c})=>{
    const ok=data=>({state:'OK',data:JSON.parse(JSON.stringify(data))})
    switch(c.type){
      case 'listWorlds':return ok({entries:[{id:W,title:'合成一'},{id:W2,title:'合成二'}]})
      case 'listConversations':return ok({entries:[],worldId:c.worldId})
      case 'listActors':return ok({entries:[],worldId:c.worldId})
      case 'inspectWorldActivity':return ok({changed:false,projection:{world:{worldId:c.worldId,worldRevision:1,lastSimulatedAt:c.worldId===W?watermark:1000,
        timeZone:'Asia/Shanghai',autonomyEnabled:auto,proactiveEnabled:false,notificationsEnabled:false}}})
      case 'advanceManualWindow':{
        expect(c.worldId).toBe(W);expect(c.watermark).toBe(watermark)
        const from=watermark
        attempt++
        if(due===0)return ok({worldId:W,worldRevision:1,from,watermark,windows:0,events:0,skippedMs:0,more:false})
        const skippedMs=attempt===1?2000:0
        watermark+=1800000+skippedMs;due--
        if(pending)await pending
        if(attempt===lostAt)throw Error('lost after durable window')
        return ok({worldId:W,worldRevision:1,from,watermark,windows:1,events:1,skippedMs,more:due>0})
      }
      default:throw Error('unexpected '+c.type)
    }
  })
}
async function unlock(v){await flushPromises();await v.get(button('chat-unlock')).trigger('click');await flushPromises()}
async function select(v,id=W){await v.get(button('world')+`[data-id="${id}"]`).trigger('click');await flushPromises()}
async function open(v){await unlock(v);await select(v);await v.get(button('activity-controls')).trigger('click');await flushPromises()}
async function confirm(v){await v.get(button('manual-window-start')).trigger('click');await v.get(button('manual-window-confirm')).trigger('click');await flushPromises()}
it('explicit confirmation runs at most six individually scoped durable commands and independent final watermark; cancel no dispatch',async()=>{
  mock();const v=mount(NativeView)
  try{
    await open(v);await v.get(button('manual-window-start')).trigger('click');await v.get(button('manual-window-cancel')).trigger('click')
    expect(calls('advanceManualWindow')).toHaveLength(0)
    await confirm(v)
    expect(calls('advanceManualWindow')).toHaveLength(6)
    expect(calls('advanceManualWindow')[0]).toEqual({type:'advanceManualWindow',worldId:W,worldRevision:1,watermark:1000})
    expect(calls('advanceManualWindow')[1].watermark).toBe(1803000)
    expect(calls('inspectWorldActivity')).toHaveLength(2)
    expect(v.get(button('manual-window-result')).attributes('data-windows')).toBe('6')
    expect(v.get(button('manual-window-result')).attributes('data-events')).toBe('6')
    expect(v.text()).toContain('达到六窗口上限')
    expect(calls('prepareFullReply')).toHaveLength(0);expect(calls('prepareGroupReply')).toHaveLength(0)
  }finally{v.unmount()}
})
it('disabled world cannot advance; no-due stops after zero-write receipt',async()=>{
  mock({auto:false});let v=mount(NativeView)
  try{await open(v);expect(v.get(button('manual-window-start')).attributes('disabled')).toBeDefined();expect(calls('advanceManualWindow')).toHaveLength(0)}finally{v.unmount()}
  mock({due:0});v=mount(NativeView)
  try{await open(v);await confirm(v);expect(calls('advanceManualWindow')).toHaveLength(1);expect(v.get(button('manual-window-result')).attributes('data-windows')).toBe('0');expect(v.text()).toContain('没有需要补算')}finally{v.unmount()}
})
it('lost window receipt stops the entire sequence, reauth review exact world and explicit acknowledgment, no replay',async()=>{
  mock({lostAt:3});const v=mount(NativeView)
  try{
    await open(v);await confirm(v)
    expect(calls('advanceManualWindow')).toHaveLength(3)
    expect(v.text()).toContain('上次目录写入结果未确认')
    event(false);event(true);await flushPromises();await unlock(v);await select(v,W2)
    expect(v.find(button('manual-window-review')).exists()).toBe(false)
    expect(v.get(button('directory-review')).attributes('disabled')).toBeDefined()
    await select(v);await v.get(button('manual-window-review')).trigger('click');await flushPromises()
    expect(v.get(button('manual-window-result')).attributes('data-windows')).toBe('2')
    expect(v.get(button('manual-window-result')).attributes('data-watermark')).toBe('5403000')
    expect(v.text()).toContain('最后一次回执未确认')
    await v.get(button('directory-review')).trigger('click');expect(v.find(button('directory-review')).exists()).toBe(false)
    expect(calls('advanceManualWindow')).toHaveLength(3)
  }finally{v.unmount()}
})
it('background in flight withholds result and never requests second window',async()=>{
  let resolve;const pending=new Promise(done=>{resolve=done})
  mock({pending});const v=mount(NativeView)
  try{
    await open(v);await confirm(v);expect(calls('advanceManualWindow')).toHaveLength(1)
    event(false);event(true);await flushPromises();resolve();await flushPromises()
    expect(calls('advanceManualWindow')).toHaveLength(1)
    expect(v.find(button('manual-window-result')).exists()).toBe(false)
    expect(v.text()).toContain('上次目录写入结果未确认')
  }finally{v.unmount()}
})
