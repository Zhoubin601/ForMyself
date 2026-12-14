// @ts-check
import { afterEach, describe, expect, it, vi } from 'vitest'

const { mockRegisterPlugin, mockPluginInstance } = vi.hoisted(() => {
  const instance = {
    status: vi.fn(),
    begin: vi.fn(),
    commit: vi.fn(),
    cancel: vi.fn(),
  }
  return {
    mockPluginInstance: instance,
    mockRegisterPlugin: vi.fn(() => instance),
  }
})

vi.mock('@capacitor/core', () => ({
  registerPlugin: mockRegisterPlugin,
  Capacitor: {
    getPlatform: () => 'web',
    isNativePlatform: () => false,
  },
}))

import { KANATA_P7_QA_PACKAGE_ID } from '../src/platform/runtime/kanataEntryIdentity.js'
import {
  KANATA_P7_FIRST_INSTALL_ABORTED_CODE,
  KANATA_P7_FIRST_INSTALL_FAILED_CODE,
  KANATA_P7_FIRST_INSTALL_INVALID_INPUT_CODE,
  KANATA_P7_FIRST_INSTALL_PLUGIN_NAME,
  KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE,
  KANATA_P7_FIRST_INSTALL_STALE_CODE,
  KANATA_P7_FIRST_INSTALL_UNAVAILABLE_CODE,
  KanataP7FirstInstall,
  createKanataP7FirstInstall,
} from '../src/application/kanataP7FirstInstall.js'

const initialRegisteredPlugins = mockRegisterPlugin.mock.calls.map(args => Reflect.get(args, 0))

const VALID_SALT_16B_BASE64 = 'AQIDBAUGBwgJCgsMDQ4PEA=='
const VALID_TOKEN_UUID = '123e4567-e89b-42d3-a456-426614174000'

function createExactP7Identity() {
  return {
    status: 'p7-unavailable',
    platform: 'android',
    packageId: KANATA_P7_QA_PACKAGE_ID,
    isP7Qa: true,
    reason: 'P7_QA_STORAGE_UNAVAILABLE',
  }
}

function createSampleKekBytes() {
  const bytes = new Uint8Array(32)
  for (let i = 0; i < 32; i++) {
    bytes[i] = i
  }
  return bytes
}

const SAMPLE_KEK_HEX = '000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f'

function createDeferred() {
  /** @type {(value?: any) => void} */
  let resolve
  /** @type {(reason?: any) => void} */
  let reject
  const promise = new Promise((res, rej) => {
    resolve = res
    reject = rej
  })
  return {
    promise,
    // @ts-ignore
    resolve,
    // @ts-ignore
    reject,
  }
}

describe('KanataP7FirstInstall', () => {
  afterEach(() => {
    vi.restoreAllMocks()
    mockPluginInstance.status.mockReset()
    mockPluginInstance.begin.mockReset()
    mockPluginInstance.commit.mockReset()
    mockPluginInstance.cancel.mockReset()
  })

  it('registers the Capacitor plugin as KanataP7FirstInstall', () => {
    expect(initialRegisteredPlugins).toContain(KANATA_P7_FIRST_INSTALL_PLUGIN_NAME)
    expect(KANATA_P7_FIRST_INSTALL_PLUGIN_NAME).toBe('KanataP7FirstInstall')
    expect(KanataP7FirstInstall).toBe(mockPluginInstance)
  })

  describe('eligible()', () => {
    it.each([
      {
        label: 'web legacy',
        identity: { status: 'legacy', platform: 'web', packageId: '', isP7Qa: false, reason: 'WEB_LEGACY_VERIFIED' },
      },
      {
        label: 'android legacy',
        identity: {
          status: 'legacy',
          platform: 'android',
          packageId: 'com.yubin.formyself',
          isP7Qa: false,
          reason: 'ANDROID_LEGACY_VERIFIED',
        },
      },
      {
        label: 'unavailable',
        identity: { status: 'unavailable', platform: 'android', packageId: '', isP7Qa: false, reason: 'APP_PACKAGE_UNVERIFIED' },
      },
      {
        label: 'wrong packageId even with p7-unavailable',
        identity: {
          status: 'p7-unavailable',
          platform: 'android',
          packageId: 'com.yubin.formyself',
          isP7Qa: true,
          reason: 'SPOOF',
        },
      },
    ])('returns false without calling plugin.status for $label identity', async ({ identity }) => {
      const status = vi.fn()
      const firstInstall = createKanataP7FirstInstall({
        plugin: { status },
        resolveEntryIdentity: async () => identity,
      })

      await expect(firstInstall.eligible()).resolves.toBe(false)
      expect(status).not.toHaveBeenCalled()
    })

    it('returns boolean eligibility when exact P7 Android identity and echoed nonce match', async () => {
      const status = vi.fn()
        .mockResolvedValueOnce({ nonce: 'nonce-1', eligible: true })
        .mockResolvedValueOnce({ nonce: 'nonce-2', eligible: false })
      let seq = 0
      const firstInstall = createKanataP7FirstInstall({
        plugin: { status },
        resolveEntryIdentity: async () => createExactP7Identity(),
        createNonce: () => `nonce-${++seq}`,
      })

      await expect(firstInstall.eligible()).resolves.toBe(true)
      await expect(firstInstall.eligible()).resolves.toBe(false)
      expect(status).toHaveBeenNthCalledWith(1, { nonce: 'nonce-1' })
      expect(status).toHaveBeenNthCalledWith(2, { nonce: 'nonce-2' })
    })

    it('normalizes status nonce mismatch, invalid payload, and native failures without logging', async () => {
      const logSpies = [
        vi.spyOn(console, 'log').mockImplementation(() => {}),
        vi.spyOn(console, 'warn').mockImplementation(() => {}),
        vi.spyOn(console, 'error').mockImplementation(() => {}),
        vi.spyOn(console, 'info').mockImplementation(() => {}),
        vi.spyOn(console, 'debug').mockImplementation(() => {}),
      ]

      const badNonceInstall = createKanataP7FirstInstall({
        plugin: { status: vi.fn().mockResolvedValue({ nonce: 'wrong-nonce', eligible: true }) },
        resolveEntryIdentity: async () => createExactP7Identity(),
        createNonce: () => 'expected-nonce',
      })
      await expect(badNonceInstall.eligible()).rejects.toMatchObject({
        code: KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE,
        reason: 'STATUS_NONCE_MISMATCH',
        message: KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE,
      })

      const badTypeInstall = createKanataP7FirstInstall({
        plugin: { status: vi.fn().mockResolvedValue({ nonce: 'expected-nonce', eligible: 'yes' }) },
        resolveEntryIdentity: async () => createExactP7Identity(),
        createNonce: () => 'expected-nonce',
      })
      await expect(badTypeInstall.eligible()).rejects.toMatchObject({
        code: KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE,
        reason: 'STATUS_ELIGIBLE_INVALID',
      })

      const nativeErrorInstall = createKanataP7FirstInstall({
        plugin: { status: vi.fn().mockRejectedValue(new Error('raw /data/user/0 secret failure')) },
        resolveEntryIdentity: async () => createExactP7Identity(),
        createNonce: () => 'expected-nonce',
      })
      await expect(nativeErrorInstall.eligible()).rejects.toMatchObject({
        code: KANATA_P7_FIRST_INSTALL_FAILED_CODE,
        reason: 'STATUS_FAILED',
        message: KANATA_P7_FIRST_INSTALL_FAILED_CODE,
      })

      for (const spy of logSpies) {
        expect(spy).not.toHaveBeenCalled()
      }
    })
  })

  describe('initialize()', () => {
    it('executes begin -> KDF -> hex commit, sends no password, and zeroes derived bytes', async () => {
      const kekBytes = createSampleKekBytes()
      const deriveKek = vi.fn().mockResolvedValue(kekBytes)
      const plugin = {
        begin: vi.fn().mockResolvedValue({
          nonce: 'nonce-begin',
          token: VALID_TOKEN_UUID,
          salt: VALID_SALT_16B_BASE64,
        }),
        commit: vi.fn().mockResolvedValue({ initialized: true }),
        cancel: vi.fn().mockResolvedValue({ cancelled: true }),
      }
      const assertCurrent = vi.fn()
      const firstInstall = createKanataP7FirstInstall({
        plugin,
        resolveEntryIdentity: async () => createExactP7Identity(),
        deriveKek,
        createNonce: () => 'nonce-begin',
      })

      const result = await firstInstall.initialize('correct-horse-battery-staple', assertCurrent)

      expect(result).toEqual({ initialized: true })
      expect(plugin.begin).toHaveBeenCalledWith({ nonce: 'nonce-begin' })
      expect(deriveKek).toHaveBeenCalledWith('correct-horse-battery-staple', VALID_SALT_16B_BASE64)
      expect(plugin.commit).toHaveBeenCalledWith({
        token: VALID_TOKEN_UUID,
        kek: SAMPLE_KEK_HEX,
      })
      expect(plugin.cancel).not.toHaveBeenCalled()
      expect(kekBytes.every((byte) => byte === 0)).toBe(true)
      expect(JSON.stringify(plugin.begin.mock.calls)).not.toContain('correct-horse-battery-staple')
      expect(JSON.stringify(plugin.commit.mock.calls)).not.toContain('correct-horse-battery-staple')
      expect(assertCurrent).toHaveBeenCalledTimes(5)
    })

    it('rejects invalid inputs and non-P7 identity before calling begin', async () => {
      const begin = vi.fn()
      const firstInstall = createKanataP7FirstInstall({
        plugin: { begin, commit: vi.fn(), cancel: vi.fn() },
        resolveEntryIdentity: async () => ({
          status: 'legacy',
          platform: 'android',
          packageId: 'com.yubin.formyself',
          isP7Qa: false,
          reason: 'ANDROID_LEGACY_VERIFIED',
        }),
      })

      await expect(firstInstall.initialize('', vi.fn())).rejects.toMatchObject({
        code: KANATA_P7_FIRST_INSTALL_INVALID_INPUT_CODE,
        reason: 'INVALID_PASSWORD',
      })
      // @ts-expect-error testing runtime guard
      await expect(firstInstall.initialize('secret', null)).rejects.toMatchObject({
        code: KANATA_P7_FIRST_INSTALL_INVALID_INPUT_CODE,
        reason: 'INVALID_ASSERT_CURRENT',
      })
      // @ts-expect-error testing runtime guard
      await expect(firstInstall.initialize('secret', vi.fn(), {})).rejects.toMatchObject({
        code: KANATA_P7_FIRST_INSTALL_INVALID_INPUT_CODE,
        reason: 'INVALID_ABORT_SIGNAL',
      })
      await expect(firstInstall.initialize('secret', vi.fn())).rejects.toMatchObject({
        code: KANATA_P7_FIRST_INSTALL_UNAVAILABLE_CODE,
        reason: 'P7_IDENTITY_REQUIRED',
      })
      expect(begin).not.toHaveBeenCalled()
    })

    it('validates begin nonce, UUID token, and canonical 16-byte Base64 salt', async () => {
      const deriveKek = vi.fn()

      const badNonce = createKanataP7FirstInstall({
        plugin: {
          begin: vi.fn().mockResolvedValue({ nonce: 'other', token: VALID_TOKEN_UUID, salt: VALID_SALT_16B_BASE64 }),
          commit: vi.fn(),
          cancel: vi.fn(),
        },
        resolveEntryIdentity: async () => createExactP7Identity(),
        deriveKek,
        createNonce: () => 'nonce-1',
      })
      await expect(badNonce.initialize('secret', vi.fn())).rejects.toMatchObject({
        code: KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE,
        reason: 'BEGIN_NONCE_MISMATCH',
      })

      const badToken = createKanataP7FirstInstall({
        plugin: {
          begin: vi.fn().mockResolvedValue({ nonce: 'nonce-1', token: 'not-a-uuid', salt: VALID_SALT_16B_BASE64 }),
          commit: vi.fn(),
          cancel: vi.fn(),
        },
        resolveEntryIdentity: async () => createExactP7Identity(),
        deriveKek,
        createNonce: () => 'nonce-1',
      })
      await expect(badToken.initialize('secret', vi.fn())).rejects.toMatchObject({
        code: KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE,
        reason: 'BEGIN_TOKEN_INVALID',
      })

      for (const badSalt of ['short==', 'AAAAAAAAAAAAAAAAAAAAAB==', 'AQIDBAUGBwgJCgsMDQ4PEQ_', 123]) {
        const cancel = vi.fn().mockResolvedValue({ cancelled: true })
        const badSaltInstall = createKanataP7FirstInstall({
          plugin: {
            begin: vi.fn().mockResolvedValue({ nonce: 'nonce-1', token: VALID_TOKEN_UUID, salt: badSalt }),
            commit: vi.fn(),
            cancel,
          },
          resolveEntryIdentity: async () => createExactP7Identity(),
          deriveKek,
          createNonce: () => 'nonce-1',
        })
        await expect(badSaltInstall.initialize('secret', vi.fn())).rejects.toMatchObject({
          code: KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE,
          reason: 'BEGIN_SALT_INVALID',
        })
        expect(cancel).toHaveBeenCalledWith({ token: VALID_TOKEN_UUID })
      }
      expect(deriveKek).not.toHaveBeenCalled()
    })

    it('zeroes derived bytes in finally when KDF output is invalid or commit fails', async () => {
      const shortBytes = new Uint8Array(16).fill(0xab)
      const cancelOnBadKek = vi.fn().mockResolvedValue({ cancelled: true })
      const badKekInstall = createKanataP7FirstInstall({
        plugin: {
          begin: vi.fn().mockResolvedValue({
            nonce: 'nonce-1',
            token: VALID_TOKEN_UUID,
            salt: VALID_SALT_16B_BASE64,
          }),
          commit: vi.fn(),
          cancel: cancelOnBadKek,
        },
        resolveEntryIdentity: async () => createExactP7Identity(),
        deriveKek: vi.fn().mockResolvedValue(shortBytes),
        createNonce: () => 'nonce-1',
      })
      await expect(badKekInstall.initialize('secret', vi.fn())).rejects.toMatchObject({
        code: KANATA_P7_FIRST_INSTALL_FAILED_CODE,
        reason: 'KDF_OUTPUT_INVALID',
      })
      expect(shortBytes.every((b) => b === 0)).toBe(true)
      expect(cancelOnBadKek).toHaveBeenCalledWith({ token: VALID_TOKEN_UUID })

      const validBytes = createSampleKekBytes()
      const commitFailInstall = createKanataP7FirstInstall({
        plugin: {
          begin: vi.fn().mockResolvedValue({
            nonce: 'nonce-1',
            token: VALID_TOKEN_UUID,
            salt: VALID_SALT_16B_BASE64,
          }),
          commit: vi.fn().mockRejectedValue(new Error('native sqlite key reject /secret/path')),
          cancel: vi.fn(),
        },
        resolveEntryIdentity: async () => createExactP7Identity(),
        deriveKek: vi.fn().mockResolvedValue(validBytes),
        createNonce: () => 'nonce-1',
      })
      await expect(commitFailInstall.initialize('secret', vi.fn())).rejects.toMatchObject({
        code: KANATA_P7_FIRST_INSTALL_FAILED_CODE,
        reason: 'COMMIT_FAILED',
        message: KANATA_P7_FIRST_INSTALL_FAILED_CODE,
      })
      expect(validBytes.every((b) => b === 0)).toBe(true)

      const badCommitRespBytes = createSampleKekBytes()
      const badCommitRespInstall = createKanataP7FirstInstall({
        plugin: {
          begin: vi.fn().mockResolvedValue({
            nonce: 'nonce-1',
            token: VALID_TOKEN_UUID,
            salt: VALID_SALT_16B_BASE64,
          }),
          commit: vi.fn().mockResolvedValue({ initialized: false }),
          cancel: vi.fn(),
        },
        resolveEntryIdentity: async () => createExactP7Identity(),
        deriveKek: vi.fn().mockResolvedValue(badCommitRespBytes),
        createNonce: () => 'nonce-1',
      })
      await expect(badCommitRespInstall.initialize('secret', vi.fn())).rejects.toMatchObject({
        code: KANATA_P7_FIRST_INSTALL_PROTOCOL_ERROR_CODE,
        reason: 'COMMIT_RESPONSE_INVALID',
      })
      expect(badCommitRespBytes.every((b) => b === 0)).toBe(true)
    })

    it.each([1, 2, 3, 4, 5])('enforces assertCurrent at checkpoint #%i and cleans up appropriately', async (failAtCall) => {
      let calls = 0
      const assertCurrent = () => {
        calls += 1
        if (calls === failAtCall) {
          throw new Error('stale attempt detail that should be normalized')
        }
      }
      const kekBytes = createSampleKekBytes()
      const plugin = {
        begin: vi.fn().mockResolvedValue({
          nonce: 'nonce-1',
          token: VALID_TOKEN_UUID,
          salt: VALID_SALT_16B_BASE64,
        }),
        commit: vi.fn().mockResolvedValue({ initialized: true }),
        cancel: vi.fn().mockResolvedValue({ cancelled: true }),
      }
      const deriveKek = vi.fn().mockResolvedValue(kekBytes)
      const firstInstall = createKanataP7FirstInstall({
        plugin,
        resolveEntryIdentity: async () => createExactP7Identity(),
        deriveKek,
        createNonce: () => 'nonce-1',
      })

      await expect(firstInstall.initialize('secret', assertCurrent)).rejects.toMatchObject({
        code: KANATA_P7_FIRST_INSTALL_STALE_CODE,
        reason: 'ASSERT_CURRENT_FAILED',
        message: KANATA_P7_FIRST_INSTALL_STALE_CODE,
      })

      if (failAtCall <= 2) {
        expect(plugin.begin).not.toHaveBeenCalled()
        expect(plugin.cancel).not.toHaveBeenCalled()
      } else if (failAtCall === 3) {
        expect(plugin.cancel).toHaveBeenCalledWith({ token: VALID_TOKEN_UUID })
        expect(deriveKek).not.toHaveBeenCalled()
      } else if (failAtCall === 4) {
        expect(plugin.cancel).toHaveBeenCalledWith({ token: VALID_TOKEN_UUID })
        expect(plugin.commit).not.toHaveBeenCalled()
        expect(kekBytes.every((b) => b === 0)).toBe(true)
      } else {
        expect(plugin.commit).toHaveBeenCalledTimes(1)
        expect(kekBytes.every((b) => b === 0)).toBe(true)
      }
    })

    it('aborts before begin when signal is already aborted', async () => {
      const controller = new AbortController()
      controller.abort()
      const begin = vi.fn()
      const firstInstall = createKanataP7FirstInstall({
        plugin: { begin, commit: vi.fn(), cancel: vi.fn() },
        resolveEntryIdentity: async () => createExactP7Identity(),
      })

      await expect(firstInstall.initialize('secret', vi.fn(), controller.signal)).rejects.toMatchObject({
        name: 'AbortError',
        code: KANATA_P7_FIRST_INSTALL_ABORTED_CODE,
        reason: 'ABORTED',
      })
      expect(begin).not.toHaveBeenCalled()
    })

    it('cancels token and aborts immediately if signal aborts during begin', async () => {
      const controller = new AbortController()
      const beginDeferred = createDeferred()
      const deriveKek = vi.fn()
      const plugin = {
        begin: vi.fn(() => beginDeferred.promise),
        commit: vi.fn(),
        cancel: vi.fn().mockRejectedValue(new Error('best-effort cancel failure')),
      }
      const firstInstall = createKanataP7FirstInstall({
        plugin,
        resolveEntryIdentity: async () => createExactP7Identity(),
        deriveKek,
        createNonce: () => 'nonce-1',
      })

      const initPromise = firstInstall.initialize('secret', vi.fn(), controller.signal)
      await vi.waitFor(() => expect(plugin.begin).toHaveBeenCalledTimes(1))
      controller.abort()
      beginDeferred.resolve({
        nonce: 'nonce-1',
        token: VALID_TOKEN_UUID,
        salt: VALID_SALT_16B_BASE64,
      })

      await expect(initPromise).rejects.toMatchObject({
        name: 'AbortError',
        code: KANATA_P7_FIRST_INSTALL_ABORTED_CODE,
        reason: 'ABORTED',
      })
      expect(plugin.cancel).toHaveBeenCalledWith({ token: VALID_TOKEN_UUID })
      expect(deriveKek).not.toHaveBeenCalled()
    })

    it('best-effort cancels immediately on AbortSignal while committing and cleans up listener and KEK', async () => {
      const controller = new AbortController()
      const removeListenerSpy = vi.spyOn(controller.signal, 'removeEventListener')
      const kekBytes = createSampleKekBytes()
      const commitDeferred = createDeferred()
      const plugin = {
        begin: vi.fn().mockResolvedValue({
          nonce: 'nonce-1',
          token: VALID_TOKEN_UUID,
          salt: VALID_SALT_16B_BASE64,
        }),
        commit: vi.fn(() => commitDeferred.promise),
        cancel: vi.fn().mockResolvedValue({ cancelled: true }),
      }
      const firstInstall = createKanataP7FirstInstall({
        plugin,
        resolveEntryIdentity: async () => createExactP7Identity(),
        deriveKek: vi.fn().mockResolvedValue(kekBytes),
        createNonce: () => 'nonce-1',
      })

      const initPromise = firstInstall.initialize('secret', vi.fn(), controller.signal)
      await vi.waitFor(() => expect(plugin.commit).toHaveBeenCalledTimes(1))

      expect(kekBytes.every((b) => b === 0)).toBe(true)
      controller.abort()
      expect(plugin.cancel).toHaveBeenCalledTimes(1)
      expect(plugin.cancel).toHaveBeenCalledWith({ token: VALID_TOKEN_UUID })

      await expect(initPromise).rejects.toMatchObject({
        name: 'AbortError',
        code: KANATA_P7_FIRST_INSTALL_ABORTED_CODE,
        reason: 'ABORTED',
      })
      expect(removeListenerSpy).toHaveBeenCalledTimes(1)

      commitDeferred.reject(new Error('late native commit reject after cancel'))
      await Promise.resolve()
    })

    it('zeroes late-resolved KDF bytes if signal aborts during deriveKek', async () => {
      const controller = new AbortController()
      const kekDeferred = createDeferred()
      const lateKekBytes = createSampleKekBytes()
      const plugin = {
        begin: vi.fn().mockResolvedValue({
          nonce: 'nonce-1',
          token: VALID_TOKEN_UUID,
          salt: VALID_SALT_16B_BASE64,
        }),
        commit: vi.fn(),
        cancel: vi.fn().mockResolvedValue({ cancelled: true }),
      }
      const firstInstall = createKanataP7FirstInstall({
        plugin,
        resolveEntryIdentity: async () => createExactP7Identity(),
        deriveKek: vi.fn(() => kekDeferred.promise),
        createNonce: () => 'nonce-1',
      })

      const initPromise = firstInstall.initialize('secret', vi.fn(), controller.signal)
      await vi.waitFor(() => expect(plugin.begin).toHaveBeenCalledTimes(1))
      await Promise.resolve()
      await Promise.resolve()

      controller.abort()
      await expect(initPromise).rejects.toMatchObject({
        name: 'AbortError',
        code: KANATA_P7_FIRST_INSTALL_ABORTED_CODE,
      })
      expect(plugin.cancel).toHaveBeenCalledWith({ token: VALID_TOKEN_UUID })
      expect(plugin.commit).not.toHaveBeenCalled()

      kekDeferred.resolve(lateKekBytes)
      await Promise.resolve()
      await Promise.resolve()
      expect(lateKekBytes.every((b) => b === 0)).toBe(true)
    })
  })
})
