import { expect,it,vi } from 'vitest'
import { mount,flushPromises } from '@vue/test-utils'
import KanataP7SqliteView from '../src/features/chat/KanataP7SqliteView.vue'

async function setup(organize=vi.fn(async()=>({status:'succeeded',taskId:'summary-t',memoryId:'memory-m',summary:'合成摘要独立读回',sourceCount:18}))){
  const readOutcome=vi.fn(async()=>({status:'succeeded',taskId:'summary-t',memoryId:'memory-m',summary:'已核对的摘要',sourceCount:18}))
  const readMembers=vi.fn(async()=>({entries:[{id:'actor-a',name:'角色甲'},{id:'actor-b',name:'角色乙'}],cursor:null}))
  const wrapper=mount(KanataP7SqliteView,{props:{store:{isDataLoaded:true,bindings:{
    world:{listWorlds:async()=>({entries:[{id:'world-a',title:'合成世界'}],cursor:null}),select:()=>({list:async()=>({entries:[{id:'conversation-a',title:'会话甲'},{id:'conversation-b',title:'会话乙'}]})})},
    chat:{activate:vi.fn(),send:vi.fn()},readRecent:async()=>({messages:[{id:'message-a',content:'合成原文'}]}),
    readSummaryMembers:readMembers,organizeSummary:organize,readSummaryOutcome:readOutcome,
  }}}})
  await flushPromises()
  await wrapper.findAll('button').find(b=>b.text()==='合成世界').trigger('click');await flushPromises()
  await wrapper.findAll('button').find(b=>b.text()==='会话甲').trigger('click');await flushPromises()
  return {wrapper,organize,readOutcome,readMembers}
}
const get=(wrapper,name)=>wrapper.get('[data-test="p7-summary-'+name+'"]')
it('uses an explicit chosen same-conversation role and confirmation; cancel never calls the provider',async()=>{
  const {wrapper,organize,readMembers}=await setup()
  try{
    await get(wrapper,'start').trigger('click');await flushPromises()
    expect(readMembers).toHaveBeenCalledWith({worldId:'world-a',conversationId:'conversation-a'},-1,expect.any(Function))
    expect(get(wrapper,'confirm').attributes()).toHaveProperty('disabled')
    await wrapper.get('[data-test=p7-summary-actor][data-role-id=actor-a]').trigger('click');expect(organize).not.toHaveBeenCalled()
    await get(wrapper,'close').trigger('click')
    expect(organize).not.toHaveBeenCalled()
    await get(wrapper,'start').trigger('click');await flushPromises()
    await wrapper.get('[data-test=p7-summary-actor][data-role-id=actor-b]').trigger('click')
    await get(wrapper,'confirm').trigger('click');await flushPromises()
    expect(organize).toHaveBeenCalledExactlyOnceWith({worldId:'world-a',conversationId:'conversation-a',instanceId:'actor-b'},
      {automatic:false,force:true,signal:expect.any(AbortSignal)},expect.any(Function))
    expect(get(wrapper,'result').text()).toContain('合成摘要独立读回')
    expect(wrapper.get('ol').text()).toContain('合成原文')
    await wrapper.get('[data-test=p7-summary-actor][data-role-id=actor-a]').trigger('click')
    expect(wrapper.find('[data-test=p7-summary-result]').exists()).toBe(false)
  }finally{wrapper.unmount()}
})
it('never repeats a summary with a missing receipt; explicitly reconcile exact task and same selected role',async()=>{
  const {wrapper,organize,readOutcome}=await setup(vi.fn(async()=>({status:'unconfirmed',taskId:'summary-t'})))
  try{
    await get(wrapper,'start').trigger('click');await flushPromises()
    await wrapper.get('[data-test=p7-summary-actor][data-role-id=actor-a]').trigger('click');await get(wrapper,'confirm').trigger('click');await flushPromises()
    expect(get(wrapper,'status').text()).toContain('不要重复整理')
    expect(wrapper.find('[data-test=p7-summary-confirm]').exists()).toBe(false)
    await get(wrapper,'reconcile').trigger('click');await flushPromises()
    expect(readOutcome).toHaveBeenCalledExactlyOnceWith({worldId:'world-a',conversationId:'conversation-a',instanceId:'actor-a'},'summary-t',expect.any(Function))
    expect(organize).toHaveBeenCalledTimes(1);expect(get(wrapper,'result').text()).toContain('已核对的摘要')
  }finally{wrapper.unmount()}
})
it('aborts a pending role summary on conversation change and hides the late result',async()=>{
  let finish,signal
  const organize=vi.fn((_scope,options)=>{signal=options.signal;return new Promise(resolve=>{finish=resolve})})
  const {wrapper}=await setup(organize)
  try{
    await get(wrapper,'start').trigger('click');await flushPromises()
    await wrapper.get('[data-test=p7-summary-actor][data-role-id=actor-a]').trigger('click');await get(wrapper,'confirm').trigger('click')
    expect(signal.aborted).toBe(false)
    await wrapper.findAll('button').find(b=>b.text()==='会话乙').trigger('click');await flushPromises()
    expect(signal.aborted).toBe(true)
    finish({status:'succeeded',taskId:'old-task',summary:'旧会话不能显示',sourceCount:18});await flushPromises()
    expect(wrapper.find('[data-test=p7-summary-result]').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('旧会话不能显示')
  }finally{wrapper.unmount()}
})
