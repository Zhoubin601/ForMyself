import { webcrypto } from 'node:crypto'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises, mount } from '@vue/test-utils'
import { nextTick } from 'vue'

const mocks = vi.hoisted(() => ({
  preferences: new Map(),
  get: vi.fn(),
  set: vi.fn(),
  prompt: vi.fn(),
  choose: vi.fn(),
  alert: vi.fn(),
  toast: vi.fn(),
  resolveFeedbackDialog: vi.fn(),
  secureGet: vi.fn(),
  getPlatform: vi.fn(),
  isNativePlatform: vi.fn(),
  isPluginAvailable: vi.fn(),
  registerPlugin: vi.fn(),
  storageRoute: vi.fn(),
  migrationStorageRoute: vi.fn(),
  restorePreviewProbe: vi.fn(),
  verifyRestoreReadOnly: vi.fn(),
  checkRestorePicker: vi.fn(),
  getAppInfo: vi.fn(),
  kanataModuleImport: vi.fn(),
  useKanataStore: vi.fn(),
  legacyLoad: vi.fn(),
  legacyRelease: vi.fn(),
  legacyReencrypt: vi.fn(),
  legacyFlush: vi.fn(),
  legacySuspendPersistence: vi.fn(),
  legacyPreparePasswordRotation: vi.fn(),
  legacyVerifyPasswordRotationTarget: vi.fn(),
  legacyCommitPasswordRotation: vi.fn(),
  legacyRollbackPasswordRotation: vi.fn(),
  legacyViewImport: vi.fn(),
  legacyViewSetup: vi.fn(),
}))

vi.mock('@capacitor/core', () => ({
  Capacitor: {
    getPlatform: (...args) => mocks.getPlatform(...args),
    isNativePlatform: (...args) => mocks.isNativePlatform(...args),
    isPluginAvailable: (...args) => mocks.isPluginAvailable(...args),
  },
  registerPlugin: (name, ...args) => name === 'KanataP7RestorePreview'
    ? { probe: mocks.restorePreviewProbe, verifyReadOnly: mocks.verifyRestoreReadOnly, checkSystemPicker: mocks.checkRestorePicker }
    : name === 'KanataRuntimeCapability' ? { getChatStorageRoute: mocks.storageRoute, getSettingsStorageRoute: mocks.migrationStorageRoute } : mocks.registerPlugin(name, ...args),
}))

vi.mock('@capacitor/app', () => ({
  App: {
    getInfo: (...args) => mocks.getAppInfo(...args),
  },
}))

vi.mock('@capgo/capacitor-native-biometric', () => ({
  NativeBiometric: {
    isAvailable: async () => ({ isAvailable: false, strongBiometryIsAvailable: false }),
  },
}))

vi.mock('../src/platform/storage/preferences.js', () => ({
  preferenceStorage: {
    get: args => mocks.get(args),
    set: args => mocks.set(args),
    remove: async ({ key }) => { mocks.preferences.delete(key) },
    flush: async () => {},
  },
}))

vi.mock('../src/services/uiFeedback.js', () => ({
  appPrompt: (...args) => mocks.prompt(...args),
  appChoose: (...args) => mocks.choose(...args),
  appAlert: (...args) => mocks.alert(...args),
  appToast: (...args) => mocks.toast(...args),
  resolveFeedbackDialog: (...args) => mocks.resolveFeedbackDialog(...args),
}))

vi.mock('../src/platform/security/secureCredentials.js', () => ({
  secureCredentials: {
    getMasterPassword: (...args) => mocks.secureGet(...args),
    hasMasterPassword: async () => false,
    storeMasterPassword: vi.fn(),
  },
}))

vi.mock('../src/features/chat/kanataStore.js', () => {
  mocks.kanataModuleImport()
  return {
    useKanataStore: (...args) => mocks.useKanataStore(...args),
  }
})

vi.mock('../src/features/chat/KanataLegacyView.vue', async () => {
  const { defineComponent, h } = await import('vue')
  mocks.legacyViewImport()
  return {
    default: defineComponent({
      name: 'KanataLegacyViewStub',
      props: { isVisible: { type: Boolean, default: true } },
      setup() {
        mocks.legacyViewSetup()
        return () => h('div', { 'data-test': 'kanata-legacy-view-stub' }, 'legacy')
      },
    }),
  }
})

import { useAuthStore } from '../src/stores/auth.js'
import { restoreState } from '../src/platform/storage/restoreState.js'
import { createProtectedAccessStore, useProtectedAccessStore } from '../src/stores/protectedAccess.js'
import { usePasswordVaultStore } from '../src/stores/passwordVault.js'
import { createDefaultProtectedModules, protectedModules } from '../src/application/protectedModules.js'
import {
  KANATA_ENTRY_IDENTITY_UNAVAILABLE_CODE,
  KANATA_P7_RUNTIME_UNAVAILABLE_CODE,
  createKanataP7ProtectedChatAdapter,
  confirmLegacyChatStorage,
} from '../src/application/kanataP7ProtectedChatRuntime.js'
import { KANATA_P7_QA_PACKAGE_ID } from '../src/platform/runtime/kanataEntryIdentity.js'
import KanataView from '../src/features/chat/KanataView.vue'

function buildLegacyStoreStub() {
  const store = {
    isDataLoaded: false,
    loadError: '',
    saveError: '',
    load: password => mocks.legacyLoad(store, password),
    release: () => mocks.legacyRelease(store),
    reencrypt: password => mocks.legacyReencrypt(store, password),
    flush: () => mocks.legacyFlush(store),
    suspendPersistence: () => mocks.legacySuspendPersistence(store),
    preparePasswordRotation: ctx => mocks.legacyPreparePasswordRotation(ctx),
    verifyPasswordRotationTarget: ctx => mocks.legacyVerifyPasswordRotationTarget(ctx),
    commitPasswordRotation: ctx => mocks.legacyCommitPasswordRotation(ctx),
    rollbackPasswordRotation: ctx => mocks.legacyRollbackPasswordRotation(ctx),
  }
  return store
}

function assertNoLegacyKanataCalls() {
  expect(mocks.kanataModuleImport).not.toHaveBeenCalled()
  expect(mocks.useKanataStore).not.toHaveBeenCalled()
  expect(mocks.legacyLoad).not.toHaveBeenCalled()
  expect(mocks.legacyRelease).not.toHaveBeenCalled()
  expect(mocks.legacyReencrypt).not.toHaveBeenCalled()
  expect(mocks.legacyFlush).not.toHaveBeenCalled()
  expect(mocks.legacySuspendPersistence).not.toHaveBeenCalled()
  expect(mocks.legacyPreparePasswordRotation).not.toHaveBeenCalled()
  expect(mocks.legacyVerifyPasswordRotationTarget).not.toHaveBeenCalled()
  expect(mocks.legacyCommitPasswordRotation).not.toHaveBeenCalled()
  expect(mocks.legacyRollbackPasswordRotation).not.toHaveBeenCalled()
}

describe('Kanata P7 pre-mount protected module routing', () => {
  let auth
  let access
  let legacyStore

  beforeEach(async () => {
    vi.stubGlobal('crypto', webcrypto)
    mocks.preferences.clear()
    mocks.get.mockReset().mockImplementation(async ({ key }) => ({ value: mocks.preferences.get(key) ?? null }))
    mocks.set.mockReset().mockImplementation(async ({ key, value }) => { mocks.preferences.set(key, value) })
    mocks.prompt.mockReset().mockResolvedValue('Synthetic-QA-2026')
    mocks.choose.mockReset().mockResolvedValue('password')
    mocks.alert.mockReset()
    mocks.toast.mockReset()
    mocks.resolveFeedbackDialog.mockReset()
    mocks.secureGet.mockReset()
    mocks.getPlatform.mockReset().mockReturnValue('web')
    mocks.isNativePlatform.mockReset().mockReturnValue(false)
    mocks.isPluginAvailable.mockReset().mockReturnValue(false)
    mocks.registerPlugin.mockReset().mockReturnValue({})
    mocks.storageRoute.mockReset().mockResolvedValue({ packageId: 'com.yubin.formyself', state: 'LEGACY' })
    mocks.migrationStorageRoute.mockReset().mockImplementation(() => mocks.storageRoute())
    mocks.getAppInfo.mockReset().mockResolvedValue({ id: 'com.yubin.formyself' })

    legacyStore = buildLegacyStoreStub()
    mocks.useKanataStore.mockReset().mockImplementation(() => legacyStore)
    mocks.legacyLoad.mockReset().mockImplementation(async target => {
      target.isDataLoaded = true
      target.loadError = ''
      return true
    })
    mocks.legacyRelease.mockReset().mockImplementation(async target => {
      target.isDataLoaded = false
    })
    mocks.legacyReencrypt.mockReset().mockResolvedValue(undefined)
    mocks.legacyFlush.mockReset().mockResolvedValue(undefined)
    mocks.legacySuspendPersistence.mockReset()
    mocks.legacyPreparePasswordRotation.mockReset().mockResolvedValue({})
    mocks.legacyVerifyPasswordRotationTarget.mockReset().mockResolvedValue(undefined)
    mocks.legacyCommitPasswordRotation.mockReset().mockResolvedValue({})
    mocks.legacyRollbackPasswordRotation.mockReset().mockResolvedValue(undefined)
    mocks.legacyViewImport.mockReset()
    mocks.legacyViewSetup.mockReset()

    setActivePinia(createPinia())
    auth = useAuthStore()
    await auth.setMasterPassword('Synthetic-QA-2026')
    access = useProtectedAccessStore()
  })

  it('does not try a second identity when the first Android lookup is unavailable', async () => {
    mocks.getPlatform.mockReturnValue('android')
    mocks.isNativePlatform.mockReturnValue(true)
    mocks.getAppInfo.mockReset()
      .mockRejectedValueOnce(new Error('synthetic identity unavailable'))
      .mockResolvedValue({ id: 'com.yubin.formyself' })

    await expect(access.getRuntimeStore('chat')).rejects.toMatchObject({
      code: KANATA_ENTRY_IDENTITY_UNAVAILABLE_CODE,
    })
    expect(mocks.getAppInfo).toHaveBeenCalledTimes(1)
    assertNoLegacyKanataCalls()
  })

  it('exact P7 Android (com.yubin.formyself.p7qa) fails closed pre-mount without importing or calling legacy Kanata store or members, and allows retry/error UI', async () => {
    mocks.getPlatform.mockReturnValue('android')
    mocks.isNativePlatform.mockReturnValue(true)
    mocks.getAppInfo.mockResolvedValue({ id: KANATA_P7_QA_PACKAGE_ID })

    await expect(protectedModules.resolve('chat')).rejects.toMatchObject({
      message: KANATA_P7_RUNTIME_UNAVAILABLE_CODE,
      code: KANATA_P7_RUNTIME_UNAVAILABLE_CODE,
    })

    expect(await access.ensureModule('chat')).toBe(false)
    expect(access.status.chat).toBe('error')
    expect(access.status.chat).not.toBe('ready')
    expect(mocks.alert).toHaveBeenCalledTimes(1)

    // Retry invokes resolution again instead of caching a broken or synthetic ready state.
    expect(await access.ensureModule('chat')).toBe(false)
    expect(access.status.chat).toBe('error')
    expect(mocks.alert).toHaveBeenCalledTimes(2)

    await expect(access.reencryptors()).rejects.toMatchObject({ code: KANATA_P7_RUNTIME_UNAVAILABLE_CODE })
    await expect(access.rotationParticipants()).rejects.toMatchObject({ code: KANATA_P7_RUNTIME_UNAVAILABLE_CODE })
    await expect(access.getRuntimeStore('chat')).rejects.toMatchObject({ code: KANATA_P7_RUNTIME_UNAVAILABLE_CODE })

    auth.expireSession({ lockApp: false })
    await nextTick()
    expect(access.status.chat).toBe('idle')
    assertNoLegacyKanataCalls()
  })

  it('unknown, rejected, and malformed Android identities fail closed pre-mount without importing or calling legacy Kanata store or flush', async () => {
    mocks.getPlatform.mockReturnValue('android')
    mocks.isNativePlatform.mockReturnValue(true)

    const cases = [
      () => mocks.getAppInfo.mockRejectedValueOnce(new Error('APP_INFO_IPC_FAIL')),
      () => mocks.getAppInfo.mockResolvedValueOnce({ id: '' }),
      () => mocks.getAppInfo.mockResolvedValueOnce({ id: 'invalid_single_segment' }),
      () => mocks.getAppInfo.mockResolvedValueOnce(null),
      () => {
        mocks.isNativePlatform.mockReturnValueOnce(false)
      },
    ]

    for (const setupCase of cases) {
      setupCase()
      await expect(protectedModules.resolve('chat')).rejects.toMatchObject({
        message: KANATA_ENTRY_IDENTITY_UNAVAILABLE_CODE,
        code: KANATA_ENTRY_IDENTITY_UNAVAILABLE_CODE,
      })
    }

    mocks.getAppInfo.mockRejectedValue(new Error('APP_INFO_IPC_FAIL'))
    expect(await access.ensureModule('chat')).toBe(false)
    expect(access.status.chat).toBe('error')
    expect(mocks.alert).toHaveBeenCalledTimes(1)
    assertNoLegacyKanataCalls()
  })

  it('password vault protected route remains unchanged under P7 and unknown Android identities', async () => {
    mocks.getPlatform.mockReturnValue('android')
    mocks.isNativePlatform.mockReturnValue(true)
    mocks.getAppInfo.mockResolvedValue({ id: KANATA_P7_QA_PACKAGE_ID })

    expect(await access.ensureModule('passwords')).toBe(true)
    expect(access.status.passwords).toBe('ready')
    expect(access.status.chat).toBe('idle')

    const vault = usePasswordVaultStore()
    vault.addRecord({ appName: 'Synthetic', account: 'qa', password: 'fake' })
    await vault.flush()
    expect(vault.records).toHaveLength(1)
    assertNoLegacyKanataCalls()

    mocks.getAppInfo.mockRejectedValue(new Error('UNKNOWN_ANDROID'))
    expect(await access.ensureModule('passwords')).toBe(true)
    expect(await access.ensureModule('chat')).toBe(false)
    expect(access.status.passwords).toBe('ready')
    expect(access.status.chat).toBe('error')
    assertNoLegacyKanataCalls()
  })

  it('confirmed Web, ordinary Android, and M2 QA Android identities keep exact legacy store and load behavior', async () => {
    const legacyIdentities = [
      { label: 'web', platform: 'web', native: false, id: '' },
      { label: 'android-ordinary', platform: 'android', native: true, id: 'com.yubin.formyself' },
      { label: 'android-m2qa', platform: 'android', native: true, id: 'com.yubin.formyself.m2qa' },
    ]

    for (const entry of legacyIdentities) {
      setActivePinia(createPinia())
      auth = useAuthStore()
      await auth.setMasterPassword('Synthetic-QA-2026')
      access = useProtectedAccessStore()
      legacyStore = buildLegacyStoreStub()
      mocks.useKanataStore.mockClear()
      mocks.legacyLoad.mockClear()
      mocks.legacyRelease.mockClear()

      mocks.getPlatform.mockReturnValue(entry.platform)
      mocks.isNativePlatform.mockReturnValue(entry.native)
      mocks.getAppInfo.mockResolvedValue({ id: entry.id })

      expect(await access.ensureModule('chat')).toBe(true)
      expect(access.status.chat).toBe('ready')
      expect(mocks.useKanataStore).toHaveBeenCalledTimes(1)
      expect(mocks.legacyLoad).toHaveBeenCalledTimes(1)
      expect(mocks.legacyLoad).toHaveBeenCalledWith(legacyStore, 'Synthetic-QA-2026')

      const participants = await access.rotationParticipants()
      expect(participants.map(p => p.id)).toContain('chat')

      auth.expireSession({ lockApp: false })
      await nextTick()
      await vi.waitFor(() => expect(mocks.legacyRelease).toHaveBeenCalledTimes(1))
    }
  })

  it('refuses ordinary legacy route on native SQLite, pending/unknown state, malformed or failed observation', async () => {
    mocks.getPlatform.mockReturnValue('android')
    mocks.isNativePlatform.mockReturnValue(true)
    mocks.getAppInfo.mockResolvedValue({ id: 'com.yubin.formyself' })
    for (const route of [
      { packageId: 'com.yubin.formyself', state: 'SQLITE_CONFIGURED' },
      { packageId: 'com.yubin.formyself', state: 'UNKNOWN' },
      { packageId: 'com.yubin.formyself.m2qa', state: 'LEGACY' },
      { packageId: 'com.yubin.formyself', state: 'LEGACY', authority: true },
      null,
    ]) {
      mocks.storageRoute.mockResolvedValue(route)
      await expect(protectedModules.resolve('chat')).rejects.toMatchObject({ code: KANATA_ENTRY_IDENTITY_UNAVAILABLE_CODE })
      await expect(protectedModules.allowsLegacyMigration()).resolves.toBe(false)
      const wrapper = mount(KanataView)
      await flushPromises()
      expect(wrapper.find('[data-test="kanata-entry-unverified"]').exists()).toBe(true)
      expect(wrapper.find('[data-test="kanata-legacy-view-stub"]').exists()).toBe(false)
      wrapper.unmount()
    }
    mocks.storageRoute.mockRejectedValue(new Error('bridge unavailable'))
    await expect(protectedModules.resolve('chat')).rejects.toMatchObject({ code: KANATA_ENTRY_IDENTITY_UNAVAILABLE_CODE })
    assertNoLegacyKanataCalls()
    expect(mocks.legacyViewSetup).not.toHaveBeenCalled()
  })

  it('retains legacy recovery participants while refusing credential cleanup during a legacy-only restore', async () => {
    mocks.getPlatform.mockReturnValue('android')
    mocks.isNativePlatform.mockReturnValue(true)
    mocks.getAppInfo.mockResolvedValue({ id: 'com.yubin.formyself' })
    mocks.storageRoute.mockResolvedValue({ packageId: 'com.yubin.formyself', state: 'LEGACY' })
    mocks.migrationStorageRoute.mockResolvedValue({ packageId: 'com.yubin.formyself', state: 'UNKNOWN' })
    const resolved = await protectedModules.resolve('chat')
    await resolved.load('Synthetic-QA-2026')
    expect(mocks.legacyLoad).toHaveBeenCalledTimes(1)
    await expect(protectedModules.allowsLegacyMigration()).resolves.toBe(false)
  })

  it('a legacy-only cold recovery loads both participants once without a cleanup probe or second password request', async () => {
    mocks.getPlatform.mockReturnValue('android')
    mocks.isNativePlatform.mockReturnValue(true)
    mocks.getAppInfo.mockResolvedValue({ id: 'com.yubin.formyself' })
    mocks.storageRoute.mockResolvedValue({ packageId: 'com.yubin.formyself', state: 'LEGACY' })
    mocks.migrationStorageRoute.mockResolvedValue({ packageId: 'com.yubin.formyself', state: 'UNKNOWN' })
    const finalize = vi.spyOn(auth, 'finalizeLegacyMigration')
    auth.isLegacyPasswordPending = true
    auth.expireSession({ lockApp: false })
    restoreState.blocked = true
    try {
      expect(await access.prepareRecovery()).toBe(true)
      expect(access.status).toEqual({ passwords: 'ready', chat: 'ready' })
      expect(mocks.prompt).toHaveBeenCalledTimes(1)
      expect(mocks.legacyLoad).toHaveBeenCalledTimes(1)
      expect(mocks.storageRoute).toHaveBeenCalledTimes(2)
      expect(mocks.migrationStorageRoute).not.toHaveBeenCalled()
      expect(finalize).not.toHaveBeenCalled()
    } finally {
      restoreState.blocked = false
      auth.isLegacyPasswordPending = false
      finalize.mockRestore()
    }
  })

  it('bounds a stalled native observation and refuses rather than trying an old storage route', async () => {
    vi.useFakeTimers()
    try {
      const reply = confirmLegacyChatStorage({ status: 'legacy', platform: 'android',
        packageId: 'com.yubin.formyself', isP7Qa: false }, () => new Promise(() => {}))
      await vi.advanceTimersByTimeAsync(2500)
      await expect(reply).resolves.toBe(false)
    } finally { vi.useRealTimers() }
  })

  it('a previously resolved legacy loader refuses the password after native storage becomes unknown', async () => {
    mocks.getPlatform.mockReturnValue('android')
    mocks.isNativePlatform.mockReturnValue(true)
    mocks.getAppInfo.mockResolvedValue({ id: 'com.yubin.formyself' })
    const resolved = await protectedModules.resolve('chat')
    expect(mocks.useKanataStore).toHaveBeenCalledTimes(1)
    mocks.storageRoute.mockResolvedValue({ packageId: 'com.yubin.formyself', state: 'UNKNOWN' })
    await expect(resolved.load('Synthetic-QA-2026')).rejects.toMatchObject({ code: KANATA_ENTRY_IDENTITY_UNAVAILABLE_CODE })
    expect(mocks.legacyLoad).not.toHaveBeenCalled()
    await expect(protectedModules.allowsLegacyMigration()).resolves.toBe(false)
  })

  it('calls pre-mount load before view mount on legacy and keeps existing view guard intact on P7/unknown', async () => {
    const timeline = []
    mocks.getPlatform.mockReturnValue('android')
    mocks.isNativePlatform.mockReturnValue(true)
    mocks.getAppInfo.mockResolvedValue({ id: 'com.yubin.formyself' })
    mocks.legacyLoad.mockImplementation(async target => {
      timeline.push('store:load')
      target.isDataLoaded = true
      target.loadError = ''
      return true
    })
    mocks.legacyViewSetup.mockImplementation(() => {
      timeline.push('view:legacy-mounted')
    })

    // App shell gate: view only mounts after protectedAccess.status.chat === 'ready'.
    expect(await access.ensureModule('chat')).toBe(true)
    expect(access.status.chat).toBe('ready')
    expect(timeline).toEqual(['store:load'])

    const legacyWrapper = mount(KanataView, { props: { isVisible: true } })
    await flushPromises()
    expect(legacyWrapper.find('[data-test="kanata-legacy-view-stub"]').exists()).toBe(true)
    expect(timeline).toEqual(['store:load', 'view:legacy-mounted'])
    legacyWrapper.unmount()

    // On P7: pre-mount fails closed so view is never mounted by gate; if mounted directly, view guard still blocks legacy view.
    setActivePinia(createPinia())
    auth = useAuthStore()
    await auth.setMasterPassword('Synthetic-QA-2026')
    access = useProtectedAccessStore()
    mocks.legacyLoad.mockClear()
    mocks.useKanataStore.mockClear()
    mocks.legacyViewImport.mockClear()
    mocks.legacyViewSetup.mockClear()
    mocks.getAppInfo.mockResolvedValue({ id: KANATA_P7_QA_PACKAGE_ID })

    expect(await access.ensureModule('chat')).toBe(false)
    expect(access.status.chat).toBe('error')
    expect(mocks.useKanataStore).not.toHaveBeenCalled()
    expect(mocks.legacyLoad).not.toHaveBeenCalled()

    const p7Wrapper = mount(KanataView, { props: { isVisible: true } })
    await flushPromises()
    expect(p7Wrapper.find('[data-test="kanata-p7-unavailable"]').exists()).toBe(true)
    expect(mocks.legacyViewImport).not.toHaveBeenCalled()
    expect(mocks.legacyViewSetup).not.toHaveBeenCalled()
    p7Wrapper.unmount()

    // On unknown Android: existing view guard also stays intact.
    mocks.getAppInfo.mockRejectedValue(new Error('APP_INFO_FAILED'))
    const unknownWrapper = mount(KanataView, { props: { isVisible: true } })
    await flushPromises()
    expect(unknownWrapper.find('[data-test="kanata-entry-unverified"]').exists()).toBe(true)
    expect(mocks.legacyViewImport).not.toHaveBeenCalled()
    expect(mocks.legacyViewSetup).not.toHaveBeenCalled()
    unknownWrapper.unmount()
  })

  it('opt-in DI P7 adapter verifies exact P7 identity and real supplied runtime without dispatching by package alone or shadowing legacy', async () => {
    expect(() => createKanataP7ProtectedChatAdapter({})).toThrow('INVALID_P7_PROTECTED_RUNTIME')
    expect(() => createKanataP7ProtectedChatAdapter({ packageId: 'com.yubin.formyself', resolve: async () => ({}), load: async () => true })).toThrow('INVALID_P7_PROTECTED_RUNTIME')

    const p7Load = vi.fn(async (store, password) => {
      store.isDataLoaded = true
      store.loadedWith = password
      return true
    })
    const p7Release = vi.fn(async () => {
      p7Store.isDataLoaded = false
    })
    const p7Store = {
      isDataLoaded: false,
      loadError: '',
      saveError: '',
      loadedWith: '',
      release: p7Release,
      reencrypt: vi.fn(async () => {}),
      suspendPersistence: vi.fn(),
      flush: vi.fn(async () => {}),
    }
    const p7Resolve = vi.fn(async () => p7Store)
    const p7Adapter = createKanataP7ProtectedChatAdapter({ resolve: p7Resolve, load: p7Load })

    const loadLegacyChatStore = vi.fn(async () => legacyStore)
    let injectedIdentity = {
      status: 'p7-unavailable',
      platform: 'android',
      packageId: KANATA_P7_QA_PACKAGE_ID,
      isP7Qa: true,
      reason: 'P7_QA_STORAGE_UNAVAILABLE',
    }

    // 1) Without opt-in adapter, exact P7 package alone NEVER dispatches to any P7 runtime.
    const noAdapterRegistry = createDefaultProtectedModules({
      resolveEntryIdentity: async () => injectedIdentity,
      loadLegacyChatStore,
    })
    await expect(noAdapterRegistry.resolve('chat')).rejects.toMatchObject({ code: KANATA_P7_RUNTIME_UNAVAILABLE_CODE })
    expect(loadLegacyChatStore).not.toHaveBeenCalled()

    // 2) With opt-in adapter: exact P7 routes to P7, never calls legacy.
    const optedInRegistry = createDefaultProtectedModules({
      resolveEntryIdentity: async () => injectedIdentity,
      loadLegacyChatStore,
      p7ChatRuntime: p7Adapter,
    })
    const useInjectedAccess = createProtectedAccessStore(optedInRegistry, 'injectedProtectedAccess')
    const injectedAccess = useInjectedAccess()
    expect(await injectedAccess.ensureModule('chat')).toBe(true)
    expect(injectedAccess.status.chat).toBe('ready')
    expect(p7Resolve).toHaveBeenCalledTimes(1)
    expect(p7Load).toHaveBeenCalledWith(p7Store, 'Synthetic-QA-2026')
    expect(loadLegacyChatStore).not.toHaveBeenCalled()

    // 3) Opt-in adapter NEVER shadows confirmed Web or M2 legacy workflows.
    p7Resolve.mockClear()
    p7Load.mockClear()
    injectedIdentity = {
      status: 'legacy',
      platform: 'android',
      packageId: 'com.yubin.formyself.m2qa',
      isP7Qa: false,
      reason: 'ANDROID_LEGACY_VERIFIED',
    }
    const resolvedM2 = await optedInRegistry.resolve('chat')
    await resolvedM2.load('Synthetic-QA-2026')
    expect(loadLegacyChatStore).toHaveBeenCalledTimes(1)
    expect(mocks.legacyLoad).toHaveBeenCalledTimes(1)
    expect(p7Resolve).not.toHaveBeenCalled()
    expect(p7Load).not.toHaveBeenCalled()

    // 4) Opt-in adapter fails closed on malformed or unavailable identities.
    loadLegacyChatStore.mockClear()
    for (const badIdentity of [
      { status: 'unavailable', platform: 'android', packageId: '', isP7Qa: false, reason: 'APP_INFO_FAILED' },
      { status: 'legacy', platform: 'android', packageId: KANATA_P7_QA_PACKAGE_ID, isP7Qa: false, reason: 'SPOOFED' },
      { status: 'p7-unavailable', platform: 'android', packageId: 'com.yubin.formyself', isP7Qa: true, reason: 'WRONG_PKG' },
      { status: 'p7-unavailable', platform: 'web', packageId: KANATA_P7_QA_PACKAGE_ID, isP7Qa: true, reason: 'WRONG_PLATFORM' },
      null,
    ]) {
      injectedIdentity = badIdentity
      await expect(optedInRegistry.resolve('chat')).rejects.toMatchObject({ code: KANATA_ENTRY_IDENTITY_UNAVAILABLE_CODE })
    }
    expect(p7Resolve).not.toHaveBeenCalled()
    expect(loadLegacyChatStore).not.toHaveBeenCalled()

    // 5) Rejects incomplete supplied P7 runtime stores at resolution time.
    injectedIdentity = {
      status: 'p7-unavailable',
      platform: 'android',
      packageId: KANATA_P7_QA_PACKAGE_ID,
      isP7Qa: true,
      reason: 'P7_QA_STORAGE_UNAVAILABLE',
    }
    const incompleteStoreRegistry = createDefaultProtectedModules({
      resolveEntryIdentity: async () => injectedIdentity,
      loadLegacyChatStore,
      p7ChatRuntime: createKanataP7ProtectedChatAdapter({
        resolve: async () => ({ release: () => {} }),
        load: async () => true,
      }),
    })
    await expect(incompleteStoreRegistry.resolve('chat')).rejects.toMatchObject({ code: 'INVALID_P7_PROTECTED_RUNTIME' })
    expect(loadLegacyChatStore).not.toHaveBeenCalled()
  })
})

it('does not mount legacy background activity for an exact P7 package', async () => {
  mocks.getPlatform.mockReturnValue('android')
  mocks.isNativePlatform.mockReturnValue(true)
  mocks.getAppInfo.mockResolvedValue({ id: KANATA_P7_QA_PACKAGE_ID })
  const { createKanataActivityLifecycle } = await import('../src/application/kanataActivityLifecycle.js')
  const onError = vi.fn()
  const lifecycle = createKanataActivityLifecycle({
    auth: { sessionRevision: 1, isLocked: false },
    access: { status: { chat: 'ready' } },
    settings: {},
    visible: () => true,
    onError,
  })
  await lifecycle.initialize()
  lifecycle.dispose()
  assertNoLegacyKanataCalls()
  expect(onError).not.toHaveBeenCalled()
})

it('allows old password migration cleanup only after verified legacy identity', async () => {
  const legacy = { status: 'legacy', platform: 'web', packageId: '', isP7Qa: false }
  const p7 = { status: 'p7-unavailable', platform: 'android', packageId: KANATA_P7_QA_PACKAGE_ID, isP7Qa: true }
  for (const [identity, allowed] of [[legacy, true], [p7, false], [null, false]]) {
    const registry = createDefaultProtectedModules({ resolveEntryIdentity: async () => identity })
    await expect(registry.allowsLegacyMigration()).resolves.toBe(allowed)
  }
})

vi.mock('../src/components/SettingsLegacyView.vue', () => ({
  default: { template: '<div data-test="legacy-settings-mounted" />' },
}))
it.each([
  ['android', true, KANATA_P7_QA_PACKAGE_ID, false],
  ['android', true, '', false],
  ['android', true, 'com.yubin.formyself', true],
  ['web', false, '', true],
])('gates old settings setup by verified identity (%s, %s, %s)', async (platform, native, packageId, expected) => {
  mocks.getPlatform.mockReturnValue(platform)
  mocks.isNativePlatform.mockReturnValue(native)
  mocks.getAppInfo.mockResolvedValue({ id: packageId })
  const { default: SettingsView } = await import('../src/components/SettingsView.vue')
  const wrapper = mount(SettingsView)
  try {
    await vi.dynamicImportSettled()
    await flushPromises()
    await nextTick()
    expect(wrapper.find('[data-test="legacy-settings-mounted"]').exists()).toBe(expected)
    const isolated = platform === 'android' && native && packageId === KANATA_P7_QA_PACKAGE_ID
    expect(wrapper.find('[data-test="settings-storage-boundary"]').exists()).toBe(!expected && !isolated)
    expect(wrapper.find('[data-test="p7-settings-restore-preview"]').exists()).toBe(isolated)
  } finally {
    wrapper.unmount()
  }
})

it('exact isolated settings request native status with no parameters and expose no file or restore action', async () => {
  mocks.getPlatform.mockReturnValue('android')
  mocks.isNativePlatform.mockReturnValue(true)
  mocks.getAppInfo.mockResolvedValue({ id: KANATA_P7_QA_PACKAGE_ID })
  mocks.isPluginAvailable.mockImplementation(name => name === 'KanataP7RestorePreview')
  mocks.restorePreviewProbe.mockReset()
    .mockResolvedValueOnce({ state: 'NATIVE_REAUTHENTICATION_REQUIRED', canCommit: false })
    .mockResolvedValueOnce({ state: 'NATIVE_REAUTHENTICATION_REQUIRED', canCommit: false })
    .mockResolvedValueOnce({ state: 'NATIVE_REAUTHENTICATION_REQUIRED', canCommit: true })
  mocks.verifyRestoreReadOnly.mockReset().mockResolvedValue({ state: 'VERIFIED_READ_ONLY', canCommit: false })
  mocks.checkRestorePicker.mockReset()
    .mockResolvedValueOnce({ state: 'PICKER_CANCELLED_READ_ONLY', canCommit: false })
    .mockResolvedValueOnce({ state: 'PICKER_SELECTION_DISCARDED', canCommit: false })
  const { default: SettingsView } = await import('../src/components/SettingsView.vue')
  const wrapper = mount(SettingsView)
  try {
    await flushPromises()
    const check = wrapper.get('[data-test="p7-check-restore-readiness"]')
    expect(mocks.restorePreviewProbe).not.toHaveBeenCalled()
    await check.trigger('click')
    await flushPromises()
    expect(mocks.restorePreviewProbe.mock.calls).toEqual([[]])
    expect(wrapper.get('[role="status"]').attributes('data-test-result')).toBe('reauth')
    expect(wrapper.find('input[type="file"]').exists()).toBe(false)
    expect(wrapper.find('[data-test="legacy-settings-mounted"]').exists()).toBe(false)
    const verify = wrapper.get('[data-test="p7-verify-restore-identity"]')
    expect(mocks.verifyRestoreReadOnly).not.toHaveBeenCalled()
    await verify.trigger('click')
    await flushPromises()
    expect(mocks.verifyRestoreReadOnly.mock.calls).toEqual([[]])
    expect(wrapper.get('[role="status"]').attributes('data-test-result')).toBe('verified')
    expect(mocks.checkRestorePicker).not.toHaveBeenCalled()
    await wrapper.get('[data-test="p7-check-system-picker"]').trigger('click')
    await flushPromises()
    expect(mocks.checkRestorePicker.mock.calls).toEqual([[]])
    expect(wrapper.get('[role="status"]').attributes('data-test-result')).toBe('picker-cancelled')
    expect(wrapper.findAll('button')).toHaveLength(1)
    await check.trigger('click')
    await flushPromises()
    await wrapper.get('[data-test="p7-verify-restore-identity"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-test="p7-check-system-picker"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="status"]').attributes('data-test-result')).toBe('picker-discarded')
    expect(wrapper.find('input[type="file"]').exists()).toBe(false)
    await check.trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="status"]').attributes('data-test-result')).toBe('unavailable')
  } finally {
    wrapper.unmount()
    mocks.restorePreviewProbe.mockReset()
    mocks.verifyRestoreReadOnly.mockReset()
    mocks.checkRestorePicker.mockReset()
    mocks.isPluginAvailable.mockReset().mockReturnValue(false)
  }
})
