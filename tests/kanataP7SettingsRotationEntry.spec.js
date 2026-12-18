import { mount, flushPromises } from '@vue/test-utils'
import { defineComponent, h, reactive } from 'vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import SettingsSecurity from '../src/components/settings/SettingsSecurity.vue'
import { projectSettingsModel, SETTINGS_SECTION_FIELDS } from '../src/application/settingsModels.js'
import { useSecuritySettings } from '../src/composables/settings/useSecuritySettings.js'

const mock = vi.hoisted(() => ({
  identity: vi.fn(),
  registered: vi.fn(),
  storage: vi.fn(),
  probe: vi.fn(),
  begin: vi.fn(),
  unlock: vi.fn(),
  biometric: vi.fn(),
  rotate: vi.fn(),
  protectedOperation: vi.fn(),
  participants: vi.fn(),
  alert: vi.fn(),
  toast: vi.fn(),
  auth: null,
}))

vi.mock('@capacitor/core', () => ({
  Capacitor: { isPluginAvailable: mock.registered },
  registerPlugin: name => name === 'KanataRuntimeCapability'
    ? { getSettingsStorageRoute: mock.storage }
    : { probe: mock.probe, begin: mock.begin },
}))
vi.mock('../src/platform/runtime/kanataEntryIdentity.js', () => ({
  KANATA_P7_QA_PACKAGE_ID: 'com.yubin.formyself.p7qa',
  resolveKanataChatEntryIdentity: mock.identity,
}))
vi.mock('../src/stores/auth', () => ({ useAuthStore: () => mock.auth }))
vi.mock('../src/stores/settings.js', () => ({ useSettingsStore: () => ({ requireAppUnlock: true }) }))
vi.mock('../src/stores/protectedAccess.js', () => ({
  useProtectedAccessStore: () => ({
    moduleIds: [],
    rotationParticipants: mock.participants,
    runOperation: mock.protectedOperation,
  }),
}))
vi.mock('../src/services/uiFeedback', () => ({ appAlert: mock.alert, appToast: mock.toast }))
vi.mock('../src/services/masterPasswordChange.js', () => ({ changeMasterPasswordTransaction: mock.rotate }))
vi.mock('../src/application/masterPasswordRotationCoordinator.js', () => ({
  getSharedMasterPasswordRotationCoordinator: () => ({ rotate: mock.rotate }),
}))

const product = { platform: 'android', packageId: 'com.yubin.formyself', status: 'legacy', isP7Qa: false }
const nativeConfigured = { value: false }
const ready = {
  protocol: 'kanata-p7-native-settings-rotation-v1',
  packageId: product.packageId,
  state: 'READY_FOR_NATIVE_CONFIRMATION',
}

function settings() {
  return mount(defineComponent({
    setup() {
      const model = reactive(projectSettingsModel([
        useSecuritySettings(),
        { isGeneralSection: () => true, autoLockLabel: '从不', autoLockPickerOpen: false },
      ], SETTINGS_SECTION_FIELDS.SettingsSecurity))
      return () => h(SettingsSecurity, { model })
    },
  }))
}

function click(wrapper, label) {
  return wrapper.findAll('button').find(button => button.text().includes(label)).trigger('click')
}

beforeEach(() => {
  vi.resetAllMocks()
  nativeConfigured.value = false
  mock.identity.mockResolvedValue(product)
  mock.registered.mockReturnValue(false)
  mock.storage.mockImplementation(async () => ({ packageId: product.packageId,
    state: nativeConfigured.value ? 'SQLITE_CONFIGURED' : 'LEGACY',
  }))
  mock.probe.mockResolvedValue(ready)
  mock.begin.mockResolvedValue({ state: 'CANCELLED' })
  mock.participants.mockResolvedValue([])
  mock.protectedOperation.mockResolvedValue(false)
  mock.auth = reactive({
    sessionRevision: 1, biometricCredentialReady: true, unlockWithPassword: mock.unlock,
    validatePasswordChange: async () => '', preparePasswordRotation: vi.fn(),
    authorizeBiometricPasswordChange: mock.biometric,
  })
})

describe('Settings Android password rotation entry', () => {
  it('opens the legacy form only when the current product build has no native rotation transport', async () => {
    const wrapper = settings()
    await click(wrapper, '传统密码验证修改')
    await flushPromises()
    expect(wrapper.find('input[placeholder="原主密码"]').exists()).toBe(true)
    expect(mock.probe).not.toHaveBeenCalled()
    expect(mock.begin).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('requests native-owned credentials without passing any password or starting legacy writes', async () => {
    mock.registered.mockReturnValue(true)
    nativeConfigured.value = true
    const wrapper = settings()
    await click(wrapper, '传统密码验证修改')
    await flushPromises()
    expect(mock.registered).toHaveBeenCalledWith('KanataP7SettingsRotation')
    expect(mock.probe).toHaveBeenCalledTimes(1)
    expect(mock.begin.mock.calls).toEqual([[]])
    expect(wrapper.find('input[type="password"]').exists()).toBe(false)
    expect(mock.unlock).not.toHaveBeenCalled()
    expect(mock.rotate).not.toHaveBeenCalled()
    expect(mock.toast).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('refuses a registered but malformed transport without falling back to biometric or legacy mutation', async () => {
    mock.registered.mockReturnValue(true)
    nativeConfigured.value = true
    mock.probe.mockResolvedValue({ ...ready, credentialRecoveryBound: true })
    const wrapper = settings()
    await click(wrapper, '指纹生物识别修改密码')
    await flushPromises()
    expect(mock.alert).toHaveBeenCalledTimes(1)
    expect(mock.biometric).not.toHaveBeenCalled()
    expect(mock.begin).not.toHaveBeenCalled()
    expect(wrapper.find('input[type="password"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('clears a legacy form and never forwards its inputs when native capability takes over', async () => {
    const wrapper = settings()
    await click(wrapper, '传统密码验证修改')
    await flushPromises()
    await wrapper.get('input[placeholder="原主密码"]').setValue('synthetic-input')
    mock.registered.mockReturnValue(true)
    nativeConfigured.value = true
    await click(wrapper, '保存')
    await flushPromises()
    expect(wrapper.find('input[type="password"]').exists()).toBe(false)
    expect(mock.unlock).not.toHaveBeenCalled()
    expect(mock.begin).not.toHaveBeenCalled()
    expect(mock.rotate).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('does not submit a form edited while legacy password validation is pending', async () => {
    let finishValidation
    mock.auth.validatePasswordChange = vi.fn(() => new Promise(resolve => { finishValidation = resolve }))
    mock.unlock.mockResolvedValue(true)
    const wrapper = settings()
    await click(wrapper, '传统密码验证修改')
    await flushPromises()
    await wrapper.get('input[placeholder="原主密码"]').setValue('original')
    await wrapper.get('input[placeholder="新主密码"]').setValue('proposed')
    await wrapper.get('input[placeholder="确认新主密码"]').setValue('proposed')
    await click(wrapper, '保存')
    await flushPromises()
    expect(mock.auth.validatePasswordChange).toHaveBeenCalledWith('original', 'proposed', 'proposed')
    await wrapper.get('input[placeholder="新主密码"]').setValue('changed')
    finishValidation('')
    await flushPromises()
    expect(mock.protectedOperation).not.toHaveBeenCalled()
    expect(mock.rotate).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('rechecks storage ownership after awaiting protected participants and before mutating', async () => {
    const wrapper = settings()
    await click(wrapper, '传统密码验证修改')
    await flushPromises()
    await wrapper.get('input[placeholder="原主密码"]').setValue('synthetic-input')
    mock.unlock.mockResolvedValue(true)
    mock.protectedOperation.mockImplementation(async (_modules, operation) => operation('synthetic-current', 1))
    let resolveParticipants
    mock.participants.mockReturnValue(new Promise(resolve => { resolveParticipants = resolve }))
    await click(wrapper, '保存')
    await flushPromises()
    expect(mock.participants).toHaveBeenCalledTimes(1)
    nativeConfigured.value = true
    mock.registered.mockReturnValue(true)
    resolveParticipants([])
    await flushPromises()
    expect(mock.rotate).not.toHaveBeenCalled()
    expect(mock.begin).not.toHaveBeenCalled()
    expect(wrapper.find('input[type="password"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('blocks a native-configured or unknown storage route before legacy forms without the native transport', async () => {
    nativeConfigured.value = true
    const wrapper = settings()
    await click(wrapper, '传统密码验证修改')
    await flushPromises()
    expect(mock.alert).toHaveBeenCalledTimes(1)
    expect(wrapper.find('input[type="password"]').exists()).toBe(false)
    mock.storage.mockResolvedValue({ packageId: product.packageId, state: 'UNKNOWN' })
    await click(wrapper, '指纹生物识别修改密码')
    await flushPromises()
    expect(mock.alert).toHaveBeenCalledTimes(2)
    expect(mock.biometric).not.toHaveBeenCalled()
    expect(mock.probe).not.toHaveBeenCalled()
    expect(mock.rotate).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('does not start a native operation if the session changed during the probe', async () => {
    mock.registered.mockReturnValue(true)
    nativeConfigured.value = true
    let finishProbe
    mock.probe.mockReturnValue(new Promise(resolve => { finishProbe = resolve }))
    const wrapper = settings()
    await click(wrapper, '传统密码验证修改')
    await flushPromises()
    expect(mock.probe).toHaveBeenCalledTimes(1)
    mock.auth.sessionRevision += 1
    finishProbe(ready)
    await flushPromises()
    expect(mock.begin).not.toHaveBeenCalled()
    expect(mock.rotate).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})
