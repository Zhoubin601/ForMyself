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
const base={id:'public',status:'committed',visibility:'public',effectiveAt:100,revision:1,summary:'公开摘要',truncated:false,privateScene:false,groupScene:false}
function mock({pending=null,paginate=false}={}){
  mocked.chat.execute.mockImplementation(async({command:c})=>{
    const ok=data=>({state:'OK',data:JSON.parse(JSON.stringify(data))})
    switch(c.type){
      case 'listWorlds':return ok({entries:[{id:W,title:'合成一'},{id:W2,title:'合成二'}]})
      case 'listConversations':return ok({entries:[],worldId:c.worldId})
      case 'listWorldActivity':{
        if(c.mode==='god'&&pending)await pending
        if(c.before!==undefined)return ok({worldId:c.worldId,mode:c.mode,entries:[{...base,id:'older',summary:'更早'}]})
        const entries=c.mode==='god'?[base,{...base,id:'private',summary:'隐藏摘要',visibility:'private',privateScene:true},
          {...base,id:'group',summary:'群组摘要',visibility:'participants',groupScene:true}]:[base]
        if(paginate)while(entries.length<30)entries.push({...base,id:'page-'+entries.length})
        return ok({worldId:c.worldId,mode:c.mode,entries,...(paginate&&{before:30})})
      }
      case 'inspectPrivateActivityScene':return ok({worldId:c.worldId,mode:'god',eventId:c.eventId,
        entries:[{id:'m1',senderName:'角色一',content:'私下消息一',createdAt:1},{id:'m2',senderName:'角色二',content:'私下消息二',createdAt:2}]})
      case 'inspectGroupActivityLink':return ok({worldId:c.worldId,mode:'god',eventId:c.eventId,conversationId:'verified-group'})
      case 'readConversation':return ok({worldId:c.worldId,conversationId:c.conversationId,messages:[]})
      case 'inspectConversationKind':return ok({worldId:c.worldId,conversationId:c.conversationId,kind:'group'})
      default: throw Error('unexpected '+c.type)
    }
  })
}
async function click(v,name){await v.get(button(name)).trigger('click');await flushPromises()}
async function select(v,id=W){await v.get(button('world')+`[data-id="${id}"]`).trigger('click');await flushPromises()}
async function open(v){await flushPromises();await click(v,'chat-unlock');await select(v);await click(v,'world-events')}
async function god(v){await click(v,'world-events-god');await click(v,'world-events-god-confirm')}
it('ordinary default never requests hidden mode; explicit god consent and current event scene; return removes all private content',async()=>{
  mock();const v=mount(NativeView)
  try{
    await open(v);expect(v.text()).toContain('公开摘要');expect(v.text()).not.toContain('隐藏摘要')
    expect(calls('listWorldActivity')).toEqual([{type:'listWorldActivity',worldId:W,mode:'ordinary'}])
    await click(v,'world-events-god');expect(calls('listWorldActivity')).toHaveLength(1)
    await click(v,'world-events-god-confirm');expect(v.text()).toContain('隐藏摘要')
    expect(v.text()).not.toContain('私下消息一')
    await click(v,'activity-private-scene');expect(v.text()).toContain('私下消息一')
    expect(calls('inspectPrivateActivityScene')).toEqual([{type:'inspectPrivateActivityScene',worldId:W,mode:'god',eventId:'private'}])
    await click(v,'world-events-ordinary');expect(v.text()).not.toContain('隐藏摘要');expect(v.text()).not.toContain('私下消息一')
    expect(v.find(button('activity-private-scene')).exists()).toBe(false)
  }finally{v.unmount()}
})
it('pagination keeps exact mode and cursor; group link is independently verified without opening a chat',async()=>{
  mock({paginate:true});const v=mount(NativeView)
  try{
    await open(v);await click(v,'world-events-more');expect(calls('listWorldActivity').at(-1)).toEqual({type:'listWorldActivity',worldId:W,mode:'ordinary',before:30})
    expect(v.text()).toContain('更早')
    await god(v);await click(v,'activity-group-link')
    expect(calls('inspectGroupActivityLink')).toEqual([{type:'inspectGroupActivityLink',worldId:W,mode:'god',eventId:'group'}])
    expect(calls('readConversation')).toHaveLength(0);expect(v.find(button('world-event-enter-group')).exists()).toBe(true)
    await select(v,W2);expect(v.find(button('world-events-panel')).exists()).toBe(false)
    await click(v,'world-events');expect(calls('listWorldActivity').at(-1)).toEqual({type:'listWorldActivity',worldId:W2,mode:'ordinary'})
    expect(v.text()).not.toContain('隐藏摘要')
  }finally{v.unmount()}
})
it('background mid-god-read discards late result; fresh authentication defaults to ordinary',async()=>{
  let finish;const pending=new Promise(resolve=>finish=resolve)
  mock({pending});const v=mount(NativeView)
  try{
    await open(v);await click(v,'world-events-god');await click(v,'world-events-god-confirm')
    event(false);event(true);await flushPromises();finish();await flushPromises()
    expect(v.find(button('world-events-panel')).exists()).toBe(false);expect(v.text()).not.toContain('隐藏摘要')
    await click(v,'chat-unlock');await select(v);await click(v,'world-events')
    expect(calls('listWorldActivity').at(-1)).toEqual({type:'listWorldActivity',worldId:W,mode:'ordinary'})
    expect(v.text()).not.toContain('隐藏摘要')
  }finally{v.unmount()}
})
