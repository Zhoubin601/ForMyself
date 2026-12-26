import { mount, flushPromises } from '@vue/test-utils'
import { beforeEach, expect, it, vi } from 'vitest'
import NativeView from '../src/features/chat/KanataP7NativeChatRehearsalView.vue'
const mocked=vi.hoisted(()=>({chat:{probe:vi.fn(),enrollFresh:vi.fn(),activateFresh:vi.fn(),stageLegacyMigration:vi.fn(),publishLegacyMigration:vi.fn(),activateLegacyMigration:vi.fn(),adopt:vi.fn(),execute:vi.fn(),revoke:vi.fn()},app:{addListener:vi.fn(),getState:vi.fn()}}))
vi.mock('@capacitor/core',()=>({Capacitor:{isPluginAvailable:()=>false},registerPlugin:()=>mocked.chat}))
vi.mock('@capacitor/app',()=>({App:mocked.app}))
const button=name=>`[data-test=p7-native-${name}]`
const world={id:'world-'+'a'.repeat(32),title:'阿拜多斯合成'}
const conversations=Array.from({length:6},(_,i)=>({id:`conversation-${i}`,title:`会话${i}`}))
const calls=type=>mocked.chat.execute.mock.calls.map(([input])=>input.command).filter(c=>c.type===type)
const event=active=>window.dispatchEvent(new CustomEvent('kanata-p7-native-chat-lifecycle',{detail:active}))
beforeEach(()=>{
  vi.resetAllMocks()
  mocked.chat.probe.mockResolvedValue({state:'REHEARSAL_FRESH_READY'})
  mocked.chat.revoke.mockResolvedValue({})
  mocked.chat.adopt.mockResolvedValue({state:'READY',lease:'opaque',revision:1})
  mocked.app.addListener.mockResolvedValue({remove:vi.fn(async()=>{})})
  mocked.app.getState.mockResolvedValue({isActive:true})
})
function mockCommands({available=true,seeded=false,lost=false,pending=null}={}){
  mocked.chat.execute.mockImplementation(async({command})=>{
    const ok=data=>({state:'OK',data})
    switch(command.type){
      case 'listWorlds': return ok({entries:seeded?[world]:[]})
      case 'inspectDefaultPreset': return ok({available:available&&!seeded})
      case 'initializeDefaultPreset':
        if(lost==='before')throw Error('lost before commit')
        seeded=true
        if(pending)await pending
        if(lost)throw Error('lost receipt')
        return ok({worldId:world.id,digest:'b'.repeat(64)})
      case 'listConversations':return ok({worldId:world.id,entries:conversations})
      default:throw Error('unexpected')
    }
  })
}
async function unlock(view){
  await flushPromises();await view.get(button('chat-unlock')).trigger('click');await flushPromises()
}
it('explicit confirmation only after native empty proof, then exact world and six conversations read back',async()=>{
  mockCommands()
  const view=mount(NativeView)
  try{
    await unlock(view)
    expect(calls('inspectDefaultPreset')).toEqual([{type:'inspectDefaultPreset'}])
    await view.get(button('preset-start')).trigger('click')
    await view.get(button('preset-cancel')).trigger('click')
    expect(calls('initializeDefaultPreset')).toHaveLength(0)
    await view.get(button('preset-start')).trigger('click')
    await view.get(button('preset-confirm')).trigger('click');await flushPromises()
    expect(calls('initializeDefaultPreset')).toEqual([{type:'initializeDefaultPreset'}])
    expect(calls('listConversations')).toEqual([{type:'listConversations',worldId:world.id}])
    expect(view.findAll(button('world'))).toHaveLength(1)
    expect(view.findAll(button('conversation'))).toHaveLength(6)
    expect(view.find(button('preset-start')).exists()).toBe(false)
    expect(view.text()).toContain('五人预设已初始化')
    expect(calls('prepareFullReply')).toHaveLength(0)
  }finally{view.unmount()}
})
it.each([['REHEARSAL_FRESH_READY',false],['REHEARSAL_READY',true],['REHEARSAL_FRESH_RESTORED_READY',true]])('route %s with native availability %s cannot initialize',async(state,available)=>{
  mocked.chat.probe.mockResolvedValue({state});mockCommands({available})
  const view=mount(NativeView)
  try{
    await unlock(view)
    expect(calls('inspectDefaultPreset')).toHaveLength(state==='REHEARSAL_FRESH_READY'?1:0)
    expect(view.find(button('preset-start')).exists()).toBe(false)
    expect(calls('initializeDefaultPreset')).toHaveLength(0)
  }finally{view.unmount()}
})
it('lost seed acknowledgement locks and reconciles actual directory without automatic replay',async()=>{
  mockCommands({lost:true})
  const view=mount(NativeView)
  try{
    await unlock(view)
    await view.get(button('preset-start')).trigger('click')
    await view.get(button('preset-confirm')).trigger('click');await flushPromises()
    expect(view.find(button('chat-unlock')).exists()).toBe(true)
    expect(view.text()).toContain('上次目录写入结果未确认')
    event(false);event(true);await flushPromises()
    await unlock(view)
    expect(view.findAll(button('world'))).toHaveLength(1)
    expect(view.find(button('preset-start')).exists()).toBe(false)
    expect(calls('initializeDefaultPreset')).toHaveLength(1)
  }finally{view.unmount()}
})

it('uncertain empty store requires an explicit new review and no automatic retry',async()=>{
  mockCommands({lost:'before'})
  const view=mount(NativeView)
  try{
    await unlock(view)
    await view.get(button('preset-start')).trigger('click')
    await view.get(button('preset-confirm')).trigger('click');await flushPromises()
    event(false);event(true);await flushPromises();await unlock(view)
    expect(calls('initializeDefaultPreset')).toHaveLength(1)
    expect(view.get(button('preset-start')).attributes('disabled')).toBeDefined()
    expect(view.text()).toContain('上次目录写入结果未确认')
    await view.get(button('directory-review')).trigger('click')
    expect(view.get(button('preset-start')).attributes('disabled')).toBeUndefined()
    expect(calls('initializeDefaultPreset')).toHaveLength(1)
  }finally{view.unmount()}
})
it('backgrounded in-flight preset cannot publish a stale result or dispatch again',async()=>{
  let resolve
  const pending=new Promise(done=>{resolve=done})
  mockCommands({pending})
  const view=mount(NativeView)
  try{
    await unlock(view)
    await view.get(button('preset-start')).trigger('click')
    await view.get(button('preset-confirm')).trigger('click');await flushPromises()
    expect(calls('initializeDefaultPreset')).toHaveLength(1)
    event(false);event(true);await flushPromises()
    resolve();await flushPromises()
    expect(view.find(button('world')).exists()).toBe(false)
    expect(view.text()).toContain('上次目录写入结果未确认')
    expect(calls('initializeDefaultPreset')).toHaveLength(1)
  }finally{view.unmount()}
})

it.each(['SEALED','CANCELLED','lost'])('fresh native enrollment %s sends no password and never automatically retries',async state=>{
  mocked.chat.probe.mockResolvedValueOnce({state:'REHEARSAL_FRESH_ENROLLMENT_AVAILABLE'})
    .mockResolvedValue({state:state==='CANCELLED'?'REHEARSAL_FRESH_ENROLLMENT_AVAILABLE':'REHEARSAL_FRESH_SEALED'})
  if(state==='lost')mocked.chat.enrollFresh.mockRejectedValue(Error('lost native result'))
  else mocked.chat.enrollFresh.mockResolvedValue({state})
  const view=mount(NativeView)
  try{
    await flushPromises()
    expect(view.find(button('fresh-enroll')).exists()).toBe(true)
    expect(mocked.chat.enrollFresh).not.toHaveBeenCalled()
    await view.get(button('fresh-enroll')).trigger('click');await flushPromises()
    expect(mocked.chat.enrollFresh.mock.calls).toEqual([[{}]])
    expect(mocked.chat.adopt).not.toHaveBeenCalled()
    expect(mocked.chat.execute).not.toHaveBeenCalled()
    if(state==='CANCELLED')expect(view.find(button('fresh-enroll')).exists()).toBe(true)
    else{
      expect(view.find(button('fresh-enroll')).exists()).toBe(false)
      expect(view.find(button('chat-unlock')).exists()).toBe(false)
      expect(view.text()).toContain('首次建库已安全封存')
    }
  }finally{view.unmount()}
})

it.each(['REHEARSAL_FRESH_SEALED','REHEARSAL_FRESH_WRITER_PREPARED'])('explicit native empty activation for %s uses no renderer credentials or automatic adopt',async state=>{
  mocked.chat.probe.mockResolvedValueOnce({state}).mockResolvedValue({state:'REHEARSAL_FRESH_READY'})
  mocked.chat.activateFresh.mockResolvedValue({state:'ACTIVE'})
  const view=mount(NativeView)
  try{
    await flushPromises();expect(view.find(button('fresh-activate')).exists()).toBe(true)
    expect(mocked.chat.activateFresh).not.toHaveBeenCalled()
    await view.get(button('fresh-activate')).trigger('click');await flushPromises()
    expect(mocked.chat.activateFresh.mock.calls).toEqual([[{}]])
    expect(mocked.chat.adopt).not.toHaveBeenCalled();expect(mocked.chat.execute).not.toHaveBeenCalled()
    expect(view.find(button('fresh-activate')).exists()).toBe(false)
    expect(view.find(button('chat-unlock')).exists()).toBe(true)
  }finally{view.unmount()}
})

it('explicit old-store stage and separate publish never auto-repeat or expose renderer password',async()=>{
  mocked.chat.probe.mockResolvedValueOnce({state:'REHEARSAL_LEGACY_MIGRATION_AVAILABLE'})
    .mockResolvedValueOnce({state:'REHEARSAL_LEGACY_CANDIDATE_PRESENT'})
    .mockResolvedValue({state:'REHEARSAL_LEGACY_PUBLISHED'})
  mocked.chat.stageLegacyMigration.mockResolvedValue({state:'SEALED'})
  mocked.chat.publishLegacyMigration.mockResolvedValue({state:'PUBLISHED'})
  const view=mount(NativeView)
  try{
    await flushPromises()
    expect(view.find(button('legacy-stage')).exists()).toBe(true)
    expect(mocked.chat.stageLegacyMigration).not.toHaveBeenCalled()
    await view.get(button('legacy-stage')).trigger('click');await flushPromises()
    expect(mocked.chat.stageLegacyMigration.mock.calls).toEqual([[{}]])
    expect(mocked.chat.publishLegacyMigration).not.toHaveBeenCalled()
    expect(view.find(button('legacy-publish')).exists()).toBe(true)
    await view.get(button('legacy-publish')).trigger('click');await flushPromises()
    expect(mocked.chat.publishLegacyMigration.mock.calls).toEqual([[{}]])
    expect(mocked.chat.adopt).not.toHaveBeenCalled();expect(mocked.chat.execute).not.toHaveBeenCalled()
    expect(view.find(button('legacy-publish')).exists()).toBe(false)
    expect(view.find(button('chat-unlock')).exists()).toBe(false)
    expect(view.text()).toContain('原库保留')
  }finally{view.unmount()}
})

it('published old store requires an explicit native activation; never auto-unlocks a migrated dataset',async()=>{
  mocked.chat.probe.mockResolvedValueOnce({state:'REHEARSAL_LEGACY_PUBLISHED'})
    .mockResolvedValue({state:'REHEARSAL_READY'})
  mocked.chat.activateLegacyMigration.mockResolvedValue({state:'ACTIVE'})
  const view=mount(NativeView)
  try{
    await flushPromises()
    expect(view.find(button('legacy-activate')).exists()).toBe(true)
    expect(mocked.chat.activateLegacyMigration).not.toHaveBeenCalled()
    await view.get(button('legacy-activate')).trigger('click');await flushPromises()
    expect(mocked.chat.activateLegacyMigration.mock.calls).toEqual([[{}]])
    expect(mocked.chat.adopt).not.toHaveBeenCalled();expect(mocked.chat.execute).not.toHaveBeenCalled()
    expect(view.find(button('legacy-activate')).exists()).toBe(false)
    expect(view.find(button('chat-unlock')).exists()).toBe(true)
  }finally{view.unmount()}
})
