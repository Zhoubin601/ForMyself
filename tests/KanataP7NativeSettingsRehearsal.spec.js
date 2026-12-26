import { mount, flushPromises } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import NativeView from '../src/features/chat/KanataP7NativeChatRehearsalView.vue'
import SettingsView from '../src/components/SettingsView.vue'
import { createKanataP7NativeActiveSettings } from '../src/application/kanataP7NativeActiveSettings.js'

const mocked = vi.hoisted(() => ({
  chat: { probe: vi.fn(), adopt: vi.fn(), execute: vi.fn(), revoke: vi.fn(), restoreRecovery: vi.fn(),rotationCeremony:vi.fn() },
  portable: { probe: vi.fn(), createBackup: vi.fn(), prepareRestore: vi.fn(), importCard:vi.fn(), cancelCardImport:vi.fn() },
  app: { addListener: vi.fn(), getState: vi.fn() },
}))
vi.mock('@capacitor/core', () => ({
  Capacitor: { isPluginAvailable: name => name === 'KanataP7NativePortableSettings' },
  registerPlugin: name => name === 'KanataP7NativeChat' ? mocked.chat : mocked.portable,
}))
vi.mock('@capacitor/app', () => ({ App: mocked.app }))

function deferred() {
  let resolve
  const promise = new Promise(done => { resolve = done })
  return { promise, resolve }
}
const button = name => `[data-test=p7-native-${name}]`
const event = active => window.dispatchEvent(new CustomEvent('kanata-p7-native-chat-lifecycle', { detail: active }))

beforeEach(() => {
  vi.resetAllMocks()
  mocked.chat.probe.mockResolvedValue({ state: 'REHEARSAL_READY' })
  mocked.chat.revoke.mockResolvedValue({})
  mocked.chat.adopt.mockResolvedValue({ state: 'READY', lease: 'native-only', revision: 1 })
  mocked.portable.probe.mockResolvedValue({ state: 'IMPORT_AVAILABLE' })
  mocked.portable.cancelCardImport.mockResolvedValue({})
  mocked.app.addListener.mockResolvedValue({ remove: vi.fn(async () => {}) })
  mocked.app.getState.mockResolvedValue({ isActive: true })
})

describe('native Settings rehearsal view', () => {
  it('never sends a password or repeats a backup across the picker lifecycle', async () => {
    const pending = deferred()
    mocked.portable.createBackup.mockReturnValue(pending.promise)
    const view = mount(NativeView)
    try {
      await flushPromises()
      expect(view.find('input[type=password]').exists()).toBe(false)
      await view.get(button('backup-export')).trigger('click')
      await flushPromises()
      expect(mocked.portable.createBackup).toHaveBeenCalledExactlyOnceWith({})
      event(false); event(true)
      await flushPromises()
      expect(mocked.portable.createBackup).toHaveBeenCalledTimes(1)
      expect(mocked.chat.adopt).not.toHaveBeenCalled()
      pending.resolve({ state: 'VERIFIED' })
      await flushPromises()
      expect(view.get(button('backup-status')).text()).toContain('读回验证成功')
      expect(mocked.portable.createBackup).toHaveBeenCalledTimes(1)
    } finally { view.unmount() }
  })
  it.each(['REHEARSAL_READY','REHEARSAL_FRESH_READY','REHEARSAL_FRESH_RESTORED_READY','REHEARSAL_FRESH_ROTATED_READY','REHEARSAL_REPEAT_RESTORED_READY'])('route %s: one zero-argument card import, locks during picker and never retries after uncertain reply',async(state)=>{
    const pending=deferred()
    mocked.chat.probe.mockResolvedValue({state})
    mocked.portable.importCard.mockReturnValue(pending.promise)
    const view=mount(NativeView)
    try{
      await flushPromises()
      await view.get(button('card-import')).trigger('click')
      await flushPromises()
      expect(mocked.portable.importCard).toHaveBeenCalledExactlyOnceWith({})
      expect(view.find('input[type=password]').exists()).toBe(false)
      event(false);event(true);await flushPromises()
      expect(mocked.chat.adopt).not.toHaveBeenCalled()
      expect(mocked.portable.importCard).toHaveBeenCalledTimes(1)
      pending.resolve({state:'UNKNOWN'})
      await flushPromises()
      expect(view.get(button('card-import-status')).text()).toContain('未确认')
      expect(mocked.portable.importCard).toHaveBeenCalledTimes(1)
    }finally{view.unmount()}
  })
  it.each(['BLOCKED','REHEARSAL_RESTORE_PREPARED','REHEARSAL_ROTATION_DECIDED'])('route %s cannot expose card import',async(state)=>{
    mocked.chat.probe.mockResolvedValue({state})
    const view=mount(NativeView)
    try{
      await flushPromises()
      expect(view.find(button('card-import')).exists()).toBe(false)
      expect(mocked.portable.importCard).not.toHaveBeenCalled()
    }finally{view.unmount()}
  })
  it('does not start a native picker if the view is disposed while chat revoke is pending',async()=>{
    const pending=deferred()
    mocked.chat.probe.mockResolvedValue({state:'REHEARSAL_FRESH_READY'})
    const view=mount(NativeView)
    await flushPromises()
    mocked.chat.revoke.mockReturnValueOnce(pending.promise)
    await view.get(button('card-import')).trigger('click')
    await flushPromises()
    view.unmount()
    pending.resolve({});await flushPromises()
    expect(mocked.portable.importCard).not.toHaveBeenCalled()
    expect(mocked.portable.cancelCardImport).toHaveBeenCalledExactlyOnceWith({})
  })
  it('handles prepared and decided restore through fresh native requests, not Web direction', async () => {
    let state = 'REHEARSAL_READY'
    mocked.chat.probe.mockImplementation(async () => ({ state }))
    mocked.portable.prepareRestore.mockImplementation(async () => { state = 'REHEARSAL_RESTORE_PREPARED'; return { state: 'PREPARED' } })
    mocked.chat.restoreRecovery.mockImplementationOnce(async () => { state = 'REHEARSAL_RESTORE_DECIDED'; return { state: 'DECISION' } })
      .mockImplementationOnce(async () => { state = 'REHEARSAL_READY'; return { state: 'FINALIZED' } })
    const view = mount(NativeView)
    try {
      await flushPromises()
      await view.get(button('backup-import')).trigger('click')
      await flushPromises()
      expect(mocked.portable.prepareRestore).toHaveBeenCalledExactlyOnceWith({})
      expect(view.get(button('backup-status')).text()).toContain('尚未切换当前库')
      await view.get(button('restore-recover')).trigger('click')
      await flushPromises()
      expect(mocked.chat.restoreRecovery).toHaveBeenCalledExactlyOnceWith({})
      await view.get(button('restore-recover')).trigger('click')
      await flushPromises()
      expect(mocked.chat.restoreRecovery.mock.calls).toEqual([[{}], [{}]])
      expect(view.find(button('chat-unlock')).exists()).toBe(true)
    } finally { view.unmount() }
  })
  it('clears actual visible messages on rapid native pause/resume and withholds a late send', async () => {
    const pending = deferred()
    mocked.chat.execute.mockImplementation(async ({ command }) => {
      switch (command.type) {
        case 'listWorlds': return { state: 'OK', data: { entries: [{ id: 'w', title: 'world' }] } }
        case 'listConversations': return { state: 'OK', data: { worldId: 'w', entries: [{ id: 'c', title: 'chat' }] } }
        case 'inspectConversationKind': return { state: 'OK', data: { worldId: 'w', conversationId: 'c', kind: 'private' } }
        case 'inspectDeferredReply': return {state:'OK',data:{worldId:command.worldId,conversationId:command.conversationId,status:'none',sourceId:'',checkAt:0}}
        case 'readConversation': return { state: 'OK', data: { worldId: 'w', conversationId: 'c', messages: [{ id: 'm', role: 'user', text: 'fixture' }] } }
        case 'sendMessage': return pending.promise
        default: throw Error('bad command')
      }
    })
    const view = mount(NativeView)
    try {
      await flushPromises()
      await view.get(button('chat-unlock')).trigger('click')
      await flushPromises()
      await view.get(button('world')).trigger('click')
      await flushPromises()
      await view.get(button('conversation')).trigger('click')
      await flushPromises()
      expect(view.get(button('messages')).text()).toContain('fixture')
      await view.get(button('draft')).setValue('second')
      await view.get(button('save')).trigger('click')
      await flushPromises()
      event(false); event(true)
      await flushPromises()
      expect(view.find(button('messages')).exists()).toBe(false)
      expect(view.find(button('chat-unlock')).exists()).toBe(true)
      expect(view.text()).toContain('上次保存结果未确认')
      pending.resolve({ state: 'OK', data: { worldId: 'w', conversationId: 'c', messageId: 'late' } })
      await flushPromises()
      expect(view.find(button('messages')).exists()).toBe(false)
      expect(mocked.chat.execute.mock.calls.filter(([arg]) => arg.command.type === 'sendMessage')).toHaveLength(1)
      expect(mocked.chat.adopt).toHaveBeenCalledTimes(1)
    } finally { view.unmount() }
  })
})

describe('existing product Settings uses native active-store operations',()=>{
  it('locks chat before export, no duplicate across picker pause, and exact verified receipt',async()=>{
    const pending=deferred(),retire=vi.fn(async()=>{})
    mocked.portable.createBackup.mockReturnValue(pending.promise)
    const controls=createKanataP7NativeActiveSettings({bridge:mocked.chat,portable:mocked.portable,retireChat:retire})
    const view=mount(SettingsView,{props:{nativeControls:controls}})
    try{
      controls.setForeground(true);await flushPromises()
      expect(view.find('[data-test=p7-active-native-settings]').exists()).toBe(true)
      expect(view.find('input[type=password]').exists()).toBe(false)
      await view.get(button('backup-export')).trigger('click');await flushPromises()
      expect(retire).toHaveBeenCalledTimes(2)
      expect(mocked.portable.createBackup).toHaveBeenCalledExactlyOnceWith({})
      controls.setForeground(false);controls.setForeground(true);await flushPromises()
      expect(mocked.portable.createBackup).toHaveBeenCalledTimes(1)
      pending.resolve({state:'VERIFIED'});await flushPromises()
      expect(view.text()).toContain('备份已导出，读回验证成功')
      expect(mocked.chat.adopt).not.toHaveBeenCalled()
    }finally{controls.dispose();view.unmount()}
  })
  it('prepared restore only offers native recovery, probes after completion and never retries direction',async()=>{
    mocked.chat.probe.mockResolvedValue({state:'REHEARSAL_RESTORE_PREPARED'})
    mocked.chat.restoreRecovery.mockImplementation(async()=>{mocked.chat.probe.mockResolvedValue({state:'REHEARSAL_FRESH_RESTORED_READY'});return {state:'VERIFIED'}})
    const controls=createKanataP7NativeActiveSettings({bridge:mocked.chat,portable:mocked.portable,retireChat:async()=>{}})
    const view=mount(SettingsView,{props:{nativeControls:controls}})
    try{
      controls.setForeground(true);await flushPromises()
      expect(view.find(button('backup-export')).exists()).toBe(false)
      expect(view.find(button('rotation')).exists()).toBe(false)
      await view.get(button('restore-recover')).trigger('click');await flushPromises()
      expect(mocked.chat.restoreRecovery).toHaveBeenCalledExactlyOnceWith({})
      expect(view.find(button('restore-recover')).exists()).toBe(false)
      expect(view.find(button('rotation')).exists()).toBe(true)
    }finally{controls.dispose();view.unmount()}
  })
})

it('app-owned product keeps portable commands unavailable until the native approved profile and active store agree',async()=>{
  mocked.chat.probe.mockResolvedValue({state:'PRODUCT_READY'})
  mocked.portable.probe.mockResolvedValue({state:'PRODUCTION_PROFILE_UNAPPROVED'})
  const controls=createKanataP7NativeActiveSettings({bridge:mocked.chat,portable:mocked.portable,retireChat:async()=>{}})
  try{
    controls.setForeground(true);await flushPromises()
    expect(mocked.portable.probe).toHaveBeenCalledWith({})
    expect(controls.state.phase).toBe('PRODUCT_READY')
    expect(controls.can('rotate')).toBe(true)
    expect(controls.can('export')).toBe(false)
    expect(controls.can('import')).toBe(false)
    expect(await controls.run('export')).toBe(false)
    expect(await controls.run('import')).toBe(false)
    expect(mocked.portable.createBackup).not.toHaveBeenCalled()
    expect(mocked.portable.prepareRestore).not.toHaveBeenCalled()
  }finally{controls.dispose()}
})

it('app-owned prepared restore permits only native recovery, never renderer selection or resend',async()=>{
  mocked.chat.probe.mockResolvedValue({state:'PRODUCT_RESTORE_PREPARED'})
  mocked.chat.restoreRecovery.mockImplementation(async()=>{
    mocked.chat.probe.mockResolvedValue({state:'PRODUCT_READY'});return {state:'RESTORE_COMPLETED'}
  })
  mocked.portable.probe.mockResolvedValue({state:'PRODUCTION_PROFILE_UNAPPROVED'})
  const controls=createKanataP7NativeActiveSettings({bridge:mocked.chat,portable:mocked.portable,retireChat:async()=>{}})
  try{
    controls.setForeground(true);await flushPromises()
    expect(controls.can('restore')).toBe(true)
    expect(controls.can('rotate')).toBe(false)
    expect(controls.can('export')).toBe(false)
    expect(await controls.run('restore')).toBe(true);await flushPromises()
    expect(mocked.chat.restoreRecovery).toHaveBeenCalledExactlyOnceWith({})
    expect(controls.state.notice).toContain('恢复完成')
    expect(controls.can('restore')).toBe(false)
  }finally{controls.dispose()}
})
