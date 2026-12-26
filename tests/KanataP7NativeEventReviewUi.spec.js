import {mount,flushPromises} from '@vue/test-utils'
import {beforeEach,expect,it,vi} from 'vitest'
import NativeView from '../src/features/chat/KanataP7NativeChatRehearsalView.vue'
const mocked=vi.hoisted(()=>({chat:{probe:vi.fn(),adopt:vi.fn(),execute:vi.fn(),revoke:vi.fn()},app:{addListener:vi.fn(),getState:vi.fn()}}))
vi.mock('@capacitor/core',()=>({Capacitor:{isPluginAvailable:()=>false},registerPlugin:()=>mocked.chat}))
vi.mock('@capacitor/app',()=>({App:mocked.app}))
const W='world-one',W2='world-two',E='event-one',T='00000000-0000-4000-8000-000000000001',button=name=>`[data-test=p7-native-${name}]`
const calls=type=>mocked.chat.execute.mock.calls.map(([input])=>input.command).filter(c=>c.type===type)
const event=active=>window.dispatchEvent(new CustomEvent('kanata-p7-native-chat-lifecycle',{detail:active}))
beforeEach(()=>{
  vi.resetAllMocks();mocked.chat.probe.mockResolvedValue({state:'REHEARSAL_FRESH_READY'})
  mocked.chat.revoke.mockResolvedValue({});mocked.chat.adopt.mockResolvedValue({state:'READY',lease:'opaque',revision:1})
  mocked.app.addListener.mockResolvedValue({remove:vi.fn(async()=>{})});mocked.app.getState.mockResolvedValue({isActive:true})
})
const root={id:E,status:'committed',visibility:'private',effectiveAt:100,revision:2,summary:'旧私密事件',truncated:false,privateScene:false,groupScene:false}
function mock({long=false,lost=false,previewPending=null}={}){
  let revision=2,status='committed',committed=false,correction=false,active=false,paged=!long
  const count=long?30:1
  const impact={revokeMemories:2,additionalReviewMemories:1,revokeRelationships:1,additionalReviewRelationships:2}
  const summary={worldId:W,eventId:E,ticket:T,rootRevision:2,revokeCount:count,uncertainCount:long?1:0,impact}
  const entry={id:E,status:'committed',revision:2,effectiveAt:100,effectCount:1,disposition:'revoke'}
  mocked.chat.execute.mockImplementation(async({command:c})=>{
    const ok=data=>({state:'OK',data:JSON.parse(JSON.stringify(data))})
    switch(c.type){
      case 'listWorlds':return ok({entries:[{id:W,title:'合成一'},{id:W2,title:'合成二'}]})
      case 'listConversations':return ok({entries:[],worldId:c.worldId})
      case 'listWorldActivity':return ok({worldId:c.worldId,mode:c.mode,entries:c.mode==='god'&&c.worldId===W?[{...root,revision,status}]:[]})
      case 'previewWorldEventReview':{
        expect(c).toEqual({type:'previewWorldEventReview',mode:'god',worldId:W,eventId:E});active=true
        if(previewPending)await previewPending
        const entries=[entry]
        if(long)while(entries.length<30)entries.push({...entry,id:'child-'+entries.length})
        return ok({...summary,entries,more:long,reviewedCount:entries.length})
      }
      case 'nextWorldEventReview':{
        expect(active).toBe(true);expect(c.ticket).toBe(T);paged=true
        return ok({...summary,entries:[{...entry,id:'uncertain-event',disposition:'uncertain'}],more:false,reviewedCount:31})
      }
      case 'cancelWorldEventReview':{
        expect(active).toBe(true);active=false
        return ok({worldId:W,eventId:E,ticket:T,cancelled:true})
      }
      case 'confirmWorldEventReview':{
        expect(active&&paged).toBe(true);expect(c.ticket).toBe(T);active=false
        committed=true;correction=typeof c.summary==='string';revision++;status='revoked'
        if(lost)throw Error('lost native receipt after actual commit')
        return ok({worldId:W,eventId:E,ticket:T,rootRevision:revision,revoked:count,needsReview:c.decision==='mark-needs-review'?1:0,...(correction&&{replacementId:'replacement'})})
      }
      case 'inspectWorldEventReviewOutcome':{
        expect(c.ticket).toBe(T);expect(c.worldId).toBe(W);expect(c.rootRevision).toBe(2);expect(c.correction).toBe(correction)
        return ok({worldId:W,eventId:E,ticket:T,rootRevision:2,currentRevision:revision,currentStatus:status,status:committed?'confirmed':'notRecorded',
          ...(committed&&correction&&{replacementId:'replacement'})})
      }
      default:throw Error('unexpected '+c.type)
    }
  })
}
async function click(v,name){await v.get(button(name)).trigger('click');await flushPromises()}
async function select(v,id=W){await v.get(button('world')+`[data-id="${id}"]`).trigger('click');await flushPromises()}
async function ordinary(v){await flushPromises();await click(v,'chat-unlock');await select(v);await click(v,'world-events')}
async function god(v){await ordinary(v);await click(v,'world-events-god');await click(v,'world-events-god-confirm')}
it('requires explicit god consent, all pages, uncertainty decision and final confirmation; independently checks durable receipt',async()=>{
  mock({long:true});const v=mount(NativeView)
  try{
    await ordinary(v);expect(v.find(button('event-review-start')).exists()).toBe(false)
    await click(v,'world-events-god');await click(v,'world-events-god-confirm')
    await click(v,'event-correct-start')
    expect(v.text()).toContain('2 条记忆标为过期')
    expect(v.get(button('event-review-confirm-start')).attributes('disabled')).toBeDefined()
    await click(v,'event-review-more')
    expect(v.get(button('event-review-panel')).attributes('data-reviewed')).toBe('31')
    expect(v.get(button('event-review-confirm-start')).attributes('disabled')).toBeDefined()
    await v.get(button('event-review-mark')).setValue(true);await v.get(button('event-review-summary')).setValue('新的候选说明')
    await click(v,'event-review-confirm-start');expect(calls('confirmWorldEventReview')).toHaveLength(0)
    await click(v,'event-review-submit')
    expect(calls('confirmWorldEventReview')).toEqual([{type:'confirmWorldEventReview',mode:'god',worldId:W,eventId:E,ticket:T,decision:'mark-needs-review',summary:'新的候选说明'}])
    expect(calls('inspectWorldEventReviewOutcome')).toEqual([{type:'inspectWorldEventReviewOutcome',mode:'god',worldId:W,eventId:E,ticket:T,rootRevision:2,correction:true}])
    expect(v.text()).toContain('修正说明已保存为候选');expect(v.find(button('event-review-start')).exists()).toBe(false)
  }finally{v.unmount()}
})
it('cancel discards reviewed plan; no confirm command dispatched',async()=>{
  mock();const v=mount(NativeView)
  try{await god(v);await click(v,'event-review-start');await click(v,'event-review-cancel')
    expect(calls('cancelWorldEventReview')).toHaveLength(1);expect(calls('confirmWorldEventReview')).toHaveLength(0)
    expect(v.find(button('event-review-panel')).exists()).toBe(false)
  }finally{v.unmount()}
})
it('lost commit receipt requires independent reauthentication and exact world ticket review; never replays',async()=>{
  mock({lost:true});const v=mount(NativeView)
  try{
    await god(v);await click(v,'event-review-start');await click(v,'event-review-confirm-start');await click(v,'event-review-submit')
    expect(calls('confirmWorldEventReview')).toHaveLength(1)
    expect(v.text()).toContain('上次目录写入结果未确认')
    await click(v,'chat-unlock');await select(v,W2)
    expect(v.find(button('event-review-outcome')).exists()).toBe(false)
    expect(v.get(button('directory-review')).attributes('disabled')).toBeDefined()
    await select(v);await click(v,'event-review-outcome')
    expect(v.get(button('event-review-result')).attributes('data-status')).toBe('confirmed')
    expect(calls('inspectWorldEventReviewOutcome')).toHaveLength(1)
    await click(v,'directory-review');expect(v.find(button('directory-review')).exists()).toBe(false)
    expect(calls('confirmWorldEventReview')).toHaveLength(1)
  }finally{v.unmount()}
})
it('background discards delayed review and private suggestion without submitting',async()=>{
  let resolve;const pending=new Promise(done=>resolve=done)
  mock({previewPending:pending});const v=mount(NativeView)
  try{
    await god(v);await click(v,'event-correct-start');event(false);event(true);await flushPromises();resolve();await flushPromises()
    expect(v.find(button('event-review-panel')).exists()).toBe(false)
    expect(v.text()).not.toContain('旧私密事件')
    expect(calls('confirmWorldEventReview')).toHaveLength(0)
    await click(v,'chat-unlock');await select(v);await click(v,'world-events')
    expect(v.find(button('event-review-start')).exists()).toBe(false)
  }finally{v.unmount()}
})
