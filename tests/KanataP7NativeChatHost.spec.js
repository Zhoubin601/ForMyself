import { reactive } from 'vue'
import { describe, expect, it, vi } from 'vitest'
import { bindKanataP7NativeChatHost, observeKanataP7NativeChatActivity } from '../src/application/kanataP7NativeChatHost.js'

const read = { type: 'readConversation', worldId: 'world', conversationId: 'conversation' }
const send = { ...read, type: 'sendMessage', text: 'synthetic' }
const receipt = (revision = 1) => ({ state: 'READY', lease: 'native-' + revision, revision })
const fixture = () => {
  const auth = reactive({ isLocked: true, sessionRevision: 1 })
  const recovery = reactive({ blocked: false, busy: false })
  const transport = { adopt: vi.fn(async () => receipt()), execute: vi.fn() }
  const host = bindKanataP7NativeChatHost({ transport, auth, recovery })
  return { auth, recovery, transport, host }
}

describe('unregistered native chat renderer host', () => {
  it('requires active foreground and unlocked, unblocked Auth before adopting', async () => {
    const { auth, recovery, host, transport } = fixture()
    try {
      auth.isLocked = false
      expect(await host.adopt('chat')).toBe(false)
      host.setForeground(true)
      recovery.busy = true
      expect(await host.adopt('chat')).toBe(false)
      recovery.busy = false
      recovery.blocked = true
      expect(await host.adopt('chat')).toBe(false)
      recovery.blocked = false
      auth.isLocked = true
      expect(await host.adopt('chat')).toBe(false)
      expect(transport.adopt).not.toHaveBeenCalled()
      auth.isLocked = false
      expect(await host.adopt('chat')).toBe(true)
      host.setForeground(false)
      host.setForeground(true)
      await expect(host.execute('chat', read)).rejects.toThrow('P7_NATIVE_CHAT_UNAVAILABLE')
      expect(transport.execute).not.toHaveBeenCalled()
      expect(transport.adopt).toHaveBeenCalledTimes(1)
    } finally { host.dispose() }
  })

  it('retires the previous receipt on unlocked Auth revision change without retrying a send', async () => {
    const { auth, host, transport } = fixture()
    try {
      auth.isLocked = false
      host.setForeground(true)
      expect(await host.adopt('chat')).toBe(true)
      let reply
      transport.execute.mockReturnValueOnce(new Promise(resolve => { reply = resolve }))
      const pending = host.execute('chat', send)
      const observed = expect(pending).rejects.toThrow('P7_NATIVE_CHAT_SEND_UNCONFIRMED')
      auth.sessionRevision++
      reply({ state: 'OK', data: { worldId: 'world', conversationId: 'conversation', messageId: 'one' } })
      await observed
      await expect(host.execute('chat', read)).rejects.toThrow('P7_NATIVE_CHAT_UNAVAILABLE')
      expect(transport.execute).toHaveBeenCalledTimes(1)
      expect(transport.adopt).toHaveBeenCalledTimes(1)
      transport.adopt.mockResolvedValueOnce(receipt(2))
      expect(await host.adopt('chat')).toBe(true)
    } finally { host.dispose() }
    host.setForeground(true)
    expect(await host.adopt('chat')).toBe(false)
  })

  it('discards an adoption spanning recovery without invalidating the new receipt', async () => {
    const { auth, recovery, host, transport } = fixture()
    try {
      auth.isLocked = false
      host.setForeground(true)
      let settleOld
      transport.adopt.mockReturnValueOnce(new Promise(resolve => { settleOld = resolve }))
      const stale = host.adopt('chat')
      await Promise.resolve()
      expect(transport.adopt).toHaveBeenCalledOnce()

      recovery.busy = true
      recovery.blocked = true
      recovery.busy = false
      expect(await host.adopt('chat')).toBe(false)
      await expect(host.execute('chat', read)).rejects.toThrow('P7_NATIVE_CHAT_UNAVAILABLE')

      recovery.blocked = false
      await expect(host.execute('chat', read)).rejects.toThrow('P7_NATIVE_CHAT_UNAVAILABLE')
      expect(transport.execute).not.toHaveBeenCalled()
      transport.adopt.mockResolvedValueOnce(receipt(2))
      expect(await host.adopt('chat')).toBe(true)

      settleOld(receipt(1))
      expect(await stale).toBe(false)
      const data = { worldId: 'world', conversationId: 'conversation', messages: [] }
      transport.execute.mockResolvedValueOnce({ state: 'OK', data })
      await expect(host.execute('chat', read)).resolves.toEqual(data)
      expect(transport.adopt).toHaveBeenCalledTimes(2)
      expect(transport.execute).toHaveBeenCalledExactlyOnceWith({ session: receipt(2), command: read })
    } finally { host.dispose() }
  })
})

describe('native app-state observation for the chat host', () => {
  it('ignores a stale foreground snapshot after a newer background event', async () => {
    const host = { setForeground: vi.fn() }
    const handle = { remove: vi.fn(async () => {}) }
    let notify, initial
    const app = {
      addListener: vi.fn(async (_event, callback) => { notify = callback; return handle }),
      getState: vi.fn(() => new Promise(resolve => { initial = resolve })),
    }
    const stop = observeKanataP7NativeChatActivity(host, app)
    try {
      await vi.waitFor(() => expect(app.getState).toHaveBeenCalledOnce())
      notify({ isActive: false })
      initial({ isActive: true })
      await Promise.resolve()
      expect(host.setForeground.mock.calls).toEqual([[false], [false]])
      notify({ isActive: true })
      expect(host.setForeground).toHaveBeenLastCalledWith(true)
    } finally { stop() }
    expect(handle.remove).toHaveBeenCalledOnce()
    notify({ isActive: true })
    expect(host.setForeground).toHaveBeenLastCalledWith(false)
  })

  it('removes a listener whose registration settles after disposal', async () => {
    const host = { setForeground: vi.fn() }
    const handle = { remove: vi.fn(async () => {}) }
    let finish, notify
    const app = {
      addListener: vi.fn((_event, callback) => {
        notify = callback
        return new Promise(resolve => { finish = resolve })
      }),
      getState: vi.fn(),
    }
    const stop = observeKanataP7NativeChatActivity(host, app)
    stop()
    finish(handle)
    await vi.waitFor(() => expect(handle.remove).toHaveBeenCalledOnce())
    notify({ isActive: true })
    expect(host.setForeground.mock.calls).toEqual([[false], [false]])
    expect(app.getState).not.toHaveBeenCalled()
  })
})
