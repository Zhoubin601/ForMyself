import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import KanataP7SqliteView from '../src/features/chat/KanataP7SqliteView.vue'
import { createKanataP7NativeSharedReadStore, createSignedNativeSourceHintPort } from '../src/application/kanataP7NativeSharedReadStore.js'

const ready={state:'READY',lease:'signed-only-fixture',revision:1}
const ok=data=>({state:'OK',data})
const guard=()=>{}
const entry={id:'world-1',title:'虚构世界'}
const conversation={id:'conversation-1',title:'虚构会话'}
function port(){
  return {
    adopt:vi.fn(async()=>ready),
    revoke:vi.fn(async()=>{}),
    execute:vi.fn(async({session,command})=>{
      expect(session).toEqual(ready)
      if(command.type==='listWorlds')return ok({entries:[entry]})
      if(command.type==='listConversations')return ok({worldId:'world-1',entries:[conversation]})
      if(command.type==='readConversation')return ok({worldId:'world-1',conversationId:'conversation-1',hasMore:true,
        messages:[{id:'message-1',role:'user',text:'虚构内容',truncated:true}]})
      throw Error('unexpected command')
    }),
  }
}
let mounted,controller
afterEach(()=>{mounted?.unmount();controller?.dispose();mounted=null;controller=null})

describe('existing product view backed by actual native session contract, read-only candidate',()=>{
  it('no access before native unlock; shared world, conversation, message preview and lock',async()=>{
    const native=port()
    controller=createKanataP7NativeSharedReadStore(native)
    expect(await controller.unlock()).toBe(false)
    expect(native.adopt).not.toHaveBeenCalled()
    controller.setForeground(true)
    expect(await controller.unlock()).toBe(true)
    expect(native.revoke).toHaveBeenCalled()
    mounted=mount(KanataP7SqliteView,{props:{store:controller.store}})
    await flushPromises()
    await mounted.get('[data-world-id=world-1]').trigger('click');await flushPromises()
    await mounted.get('[data-conversation-id=conversation-1]').trigger('click');await flushPromises()
    expect(mounted.get('[data-message-id=message-1]').text()).toContain('虚构内容')
    expect(mounted.get('[data-message-id=message-1]').text()).toContain('有界预览')
    expect(mounted.text()).toContain('历史原文仍保留')
    expect(mounted.find('[data-test=kanata-p7-send-form]').exists()).toBe(false)
    expect(controller.store.bindings.chat).toBeUndefined()
    expect(native.execute.mock.calls.map(([x])=>x.command.type)).toEqual(['listWorlds','listConversations','readConversation'])
    await controller.lock();await flushPromises()
    expect(controller.store.bindings).toBeNull()
    expect(mounted.find('[data-message-id=message-1]').exists()).toBe(false)
    expect(mounted.find('[data-world-id=world-1]').exists()).toBe(false)
  })
  it('stale read after pause never resurrects old data or invalidates new adoption',async()=>{
    const native=port()
    let resolveRead
    const held=new Promise(resolve=>{resolveRead=resolve})
    native.execute.mockImplementationOnce(async()=>held)
    controller=createKanataP7NativeSharedReadStore(native)
    controller.setForeground(true);await controller.unlock()
    const old=controller.store.bindings
    const pending=old.readRecent({worldId:'world-1',conversationId:'conversation-1'},guard)
    await flushPromises()
    controller.resetLifecycle(false);expect(controller.store.bindings).toBeNull()
    controller.resetLifecycle(true);expect(await controller.unlock()).toBe(true)
    resolveRead(ok({worldId:'world-1',conversationId:'conversation-1',messages:[{id:'old',role:'user',text:'old synthetic'}]}))
    await expect(pending).rejects.toThrow()
    expect(controller.store.isDataLoaded).toBe(true)
    expect(controller.store.bindings).not.toBe(old)
    const page=await controller.store.bindings.world.listWorlds(undefined,guard)
    expect(page.entries).toEqual([entry])
  })
  it('stale guard refuses before dispatch; native refusal clears the rendered authority without retry',async()=>{
    const native=port()
    controller=createKanataP7NativeSharedReadStore(native)
    controller.setForeground(true);await controller.unlock()
    await expect(controller.store.bindings.world.listWorlds(undefined,()=>{throw Error('stale view')})).rejects.toThrow('stale view')
    expect(native.execute).not.toHaveBeenCalled();expect(controller.store.isDataLoaded).toBe(true)
    native.execute.mockResolvedValueOnce({state:'EXPIRED'})
    await expect(controller.store.bindings.world.listWorlds(undefined,guard)).rejects.toThrow()
    expect(controller.store.bindings).toBeNull()
    expect(controller.store.revoked).toBe(true)
    expect(native.adopt).toHaveBeenCalledTimes(1)
    expect(native.execute).toHaveBeenCalledTimes(1)
  })
})

const sourceId='00000000-0000-4000-8000-000000000011'
const sourceTicket='00000000-0000-4000-8000-000000000012'
const sourceScope={worldId:'world-1',conversationId:'conversation-1'}
function hints(){
  let value=null
  return {load:()=>value,save:hint=>{value=JSON.parse(JSON.stringify(hint))},clear:()=>{value=null}}
}
function writerPort(hint,lose=false){
  const native=port()
  let saved=false
  const original=native.execute.getMockImplementation()
  native.execute.mockImplementation(async input=>{
    const {command}=input
    if(command.type==='prepareSourceSend')return ok({...sourceScope,ticket:sourceTicket,messageId:sourceId})
    if(command.type==='commitSourceSend'){
      expect(hint.load()).toEqual({...sourceScope,messageId:sourceId})
      expect(command.ticket).toBe(sourceTicket)
      saved=true
      if(lose)throw Error('synthetic lost reply after commit')
      return ok({...sourceScope,messageId:sourceId})
    }
    if(command.type==='inspectSourceSend')return ok({...sourceScope,messageId:sourceId,status:saved?'present':'unconfirmed'})
    if(command.type==='readConversation'&&saved)return ok({...sourceScope,messages:[{id:sourceId,role:'user',text:'synthetic source'}]})
    return original(input)
  })
  return native
}
describe('explicit signed source-only shared writer candidate',()=>{
  it('actual existing product composer persists a nonsecret hint before committing, reads exact ID and never calls a model',async()=>{
    const hint=hints(),native=writerPort(hint)
    controller=createKanataP7NativeSharedReadStore(native,{sourceHintPort:hint})
    controller.setForeground(true);await controller.unlock()
    mounted=mount(KanataP7SqliteView,{props:{store:controller.store}})
    await flushPromises()
    await mounted.get('[data-world-id=world-1]').trigger('click');await flushPromises()
    await mounted.get('[data-conversation-id=conversation-1]').trigger('click');await flushPromises()
    await mounted.get('[data-test=kanata-p7-send-textarea]').setValue('synthetic source')
    await mounted.get('[data-test=kanata-p7-send-form]').trigger('submit');await flushPromises()
    expect(mounted.get('[data-message-id="'+sourceId+'"]').text()).toContain('synthetic source')
    expect(mounted.text()).toContain('消息已保存，回复未完成')
    expect(hint.load()).toBeNull();expect(controller.store.pendingSource).toBeNull()
    expect(native.execute.mock.calls.map(([x])=>x.command.type).slice(-4)).toEqual(['prepareSourceSend','commitSourceSend','inspectSourceSend','readConversation'])
  })
  it('lost commit response keeps only the opaque hint over a fresh controller, then exact ID reconciliation clears it',async()=>{
    const hint=hints(),native=writerPort(hint,true)
    controller=createKanataP7NativeSharedReadStore(native,{sourceHintPort:hint})
    controller.setForeground(true);await controller.unlock()
    const chat=controller.store.bindings.chat
    chat.activate(sourceScope)
    await expect(chat.send(sourceScope.conversationId,{text:'synthetic source',timing:'immediate'})).rejects.toThrow('SEND_UNCONFIRMED')
    expect(hint.load()).toEqual({...sourceScope,messageId:sourceId})
    expect(JSON.stringify(hint.load())).not.toContain('synthetic source')
    expect(controller.store.isDataLoaded).toBe(false)
    controller.dispose()
    controller=createKanataP7NativeSharedReadStore(native,{sourceHintPort:hint})
    controller.setForeground(true);await controller.unlock()
    expect(controller.store.pendingSource).toEqual({...sourceScope,messageId:sourceId})
    controller.store.bindings.chat.activate(sourceScope)
    await expect(controller.store.bindings.chat.send(sourceScope.conversationId,{text:'no replay',timing:'immediate'})).rejects.toThrow('SEND_UNCONFIRMED')
    expect(await controller.reconcilePending()).toBe(true)
    expect(hint.load()).toBeNull();expect(controller.store.pendingSource).toBeNull()
    expect(native.execute.mock.calls.filter(([x])=>x.command.type==='commitSourceSend')).toHaveLength(1)
  })
  it('cannot dispatch any mutation without verified persistent hint storage',async()=>{
    const hint={load:()=>null,save:()=>{throw Error('synthetic storage unavailable')},clear:()=>{}}
    const native=writerPort(hint)
    controller=createKanataP7NativeSharedReadStore(native,{sourceHintPort:hint})
    controller.setForeground(true);await controller.unlock()
    controller.store.bindings.chat.activate(sourceScope)
    await expect(controller.store.bindings.chat.send(sourceScope.conversationId,{text:'synthetic source',timing:'immediate'})).rejects.toThrow()
    expect(controller.store.hintBlocked).toBe(true)
    expect(native.execute.mock.calls.filter(([x])=>x.command.type==='commitSourceSend')).toHaveLength(0)
  })
  it('malformed persisted hint cannot acquire write authority, no silent deletion',async()=>{
    const storage={getItem:vi.fn(()=>JSON.stringify({worldId:'world-1',messageId:'forged',text:'not allowed'})),setItem:vi.fn(),removeItem:vi.fn()}
    const hint=createSignedNativeSourceHintPort(storage),native=port()
    controller=createKanataP7NativeSharedReadStore(native,{sourceHintPort:hint})
    controller.setForeground(true);await controller.unlock()
    expect(controller.store.hintBlocked).toBe(true)
    const chat=controller.store.bindings.chat;chat.activate(sourceScope)
    await expect(chat.send(sourceScope.conversationId,{text:'not allowed',timing:'immediate'})).rejects.toThrow()
    expect(storage.removeItem).not.toHaveBeenCalled();expect(native.execute).not.toHaveBeenCalled()
  })
  it('another renderer recovery hint is never overwritten or cleared',async()=>{
    const hint=hints(),native=port()
    const other={...sourceScope,messageId:'00000000-0000-4000-8000-000000000099'}
    native.execute.mockImplementation(async({command})=>{
      if(command.type==='prepareSourceSend'){
        hint.save(other)
        return ok({...sourceScope,ticket:sourceTicket,messageId:sourceId})
      }
      throw Error('must not commit over another hint')
    })
    controller=createKanataP7NativeSharedReadStore(native,{sourceHintPort:hint})
    controller.setForeground(true);await controller.unlock()
    const chat=controller.store.bindings.chat;chat.activate(sourceScope)
    await expect(chat.send(sourceScope.conversationId,{text:'synthetic',timing:'immediate'})).rejects.toThrow()
    expect(hint.load()).toEqual(other);expect(controller.store.hintBlocked).toBe(true)
    expect(native.execute.mock.calls.map(([x])=>x.command.type)).toEqual(['prepareSourceSend'])
  })

})
