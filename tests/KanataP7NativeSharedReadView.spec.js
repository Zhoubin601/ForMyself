import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import KanataP7SqliteView from '../src/features/chat/KanataP7SqliteView.vue'
import { createKanataP7NativeSharedReadStore } from '../src/application/kanataP7NativeSharedReadStore.js'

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
