import { mount, flushPromises } from '@vue/test-utils'
import { nextTick, reactive, ref, computed } from 'vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createRestoreCoordinator } from '../src/application/restoreCoordinator.js'
import { moduleRegistry } from '../src/application/moduleRegistry.js'

let controller

vi.mock('../src/composables/useAppController.js', () => ({
  useAppController: () => controller
}))

vi.mock('../src/features/chat/ChatView.vue', () => ({ default: {
  name: 'ChatView', props: ['isVisible'], data: () => ({ draft: 'initial' }),
  template: '<section data-test="chat" :data-visible="isVisible"><input v-model="draft" /></section>'
} }))
import App from '../src/App.vue'

describe('解锁反馈', () => {
  beforeEach(() => {
    controller = {
      appWrapperRef: ref(null),
      authStore: reactive({
        isLocked: true,
        hasMasterPassword: true,
        canUnlockWithBiometric: false
      }),
      chatUnreadCount: ref(0),
      chatUnreadLabel: ref(''),
      dismissBiometricSetup: vi.fn(),
      drawerItems: [],
      enableBiometricUnlock: vi.fn(),
      handleAppScroll: vi.fn(),
      hasEnteredApp: ref(false),
      isEnablingBiometric: ref(false),
      isUnlocking: ref(true),
      moduleSettingsViews: new Set(),
      protectedDataStatus: ref('idle'),
      protectedModule: computed(() => ['passwords', 'chat'].includes(controller.settingsStore.currentView) ? controller.settingsStore.currentView : null),
      protectedAccess: reactive({ status: { passwords: 'idle', chat: 'idle' }, recoveryRequired: false }),
      pwdInput: ref(''),
      setMasterPassword: vi.fn(),
      settingsStore: reactive({
        customBg: '',
        currentView: 'home',
        isDrawerOpen: false,
        viewTitle: '首页总览'
      }),
      showBiometricSetup: ref(false),
      showPassword: ref(false),
      unlockApp: vi.fn(),
      unlockWithBiometric: vi.fn()
    }
  })

  const mountApp = () => mount(App, {
    global: {
      stubs: {
        AppFeedbackHost: true,
        HomeView: {
          props: ['showBiometricSetup'],
          template: '<section data-test="home"><p v-if="showBiometricSetup" data-test="biometric-setup">启用指纹快捷解锁</p></section>'
        }
      }
    }
  })

  it('侧栏分组保留当前页、动态待办和聊天角标，遮罩关闭后仍可导航', async () => {
    controller.authStore.isLocked = false
    controller.hasEnteredApp.value = true
    controller.drawerItems = computed(() => moduleRegistry.menu({ warmHomeEnabled: controller.settingsStore.warmHomeEnabled }))
    controller.pendingTodoCount = ref(3)
    controller.chatUnreadCount.value = 2
    controller.chatUnreadLabel.value = '2'
    controller.settingsStore.switchView = vi.fn()
    const wrapper = mountApp()
    try {
      const open = () => wrapper.get('[aria-label="打开导航菜单"]').trigger('click')
      await open()
      const drawer = document.querySelector('.drawer.open')
      expect([...drawer.querySelectorAll('h4')].map(el => el.textContent)).toEqual(['生活面板', '时间与工具', '安全与系统'])
      expect(drawer.querySelector('[aria-current="page"]').textContent).toContain('首页总览')
      expect(drawer.querySelector('.drawer-todo-badge').textContent).toBe('3')
      expect(drawer.querySelector('.drawer-unread-badge').textContent).toBe('2')
      controller.pendingTodoCount.value = null
      controller.settingsStore.warmHomeEnabled = false
      await nextTick()
      expect(drawer.querySelector('.drawer-todo-badge')).toBeNull()
      expect(drawer.textContent).not.toContain('温馨小家')
      document.querySelector('.drawer-overlay').click()
      await nextTick()
      expect(controller.settingsStore.isDrawerOpen).toBe(false)
      await open()
      drawer.querySelector('.drawer-menu section:last-child li:last-child button').click()
      expect(controller.settingsStore.switchView).toHaveBeenCalledWith('settings')
      drawer.querySelector('.drawer-close').click()
      await nextTick()
      expect(document.querySelector('.drawer.open')).toBeNull()
    } finally { wrapper.unmount() }
  })

  it('取消只关闭本次同步失败提示，之后的失败仍可单独重试', async () => {
    controller.authStore.isLocked = false
    controller.hasEnteredApp.value = true
    const state = reactive({ blocked: false, busy: false, message: '', syncError: '' })
    const apply = vi.fn()
    const journal = { prepare: vi.fn(), commit: vi.fn(), clear: vi.fn() }
    const synchronize = vi.fn().mockRejectedValue(new Error('permission'))
    const runtime = createRestoreCoordinator({
      state, journal, prepare: vi.fn(), capture: () => ({}), validate: value => value, apply, synchronize
    })
    controller.restoreState = state
    controller.retryRestoreSync = vi.fn(runtime.retrySynchronization)
    const wrapper = mountApp()
    await runtime.restore({ id: 'first' }, 'synthetic')
    await nextTick()
    const notice = () => wrapper.get('.restore-sync-notice')
    expect(notice().text()).toContain('同步失败')
    const cancel = notice().get('.text-link')
    expect(cancel.text()).toBe('取消本次同步')
    await cancel.trigger('click')
    expect(state.syncError).toBe('')
    expect(wrapper.find('.restore-sync-notice').exists()).toBe(false)
    expect(wrapper.get('[data-test="home"]').isVisible()).toBe(true)
    expect(controller.retryRestoreSync).not.toHaveBeenCalled()
    expect(synchronize).toHaveBeenCalledTimes(1)
    expect(apply).toHaveBeenCalledTimes(1)
    expect(journal.clear).toHaveBeenCalledTimes(1)

    await runtime.restore({ id: 'second' }, 'synthetic')
    await nextTick()
    let finish
    synchronize.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    await notice().get('.button-secondary-pill').trigger('click')
    expect(notice().get('p').text()).toContain('正在同步')
    expect(notice().findAll('button').every(button => button.element.disabled)).toBe(true)
    finish()
    await flushPromises()
    expect(wrapper.find('.restore-sync-notice').exists()).toBe(false)
    expect(controller.retryRestoreSync).toHaveBeenCalledTimes(1)
    expect(apply).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('锁定、恢复中和恢复未完成时不能取消同步或绕过恢复', async () => {
    controller.hasEnteredApp.value = true
    const state = reactive({ blocked: false, busy: false, message: '恢复尚未完成', syncError: '同步失败' })
    controller.restoreState = state
    controller.retryFullRecovery = vi.fn()
    const wrapper = mountApp()
    expect(wrapper.find('.restore-sync-notice').exists()).toBe(false)
    controller.authStore.isLocked = false
    state.busy = true
    await nextTick()
    expect(wrapper.find('.restore-sync-notice').exists()).toBe(false)
    state.busy = false
    state.blocked = true
    await nextTick()
    expect(wrapper.find('.restore-sync-notice').exists()).toBe(false)
    await wrapper.get('[role="alert"] button').trigger('click')
    expect(controller.retryFullRecovery).toHaveBeenCalledOnce()
    expect(state.blocked).toBe(true)
    expect(state.syncError).toBe('同步失败')
    wrapper.unmount()
  })

  it('计算期间立即显示忙碌状态并禁止重复点击', async () => {
    const wrapper = mountApp()
    const unlockButton = wrapper.find('.lock-btn')
    expect(unlockButton.attributes('disabled')).toBeDefined()
    expect(unlockButton.text()).toContain('正在解锁')
    expect(wrapper.find('.unlock-spinner').exists()).toBe(true)

    controller.isUnlocking.value = false
    await nextTick()
    expect(unlockButton.attributes('disabled')).toBeUndefined()
    expect(unlockButton.text()).toContain('解锁进入')
  })

  it('解锁和重新锁定分别使用对应背景参数，不改写另一组', async () => {
    controller.settingsStore.customBg = 'data:image/png;base64,synthetic'
    controller.settingsStore.backgroundEffects = { lock: { blur: 0, fade: 0 }, pages: { blur: 75, fade: 50 } }
    const wrapper = mountApp()
    expect(wrapper.find('.bg-blur-layer').element.style.backdropFilter).toBe('blur(0px)')
    expect(wrapper.find('.bg-blur-layer').element.style.backgroundColor).toBe('rgba(245, 245, 247, 0)')
    controller.authStore.isLocked = false
    await nextTick()
    expect(wrapper.find('.bg-blur-layer').element.style.backdropFilter).toBe('blur(30px)')
    expect(wrapper.find('.bg-blur-layer').element.style.backgroundColor).toBe('rgba(245, 245, 247, 0.5)')
    controller.authStore.isLocked = true
    await nextTick()
    expect(wrapper.find('.bg-blur-layer').element.style.backdropFilter).toBe('blur(0px)')
    wrapper.unmount()
  })

  it('验证通过后首页可以在受保护数据加载期间先显示', async () => {
    controller.authStore.isLocked = false
    controller.hasEnteredApp.value = true
    controller.isUnlocking.value = false
    controller.protectedDataStatus.value = 'loading'
    const wrapper = mountApp()

    expect(wrapper.find('[data-test="home"]').exists()).toBe(true)
    expect(wrapper.find('.protected-data-loading').exists()).toBe(false)
  })

  it.each([
    ['chat', '正在安全载入温馨小家'],
    ['passwords', '正在安全载入密码库']
  ])('%s 页面等待受保护数据时显示固定加载态', async (view, label) => {
    controller.authStore.isLocked = false
    controller.hasEnteredApp.value = true
    controller.isUnlocking.value = false
    controller.protectedDataStatus.value = 'loading'
    controller.settingsStore.currentView = view
    const wrapper = mountApp()

    const loading = wrapper.find('.protected-data-loading')
    expect(loading.exists()).toBe(true)
    expect(loading.text()).toContain(label)
    expect(loading.find('.unlock-spinner').exists()).toBe(true)
  })

  it('首页显示一次性的非模态生物启用提示', () => {
    controller.authStore.isLocked = false
    controller.hasEnteredApp.value = true
    controller.isUnlocking.value = false
    controller.showBiometricSetup.value = true
    const wrapper = mountApp()

    expect(wrapper.find('[data-test="home"]').exists()).toBe(true)
    expect(wrapper.find('[data-test="biometric-setup"]').text()).toContain('启用指纹快捷解锁')
  })

  it('后台解密失败后重新显示锁屏并隐藏主页', async () => {
    controller.authStore.isLocked = false
    controller.hasEnteredApp.value = true
    controller.isUnlocking.value = false
    const wrapper = mountApp()
    expect(wrapper.find('[data-test="home"]').exists()).toBe(true)

    controller.protectedDataStatus.value = 'error'
    controller.authStore.isLocked = true
    await nextTick()

    expect(wrapper.find('.lock-screen').exists()).toBe(true)
    expect(wrapper.find('.main-app').isVisible()).toBe(false)
  })
  it('模块渲染保留会话内聊天状态，锁定隐藏可见性，失效后不复用敏感页面缓存', async () => {
    controller.authStore.isLocked = false; controller.hasEnteredApp.value = true
    controller.settingsStore.currentView = 'chat'; controller.protectedAccess.status.chat = 'ready'
    controller.protectedDataStatus.value = 'ready'
    const wrapper = mountApp(); await flushPromises()
    await vi.waitFor(() => expect(wrapper.find('[data-test="chat"]').exists()).toBe(true))
    await wrapper.find('[data-test="chat"] input').setValue('session draft')
    controller.settingsStore.currentView = 'home'; await nextTick()
    controller.settingsStore.currentView = 'chat'; await nextTick()
    expect(wrapper.find('[data-test="chat"] input').element.value).toBe('session draft')
    controller.authStore.isLocked = true; await nextTick()
    expect(wrapper.find('[data-test="chat"]').attributes('data-visible')).toBe('false')
    controller.authStore.isLocked = false; controller.protectedAccess.status.chat = 'idle'; controller.protectedDataStatus.value = 'loading'
    await nextTick(); expect(wrapper.find('[data-test="chat"]').exists()).toBe(false)
    controller.protectedAccess.status.chat = 'ready'; controller.protectedDataStatus.value = 'ready'; await nextTick()
    expect(wrapper.find('[data-test="chat"] input').element.value).toBe('initial')
    wrapper.unmount()
  })

})
