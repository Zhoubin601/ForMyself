import {mount,flushPromises} from '@vue/test-utils'
import {beforeEach,expect,it,vi} from 'vitest'
import NativeView from '../src/features/chat/KanataP7NativeChatRehearsalView.vue'
const mocked=vi.hoisted(()=>({chat:{probe:vi.fn(),adopt:vi.fn(),execute:vi.fn(),revoke:vi.fn()},app:{addListener:vi.fn(),getState:vi.fn()}}))
vi.mock('@capacitor/core',()=>({Capacitor:{isPluginAvailable:()=>false},registerPlugin:()=>mocked.chat}))
vi.mock('@capacitor/app',()=>({App:mocked.app}))
const button=name=>`[data-test=p7-native-${name}]`
const scope={worldId:'world',conversationId:'conversation',instanceId:'actor'},memoryId='candidate'
const ticket='12345678-1234-4234-8234-123456789abc'
const calls=type=>mocked.chat.execute.mock.calls.map(([input])=>input.command).filter(c=>c.type===type)
const world={worldId:'world',worldRevision:1,timeZone:'UTC',lastSimulatedAt:1000,autonomyEnabled:false,proactiveEnabled:false,notificationsEnabled:false}
const actor={id:'actor',revision:1,autonomyEnabled:false,proactiveEnabled:false}
const root={id:memoryId,key:'合成事实',content:'原生候选正文',layer:'L3',status:'candidate',revision:1,sourceCount:8}
beforeEach(()=>{
  vi.resetAllMocks();mocked.chat.probe.mockResolvedValue({state:'REHEARSAL_READY'});mocked.chat.revoke.mockResolvedValue({})
  mocked.chat.adopt.mockResolvedValue({state:'READY',lease:'opaque',revision:1})
  mocked.app.addListener.mockResolvedValue({remove:vi.fn(async()=>{})});mocked.app.getState.mockResolvedValue({isActive:true})
})
function mockCommands({paged=false,lost=false}={}){
  let done=false
  const entries=Array.from({length:51},(_,i)=>({id:'old-'+String(i).padStart(2,'0'),status:'active',revision:1,resolved:false}))
  const preview={...scope,memoryId,ticket,revision:1,root,conflictCount:paged?51:0,reviewedCount:paged?50:0,more:paged,entries:paged?entries.slice(0,50):[]}
  mocked.chat.execute.mockImplementation(async({command:c})=>{
    const ok=data=>({state:'OK',data:JSON.parse(JSON.stringify(data))})
    switch(c.type){
      case 'listWorlds':return ok({entries:[{id:'world',title:'世界'}]})
      case 'listConversations':return ok({worldId:scope.worldId,entries:[{id:scope.conversationId,title:'私聊'}]})
      case 'inspectConversationKind':return ok({worldId:scope.worldId,conversationId:scope.conversationId,kind:'private'})
      case 'inspectDeferredReply':return ok({worldId:scope.worldId,conversationId:scope.conversationId,status:'none',sourceId:'',checkAt:0})
      case 'readConversation':return ok({worldId:scope.worldId,conversationId:scope.conversationId,messages:[]})
      case 'inspectWorldActivity':return ok({changed:false,projection:{world}})
      case 'inspectActorActivity':return ok({changed:false,projection:{world,actor}})
      case 'listActors':return ok({worldId:scope.worldId,entries:[{id:scope.instanceId,title:'角色'}]})
      case 'listMemoryCandidates':return ok({...scope,entries:done?[]:[{id:memoryId,key:root.key,revision:1,sourceCount:8}]})
      case 'previewMemoryCandidate':return ok(preview)
      case 'nextMemoryCandidate':return ok({...preview,reviewedCount:51,more:false,entries:entries.slice(50)})
      case 'confirmMemoryCandidate':done=true;if(lost)throw Error('unknown');return ok({...scope,memoryId,ticket,revision:2,sourceCount:8,status:c.decision==='adopt'?'active':'deleted'})
      case 'inspectMemoryCandidateOutcome':return ok({...scope,memoryId,revision:done?2:1,sourceCount:8,status:done?'deleted':'candidate',confirmed:false,redacted:done})
      default:throw Error('unexpected '+c.type)
    }
  })
}
async function openScope(view){
  await flushPromises();await view.get(button('chat-unlock')).trigger('click');await flushPromises()
  await view.get(button('world')).trigger('click');await flushPromises();await view.get(button('conversation')).trigger('click');await flushPromises()
  await view.get(button('activity-controls')).trigger('click');await flushPromises();await view.get(button('activity-actor')).trigger('click');await flushPromises()
}
async function open(view){
  await openScope(view)
  await view.get(button('memory-candidates')).trigger('click');await flushPromises()
  await view.get(button('memory-candidate')).trigger('click');await flushPromises()
}
it('all conflict pages are visible before explicit adoption, then validated cold receipt and list refresh',async()=>{
  mockCommands({paged:true});const view=mount(NativeView)
  try{
    await open(view);expect(view.get(button('memory-review-content')).text()).toBe(root.content)
    expect(view.find(button('memory-adopt')).exists()).toBe(false)
    expect(calls('confirmMemoryCandidate')).toHaveLength(0)
    await view.get(button('memory-review-next')).trigger('click');await flushPromises()
    expect(view.text()).toContain('已查看 51 条')
    await view.get(button('memory-adopt')).trigger('click');await flushPromises()
    expect(calls('confirmMemoryCandidate')).toHaveLength(0)
    await view.get(button('memory-review-confirm')).trigger('click');await flushPromises()
    expect(calls('confirmMemoryCandidate')).toEqual([{type:'confirmMemoryCandidate',...scope,memoryId,ticket,decision:'adopt'}])
    expect(view.text()).toContain('候选记忆已采用并独立读回')
    expect(view.find(button('memory-candidate')).exists()).toBe(false)
  }finally{view.unmount()}
})
it('uncertain discard locks and never repeats any candidate mutation',async()=>{
  mockCommands({lost:true});const view=mount(NativeView)
  try{
    await open(view);await view.get(button('memory-dismiss')).trigger('click')
    expect(calls('confirmMemoryCandidate')).toHaveLength(0)
    await view.get(button('memory-review-confirm')).trigger('click');await flushPromises()
    expect(calls('confirmMemoryCandidate')).toHaveLength(1)
    expect(view.text()).toContain('候选记忆处理结果未确认')
    expect(view.find(button('memory-review-content')).exists()).toBe(false)
    expect(mocked.chat.adopt).toHaveBeenCalledTimes(1)
    await openScope(view)
    expect(view.get(button('memory-candidates')).attributes('disabled')).toBeDefined()
    await view.get(button('memory-review-inspect')).trigger('click');await flushPromises()
    expect(calls('inspectMemoryCandidateOutcome')).toEqual([{type:'inspectMemoryCandidateOutcome',...scope,memoryId}])
    expect(calls('confirmMemoryCandidate')).toHaveLength(1)
    expect(view.find(button('memory-review-uncertain')).exists()).toBe(false)
    expect(view.text()).toContain('已核实上次候选记忆处理成功')
    expect(mocked.chat.adopt).toHaveBeenCalledTimes(2)
  }finally{view.unmount()}
})
