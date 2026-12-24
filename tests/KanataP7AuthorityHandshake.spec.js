import { beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive } from 'vue'

const { authority, fullHandshake } = vi.hoisted(() => ({ authority: vi.fn(), fullHandshake: vi.fn() }))
vi.mock('@capacitor/core', async importOriginal => {
  const actual = await importOriginal()
  return {
    ...actual,
    Capacitor: { ...actual.Capacitor, getPlatform: () => 'android', isNativePlatform: () => true,
      isPluginAvailable: name => name === 'KanataRuntimeCapability' },
    registerPlugin: (name, ...args) => name === 'KanataRuntimeCapability'
      ? { p7Authority: authority, handshake: fullHandshake }
      : actual.registerPlugin(name, ...args),
  }
})

import { resolveAndroidRecoveryBootRoute } from '../src/application/kanataP7RecoveryBoot.js'
import { createKanataP7SqliteChatStore } from '../src/application/kanataP7SqliteChatStore.js'

const identity = { status: 'p7-unavailable', platform: 'android', packageId: 'com.yubin.formyself.p7qa', isP7Qa: true }
const proof = nonce => ({ nonce, ok: true, bridgeHandshakeOk: true, platform: 'android',
  p7SyntheticIdentityActive: true, p7SqliteBridgeActivated: true })
const boot = fresh => resolveAndroidRecoveryBootRoute({ resolveIdentity: async () => identity, fresh })
function chat() {
  return createKanataP7SqliteChatStore({ auth: reactive({ isLocked: false, sessionRevision: 1 }),
    access: {}, completion: vi.fn(), resolveIdentity: async () => identity })
}

beforeEach(() => {
  authority.mockReset().mockImplementation(async ({ nonce }) => proof(nonce))
  fullHandshake.mockReset().mockImplementation(() => { throw new Error('full capability report must not run') })
})

describe('dedicated P7 authority observation', () => {
  it('uses the exact live proof for boot and protected chat, never the full capability report', async () => {
    const fresh = vi.fn(async () => false)
    expect(await boot(fresh)).toBe('p7-ready')
    await expect(chat().adapter.resolve()).resolves.toBeDefined()
    expect(fresh).not.toHaveBeenCalled()
    expect(authority).toHaveBeenCalledTimes(2)
    const [first, second] = authority.mock.calls.map(([arg]) => arg.nonce)
    expect(first).not.toBe(second)
    expect(fullHandshake).not.toHaveBeenCalled()
  })
  it.each([
    { nonce: 'not-the-request-nonce' },
    { p7SqliteBridgeActivated: false },
    { p7SyntheticIdentityActive: false },
    { bridgeHandshakeOk: false },
  ])('fails closed on %j and does not retry a negative proof', async patch => {
    authority.mockImplementation(async ({ nonce }) => ({ ...proof(nonce), ...patch }))
    const fresh = vi.fn(async () => false)
    expect(await boot(fresh)).toBe('blocked')
    await expect(chat().adapter.resolve()).rejects.toThrow('P7_SQLITE_AUTHORITY_UNAVAILABLE')
    expect(authority).toHaveBeenCalledTimes(2)
    expect(fullHandshake).not.toHaveBeenCalled()
  })
  it('does not fall back to legacy capability handshake when the dedicated route errors', async () => {
    const fresh = vi.fn(async () => true)
    authority.mockRejectedValue(new Error('native unavailable'))
    expect(await boot(fresh)).toBe('blocked')
    expect(fresh).not.toHaveBeenCalled()
    await expect(chat().adapter.resolve()).rejects.toThrow('native unavailable')
    expect(fullHandshake).not.toHaveBeenCalled()
  })
})
