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


const sourceId='00000000-0000-4000-8000-000000000011'
const sourceTicket='00000000-0000-4000-8000-000000000012'
const sourceScope={worldId:'world-1',conversationId:'conversation-1'}
function writerPort(mode='ok'){
  const native=port()
  let saved=false,journal=null
  const original=native.execute.getMockImplementation()
  native.execute.mockImplementation(async input=>{
    const {command}=input
    if(command.type==='inspectPendingSourceSend'){
      if(mode==='malformed')return ok({status:'pending',messageId:'forged'})
      return ok(journal?{status:'pending',...journal}:{status:'none'})
    }
    if(command.type==='prepareSourceSend'){
      if(mode==='conflict')journal={...sourceScope,messageId:'00000000-0000-4000-8000-000000000099'}
      return ok({...sourceScope,ticket:sourceTicket,messageId:sourceId})
    }
    if(command.type==='commitSourceSend'){
      expect(command.ticket).toBe(sourceTicket)
      if(mode==='journal-error'||journal!==null)throw Error('native durable hint refused')
      // Native persists its authenticated hint before the real mutation.
      journal={...sourceScope,messageId:sourceId}
      saved=true
      if(mode==='lose')throw Error('synthetic lost reply after commit')
      return ok({...sourceScope,messageId:sourceId})
    }
    if(command.type==='inspectSourceSend'){
      const present=saved&&command.messageId===sourceId
      if(present&&journal?.messageId===sourceId)journal=null
      return ok({...sourceScope,messageId:command.messageId,status:present?'present':'unconfirmed'})
    }
    if(command.type==='readConversation'&&saved)return ok({...sourceScope,messages:[{id:sourceId,role:'user',text:'synthetic source'}]})
    return original(input)
  })
  return {native,get saved(){return saved},get journal(){return journal}}
}
describe('explicit signed source-only shared writer backed by native durable receipt',()=>{
  it('existing product composer awaits native source confirmation and reads exact ID; never calls a model',async()=>{
    const p=writerPort()
    controller=createKanataP7NativeSharedReadStore(p.native,{sourceWriteCandidate:true})
    controller.setForeground(true);await controller.unlock()
    mounted=mount(KanataP7SqliteView,{props:{store:controller.store}})
    await flushPromises()
    await mounted.get('[data-world-id=world-1]').trigger('click');await flushPromises()
    await mounted.get('[data-conversation-id=conversation-1]').trigger('click');await flushPromises()
    await mounted.get('[data-test=kanata-p7-send-textarea]').setValue('synthetic source')
    await mounted.get('[data-test=kanata-p7-send-form]').trigger('submit');await flushPromises()
    expect(mounted.get('[data-message-id="'+sourceId+'"]').text()).toContain('synthetic source')
    expect(mounted.text()).toContain('消息已保存，回复未完成')
    expect(p.journal).toBeNull();expect(controller.store.pendingSource).toBeNull()
    expect(p.native.execute.mock.calls.map(([x])=>x.command.type).slice(-4)).toEqual(['prepareSourceSend','commitSourceSend','inspectSourceSend','readConversation'])
  })
  it('lost commit then entirely fresh controller obtains native-only durable hint and exact reconciliation without replay',async()=>{
    const p=writerPort('lose')
    controller=createKanataP7NativeSharedReadStore(p.native,{sourceWriteCandidate:true})
    controller.setForeground(true);await controller.unlock()
    let chat=controller.store.bindings.chat
    chat.activate(sourceScope)
    await expect(chat.send(sourceScope.conversationId,{text:'synthetic source',timing:'immediate'})).rejects.toThrow('SEND_UNCONFIRMED')
    expect(p.journal).toEqual({...sourceScope,messageId:sourceId})
    expect(controller.store.isDataLoaded).toBe(false)
    controller.dispose()
    controller=createKanataP7NativeSharedReadStore(p.native,{sourceWriteCandidate:true})
    // New renderer had no local recovery data. It must read after native auth.
    expect(controller.store.pendingSource).toBeNull()
    controller.setForeground(true);await controller.unlock()
    expect(controller.store.pendingSource).toEqual({...sourceScope,messageId:sourceId})
    chat=controller.store.bindings.chat
    chat.activate(sourceScope)
    await expect(chat.send(sourceScope.conversationId,{text:'no replay',timing:'immediate'})).rejects.toThrow('SEND_UNCONFIRMED')
    expect(await controller.reconcilePending()).toBe(true)
    expect(p.journal).toBeNull();expect(controller.store.pendingSource).toBeNull()
    expect(p.native.execute.mock.calls.filter(([x])=>x.command.type==='commitSourceSend')).toHaveLength(1)
  })
  it('native journal failure cannot mutate source; no automatic retry',async()=>{
    const p=writerPort('journal-error')
    controller=createKanataP7NativeSharedReadStore(p.native,{sourceWriteCandidate:true})
    controller.setForeground(true);await controller.unlock()
    const chat=controller.store.bindings.chat;chat.activate(sourceScope)
    await expect(chat.send(sourceScope.conversationId,{text:'synthetic source',timing:'immediate'})).rejects.toThrow()
    expect(p.saved).toBe(false)
    expect(p.native.execute.mock.calls.filter(([x])=>x.command.type==='commitSourceSend')).toHaveLength(1)
    expect(controller.store.isDataLoaded).toBe(false)
  })
  it('malformed native hint blocks authenticated write view rather than silently falling back',async()=>{
    const p=writerPort('malformed')
    controller=createKanataP7NativeSharedReadStore(p.native,{sourceWriteCandidate:true})
    controller.setForeground(true);expect(await controller.unlock()).toBe(false)
    expect(controller.store.hintBlocked).toBe(true)
    expect(controller.store.bindings).toBeNull()
    expect(p.native.execute.mock.calls.map(([x])=>x.command.type)).toEqual(['inspectPendingSourceSend'])
  })
  it('native concurrent journal conflict does not overwrite another hint',async()=>{
    const p=writerPort('conflict')
    controller=createKanataP7NativeSharedReadStore(p.native,{sourceWriteCandidate:true})
    controller.setForeground(true);await controller.unlock()
    const chat=controller.store.bindings.chat;chat.activate(sourceScope)
    await expect(chat.send(sourceScope.conversationId,{text:'synthetic',timing:'immediate'})).rejects.toThrow()
    expect(p.saved).toBe(false)
    const other={...sourceScope,messageId:'00000000-0000-4000-8000-000000000099'}
    expect(p.journal).toEqual(other)
    expect(await controller.unlock()).toBe(true)
    expect(controller.store.pendingSource).toEqual(other)
  })
})

describe('shared composer uses existing native provider orchestration',()=>{
  const replyId='00000000-0000-4000-8000-000000000014'
  const attemptId='attempt-00000000-0000-4000-8000-000000000015'
  function replyPort(fail=false){
    const p=writerPort(),original=p.native.execute.getMockImplementation()
    let committed=false
    p.native.execute.mockImplementation(async input=>{
      const {command}=input
      if(command.type==='inspectConversationKind')return ok({...sourceScope,kind:'private'})
      if(command.type==='prepareFullReply')return ok({...sourceScope,sourceId,ticket:sourceTicket,messages:[{role:'system',content:'fixture'},{role:'user',content:'synthetic source'}]})
      if(command.type==='recordFullReplyAttempt'){
        const attempt=JSON.parse(command.attemptJson)
        return ok({...sourceScope,attemptId:attempt.id,status:attempt.status})
      }
      if(command.type==='verifyFullReplyDispatch')return ok({...sourceScope,attemptId,status:'ready'})
      if(command.type==='commitFullReply'){
        committed=true
        if(fail)throw Error('reply acknowledgement missing')
        return ok({...sourceScope,sourceId,messageId:replyId})
      }
      if(command.type==='readConversation'&&committed)return ok({...sourceScope,messages:[{id:replyId,role:'assistant',text:'complete'},{id:sourceId,role:'user',text:'synthetic source'}]})
      return original(input)
    })
    return p
  }
  const completeForPrepared=()=>async({onAttempt,beforeTransport})=>{
    await onAttempt({id:attemptId,status:'pending'})
    await beforeTransport()
    await onAttempt({id:attemptId,status:'succeeded'})
    return {content:'complete',attemptId}
  }
  it('same send awaits existing native source, provider accounting, reply and exact readback',async()=>{
    const p=replyPort()
    controller=createKanataP7NativeSharedReadStore(p.native,{sourceWriteCandidate:true,completeForPrepared})
    controller.setForeground(true);await controller.unlock()
    const chat=controller.store.bindings.chat;chat.activate(sourceScope)
    await chat.send(sourceScope.conversationId,{text:'synthetic source',timing:'immediate'})
    expect(p.native.execute.mock.calls.map(([x])=>x.command.type)).toEqual([
      'inspectPendingSourceSend','prepareSourceSend','commitSourceSend','inspectSourceSend','inspectConversationKind',
      'prepareFullReply','recordFullReplyAttempt','verifyFullReplyDispatch','recordFullReplyAttempt','commitFullReply','readConversation'])
    expect(controller.store.pendingSource).toBeNull()
  })
  it('missing reply acknowledgement preserves the confirmed source, revokes and never retries',async()=>{
    const p=replyPort(true)
    controller=createKanataP7NativeSharedReadStore(p.native,{sourceWriteCandidate:true,completeForPrepared})
    controller.setForeground(true);await controller.unlock()
    const chat=controller.store.bindings.chat;chat.activate(sourceScope)
    await expect(chat.send(sourceScope.conversationId,{text:'synthetic source',timing:'immediate'})).rejects.toMatchObject({sourceSaved:true,messageId:sourceId})
    expect(p.saved).toBe(true);expect(controller.store.pendingSource).toBeNull()
    expect(controller.store.isDataLoaded).toBe(false)
    expect(p.native.execute.mock.calls.filter(([x])=>x.command.type==='commitSourceSend')).toHaveLength(1)
    expect(p.native.execute.mock.calls.filter(([x])=>x.command.type==='commitFullReply')).toHaveLength(1)
  })
})

it('new app-owned empty database seeds only after explicit shared product confirmation',async()=>{
  const p=writerPort(),native=p.native,original=native.execute.getMockImplementation()
  let seeded=false
  native.execute.mockImplementation(async input=>{
    const {command}=input
    if(command.type==='listWorlds'&&!seeded)return ok({entries:[]})
    if(command.type==='inspectDefaultPreset')return ok({available:!seeded})
    if(command.type==='initializeDefaultPreset'){
      seeded=true
      return ok({worldId:'world-00000000000000000000000000000000',digest:'a'.repeat(64)})
    }
    return original(input)
  })
  controller=createKanataP7NativeSharedReadStore(native,{sourceWriteCandidate:true,productPreset:true})
  controller.setForeground(true);await controller.unlock()
  mounted=mount(KanataP7SqliteView,{props:{store:controller.store}})
  await flushPromises()
  expect(seeded).toBe(false)
  await mounted.get('[data-test=p7-product-preset-request]').trigger('click')
  expect(seeded).toBe(false)
  await mounted.get('[data-test=p7-product-preset-confirm]').trigger('click');await flushPromises()
  expect(seeded).toBe(true)
  expect(mounted.get('[data-world-id=world-1]').exists()).toBe(true)
  expect(native.execute.mock.calls.filter(([x])=>x.command.type==='initializeDefaultPreset')).toHaveLength(1)
})

it('product foreground reauthentication resumes native due scan but never interrupts interactive editing or a revoked owner',async()=>{
  const p=writerPort(),native=p.native,original=native.execute.getMockImplementation()
  const completeForPrepared=vi.fn(async()=>{throw Error('No provider should run without a due task')})
  native.execute.mockImplementation(async input=>{
    if(input.command.type==='listDueDeferredScopes')return ok({entries:[]})
    return original(input)
  })
  controller=createKanataP7NativeSharedReadStore(native,{sourceWriteCandidate:true,productPreset:true,completeForPrepared})
  const scans=()=>native.execute.mock.calls.filter(([x])=>x.command.type==='listDueDeferredScopes').length
  vi.useFakeTimers()
  try{
    controller.setForeground(true);expect(await controller.unlock()).toBe(true)
    expect(controller.store.dueEnabled).toBe(true);controller.store.bindings.due.setInteractiveBusy(true)
    await vi.advanceTimersByTimeAsync(0);expect(scans()).toBe(0)
    controller.store.bindings.due.setInteractiveBusy(false)
    await vi.advanceTimersByTimeAsync(2000);expect(scans()).toBe(1)
    expect(completeForPrepared).not.toHaveBeenCalled()
    controller.resetLifecycle(false);await vi.advanceTimersByTimeAsync(6000);expect(scans()).toBe(1)
    controller.resetLifecycle(true);expect(await controller.unlock()).toBe(true)
    await vi.advanceTimersByTimeAsync(0);expect(scans()).toBe(2)
    expect(completeForPrepared).not.toHaveBeenCalled()
  }finally{controller.dispose();vi.useRealTimers()}
})
