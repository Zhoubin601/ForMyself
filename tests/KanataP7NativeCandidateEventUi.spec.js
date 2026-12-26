import {mount,flushPromises} from '@vue/test-utils'
import {beforeEach,expect,it,vi} from 'vitest'
import NativeView from '../src/features/chat/KanataP7NativeChatRehearsalView.vue'
const mocked=vi.hoisted(()=>({chat:{probe:vi.fn(),adopt:vi.fn(),execute:vi.fn(),revoke:vi.fn()},app:{addListener:vi.fn(),getState:vi.fn()}}))
vi.mock('@capacitor/core',()=>({Capacitor:{isPluginAvailable:()=>false},registerPlugin:()=>mocked.chat}))
vi.mock('@capacitor/app',()=>({App:mocked.app}))
const W='world-one',W2='world-two',E='candidate-one',T='00000000-0000-4000-8000-000000000001',button=name=>`[data-test=p7-native-${name}]`
const calls=type=>mocked.chat.execute.mock.calls.map(([input])=>input.command).filter(c=>c.type===type)
const event=active=>window.dispatchEvent(new CustomEvent('kanata-p7-native-chat-lifecycle',{detail:active}))
beforeEach(()=>{
  vi.resetAllMocks();mocked.chat.probe.mockResolvedValue({state:'REHEARSAL_FRESH_READY'})
  mocked.chat.revoke.mockResolvedValue({});mocked.chat.adopt.mockResolvedValue({state:'READY',lease:'opaque',revision:1})
  mocked.app.addListener.mockResolvedValue({remove:vi.fn(async()=>{})});mocked.app.getState.mockResolvedValue({isActive:true})
})
const root={id:E,status:'candidate',visibility:'private',effectiveAt:100,revision:1,summary:'新候选说明',truncated:false,privateScene:false,groupScene:false}
function mock({lost=false,pending=null}={}){
  let revision=1,status='candidate',active=false,committed=false
  mocked.chat.execute.mockImplementation(async({command:c})=>{
    const ok=data=>({state:'OK',data:JSON.parse(JSON.stringify(data))})
    switch(c.type){
      case 'listWorlds':return ok({entries:[{id:W,title:'合成一'},{id:W2,title:'合成二'}]})
      case 'listConversations':return ok({entries:[],worldId:c.worldId})
      case 'listWorldActivity':return ok({worldId:c.worldId,mode:c.mode,entries:c.mode==='god'&&c.worldId===W?[{...root,revision,status}]:[]})
      case 'previewCandidateEvent':{
        expect(c).toEqual({type:'previewCandidateEvent',mode:'god',worldId:W,eventId:E,revision:1});active=true
        if(pending)await pending
        return ok({worldId:W,eventId:E,ticket:T,projection:{worldId:W,eventId:E,revision:1,summary:'新候选说明',visibility:'private',effectiveAt:100,kind:'move',
          action:{instanceId:'actor-one',location:'新地点'},effects:[{targetType:'instance',targetId:'actor-one',path:'state.location',operation:'set',value:'新地点',current:'旧地点',ruleVersion:1,targetRevision:2}]}})
      }
      case 'cancelCandidateEvent':{
        expect(active).toBe(true);active=false
        return ok({worldId:W,eventId:E,ticket:T,cancelled:true})
      }
      case 'confirmCandidateEvent':{
        expect(active).toBe(true);expect(c.ticket).toBe(T);active=false
        committed=true;revision++;status='committed'
        if(lost)throw Error('lost candidate commit result')
        return ok({worldId:W,eventId:E,ticket:T,revision,effectCount:1})
      }
      case 'inspectCandidateEventOutcome':{
        expect(c).toEqual({type:'inspectCandidateEventOutcome',mode:'god',worldId:W,eventId:E,revision:1})
        return ok({worldId:W,eventId:E,revision:1,currentRevision:revision,currentStatus:status,status:committed?'confirmed':'notRecorded'})
      }
      default:throw Error('unexpected '+c.type)
    }
  })
}
async function click(v,name){await v.get(button(name)).trigger('click');await flushPromises()}
async function select(v,id=W){await v.get(button('world')+`[data-id="${id}"]`).trigger('click');await flushPromises()}
async function ordinary(v){await flushPromises();await click(v,'chat-unlock');await select(v);await click(v,'world-events')}
async function god(v){await ordinary(v);await click(v,'world-events-god');await click(v,'world-events-god-confirm')}
it('candidate confirmation only after explicit god preview and user confirmation, independent durable proof',async()=>{
  mock();const v=mount(NativeView)
  try{
    await ordinary(v);expect(v.find(button('candidate-review-start')).exists()).toBe(false)
    await click(v,'world-events-god');await click(v,'world-events-god-confirm')
    await click(v,'candidate-review-start')
    expect(v.text()).toContain('目标地点：新地点')
    expect(v.text()).toContain('当前 旧地点')
    expect(calls('confirmCandidateEvent')).toHaveLength(0)
    await click(v,'candidate-review-confirm-start');expect(calls('confirmCandidateEvent')).toHaveLength(0)
    await click(v,'candidate-review-submit')
    expect(calls('confirmCandidateEvent')).toEqual([{type:'confirmCandidateEvent',mode:'god',worldId:W,eventId:E,ticket:T}])
    expect(calls('inspectCandidateEventOutcome')).toEqual([{type:'inspectCandidateEventOutcome',mode:'god',worldId:W,eventId:E,revision:1}])
    expect(v.get(button('candidate-review-result')).attributes('data-status')).toBe('confirmed')
    expect(v.find(button('candidate-review-start')).exists()).toBe(false)
  }finally{v.unmount()}
})
it('cancel invalidates reviewed candidate without writing',async()=>{
  mock();const v=mount(NativeView)
  try{await god(v);await click(v,'candidate-review-start');await click(v,'candidate-review-cancel')
    expect(calls('cancelCandidateEvent')).toHaveLength(1);expect(calls('confirmCandidateEvent')).toHaveLength(0)
    expect(v.find(button('candidate-review-panel')).exists()).toBe(false)
  }finally{v.unmount()}
})
it('candidate lost receipt requires same-world independent deterministic outcome, no automatic replay',async()=>{
  mock({lost:true});const v=mount(NativeView)
  try{
    await god(v);await click(v,'candidate-review-start');await click(v,'candidate-review-confirm-start');await click(v,'candidate-review-submit')
    expect(calls('confirmCandidateEvent')).toHaveLength(1);expect(v.text()).toContain('上次目录写入结果未确认')
    await click(v,'chat-unlock');await select(v,W2)
    expect(v.find(button('candidate-review-outcome')).exists()).toBe(false);expect(v.get(button('directory-review')).attributes('disabled')).toBeDefined()
    await select(v);await click(v,'candidate-review-outcome')
    expect(v.get(button('candidate-review-result')).attributes('data-status')).toBe('confirmed')
    await click(v,'directory-review');expect(v.find(button('directory-review')).exists()).toBe(false)
    expect(calls('confirmCandidateEvent')).toHaveLength(1)
  }finally{v.unmount()}
})
it('background during preview discards hidden candidate and pending projection',async()=>{
  let resolve;const pending=new Promise(done=>resolve=done)
  mock({pending});const v=mount(NativeView)
  try{
    await god(v);await click(v,'candidate-review-start');event(false);event(true);await flushPromises();resolve();await flushPromises()
    expect(v.find(button('candidate-review-panel')).exists()).toBe(false);expect(v.text()).not.toContain('新候选说明')
    expect(calls('confirmCandidateEvent')).toHaveLength(0)
  }finally{v.unmount()}
})
