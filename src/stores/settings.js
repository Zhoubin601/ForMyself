import { createAppNavigation } from '../application/appNavigation.js'
import { moduleRegistry } from '../application/moduleRegistry.js'
import { restoreState } from '../platform/storage/restoreState.js'
import { writerAdmission } from '../platform/storage/writerAdmission.js'
import { normalizeCommonNotes } from '../services/commonNotes.js'
import { normalizeBackgroundEffects } from '../services/backgroundSettings.js'
import { buildComponentCssVariables, decodeBackground, normalizeComponentTransparency } from '../services/componentAppearance.js'
import { appToast } from '../services/uiFeedback.js'
import { defineStore } from 'pinia'
import { ref, computed, watch, getCurrentScope, onScopeDispose } from 'vue'
import { Capacitor } from '@capacitor/core'
import { preferenceStorage as Preferences } from '../platform/storage/preferences.js'
import { STORAGE_KEYS } from '../platform/storage/keys.js'
import { secureCredentials } from '../platform/security/secureCredentials.js'
import { readNativeProviderRevision, nextNativeProviderSettings } from '../platform/ai/providerSettingsRevision.js'
import { normalizeAutoLockDelay } from '../services/autoLockPolicy.js'
import { normalizeSecuritySettings } from '../services/securitySettings.js'
import {
  DEFAULT_REMINDER_SETTINGS,
  EMPTY_NOTIFICATION_AI_CACHE,
  normalizeNotificationAiCache,
  normalizeReminderSettings
} from '../services/reminderSchedule.js'
import { normalizeHealthSettings } from '../services/weightInsights.js'
import { normalizeFullBackupSettings } from '../services/fullBackup.js'
import {
  buildThemeCssVariables,
  normalizeThemeSettings
} from '../services/themeSystem.js'


export const useSettingsStore = defineStore('settings', () => {
  const bannerSettings = ref({ prefix: '你已经省下了', suffix: '元', subtitle: '可喜可贺，继续保持。✨', titleSize: 38 })
  const commonNotes = ref(normalizeCommonNotes())
  const customBg = ref('')
  const backgroundEffects = ref(normalizeBackgroundEffects())
  const componentTransparency = ref(normalizeComponentTransparency())
  const componentCssVariables = computed(() => buildComponentCssVariables(componentTransparency.value))
  const warmHomeEnabled = ref(true)
  const warmHomePausedAt = ref(0)
  const themeSettings = ref(normalizeThemeSettings())
  const themeCssVariables = computed(() => buildThemeCssVariables(themeSettings.value))
  const navigation = createAppNavigation({ filterRoute: route => {
    if (!warmHomeEnabled.value && (route.view === 'chat' || (route.view === 'settings' && route.settingsScope === 'chat'))) {
      appToast('温馨小家入口已关闭，可在设置中重新开启')
      return { view: 'settings', settingsScope: 'general', settingsSection: 'appearance' }
    }
    return route
  } })
  const { currentView, settingsScope, settingsSection, settingsReturnView, todoTarget, scheduleTarget, isDrawerOpen, navigationStack, navigationRevision, currentRoute, currentRouteKey, canGoBack, navigate, replaceRoute, goBack, updateLastHistoryScroll, updateCurrentRouteScroll, switchView, openGeneralSettingsSection, closeGeneralSettingsSection, openModuleSettings, closeModuleSettings, openScheduleTarget } = navigation
  const isDataLoaded = ref(false)

  const cachedQuote = ref({ text: '早安！今天又是充满希望的一天，记得记录你的心情哦。', date: '' })
  const dataFingerprint = ref('')
  const lastEncouragement = ref('')
  const aiProviderUrl = ref('https://api.deepseek.com')
  const aiApiKey = ref('')
  const aiModel = ref('deepseek-chat')
  const apiKeyStorageStatus = ref('loading')
  let applyingApiKey = false
  let aiSettingsReady = false
  let aiProviderLoaded = false
  let aiProviderRevision = 0
  let applyingAiProviderSettings = false
  let aiSettingsLoadPromise = null
  const autoLockDelaySeconds = ref(0)
  const requireAppUnlock = ref(true)
  let securityLoadPromise = null
  const loadSecuritySettings = () => {
    if (!securityLoadPromise) securityLoadPromise = (async () => {
      try {
        const result = await Preferences.get({ key: STORAGE_KEYS.securitySettings })
        const value = JSON.parse(result.value || '{}')
        requireAppUnlock.value = normalizeSecuritySettings(value).requireAppUnlock
        autoLockDelaySeconds.value = normalizeAutoLockDelay(value.autoLockDelaySeconds)
      } catch {
        requireAppUnlock.value = true
        autoLockDelaySeconds.value = 0
      }
    })()
    return securityLoadPromise
  }
  const notificationSettings = ref(normalizeReminderSettings(DEFAULT_REMINDER_SETTINGS))
  const notificationAiContent = ref(normalizeNotificationAiCache(EMPTY_NOTIFICATION_AI_CACHE))
  const targetWeight = ref(null)
  const heightCm = ref(null)
  const weightChangeReminderEnabled = ref(true)
  const weightChangeThreshold = ref(1)
  const pendingPreferenceWrites = new Map()
  const pendingPreferenceTimers = new Map()
  const inFlightPreferenceFlushes = new Map()
  let pendingApiKey = null
  let apiKeyWritePromise = null
  let apiKeyRevision = 0

  const isAuthorizedSettingsToken = token => Boolean(
    token && (writerAdmission.isValidDrainToken(token) || writerAdmission.isValidLeaseToken(token?.token ?? token)),
  )

  const flushPreferenceWriteInternal = async (key, token = null) => {
    const authorizedDrain = Boolean(token && writerAdmission.isValidDrainToken(token))
    const authorized = isAuthorizedSettingsToken(token)
    if (restoreState.blocked && !authorized) return
    const existingFlight = inFlightPreferenceFlushes.get(key)
    if (existingFlight) {
      if (authorizedDrain) {
        await existingFlight.catch(() => {})
      } else {
        await existingFlight
      }
    }
    const pending = pendingPreferenceWrites.get(key)
    if (pending === undefined) return
    const timer = pendingPreferenceTimers.get(key)
    if (timer) globalThis.clearTimeout(timer)
    pendingPreferenceTimers.delete(key)
    const writeTask = (async () => {
      await Preferences.set({ key, value: pending }, token)
      if (pendingPreferenceWrites.get(key) === pending) {
        pendingPreferenceWrites.delete(key)
      }
    })().finally(() => {
      if (inFlightPreferenceFlushes.get(key) === writeTask) {
        inFlightPreferenceFlushes.delete(key)
      }
    })
    inFlightPreferenceFlushes.set(key, writeTask)
    await writeTask
    if (pendingPreferenceWrites.has(key)) {
      await flushPreferenceWriteInternal(key, token)
    }
  }
  const flushPreferenceWrite = key => flushPreferenceWriteInternal(key, null)

  const queuePreferenceWrite = (key, value, delay = 300) => {
    if (!isDataLoaded.value || restoreState.blocked || !writerAdmission.isOpen()) return
    pendingPreferenceWrites.set(key, value)
    const previous = pendingPreferenceTimers.get(key)
    if (previous) globalThis.clearTimeout(previous)
    pendingPreferenceTimers.set(key, globalThis.setTimeout(() => {
      flushPreferenceWrite(key).catch(error => console.warn(`保存设置 ${key} 失败`, error))
    }, delay))
  }
  const flushApiKeyWriteInternal = async (token = null) => {
    const authorizedDrain = Boolean(token && writerAdmission.isValidDrainToken(token))
    const authorized = isAuthorizedSettingsToken(token)
    if (restoreState.blocked && !authorized) return
    if (apiKeyWritePromise) {
      if (authorizedDrain) {
        await apiKeyWritePromise.catch(() => {})
      } else {
        await apiKeyWritePromise
      }
      if (pendingApiKey !== null) await flushApiKeyWriteInternal(token)
      return
    }
    if (pendingApiKey === null || !Capacitor.isNativePlatform()) return
    apiKeyStorageStatus.value = 'saving'
    apiKeyWritePromise = (async () => {
      while (pendingApiKey !== null) {
        const value = pendingApiKey
        const revision = apiKeyRevision
        try {
          await secureCredentials.storeApiKey(value, token)
        } catch {
          // A newer edit supersedes this failed write; keep saving the latest value.
          if (revision !== apiKeyRevision) continue
          apiKeyStorageStatus.value = 'save-error'
          appToast('API Key 保存失败，请重试保存，成功前请勿关闭应用', { tone: 'danger', duration: 5000 })
          throw new Error('API Key 保存失败，请重试保存')
        }
        if (revision === apiKeyRevision) pendingApiKey = null
      }
      apiKeyStorageStatus.value = aiApiKey.value ? 'saved' : 'empty'
    })().finally(() => { apiKeyWritePromise = null })
    await apiKeyWritePromise
    if (pendingApiKey !== null) await flushApiKeyWriteInternal(token)
  }
  const flushApiKeyWrite = () => flushApiKeyWriteInternal(null)

  const flushPendingSettingsWritesInternal = async (drainToken = null) => {
    // Unrelated preference failures must not prevent the credential from flushing.
    const keys = new Set([...pendingPreferenceWrites.keys(), ...inFlightPreferenceFlushes.keys()])
    await Promise.all([
      flushApiKeyWriteInternal(drainToken),
      ...[...keys].map(key => flushPreferenceWriteInternal(key, drainToken))
    ])
  }
  const flushPendingSettingsWrites = () => flushPendingSettingsWritesInternal(null)

  const unregisterSettingsDrain = writerAdmission.registerDrainHook('store:settings', async drainToken => {
    if (!writerAdmission.isValidDrainToken(drainToken)) {
      throw Object.assign(new Error('WRITER_DRAIN_TOKEN_REQUIRED'), { code: 'WRITER_ADMISSION_CLOSED' })
    }
    if (aiSettingsLoadPromise) {
      await aiSettingsLoadPromise.catch(() => {})
    }
    await flushPendingSettingsWritesInternal(drainToken)
  })
  if (getCurrentScope()) {
    onScopeDispose(unregisterSettingsDrain)
  }

  const queueApiKeyWrite = value => {
    if (!isDataLoaded.value || restoreState.blocked || !writerAdmission.isOpen() || !Capacitor.isNativePlatform()) return
    pendingApiKey = String(value || '')
    apiKeyRevision += 1
    apiKeyStorageStatus.value = 'saving'
    // Begin native storage immediately; the queue coalesces edits during an active write.
    void flushApiKeyWrite().catch(() => {})
  }
  const applyLoadedApiKey = value => {
    applyingApiKey = true
    try { aiApiKey.value = value } finally { applyingApiKey = false }
  }
  const nativeProviderValue = (url,model,credentialRef=null) => {
    const value=nextNativeProviderSettings(aiProviderRevision,url,model)
    aiProviderRevision=value.revision
    return JSON.stringify({...value,credentialRef:typeof credentialRef==='string'&&/^[a-f0-9]{64}$/.test(credentialRef)?credentialRef:null})
  }
  const queueAiProviderWrite = (credentialRef=null) => {
    // Preserve legacy credentials until native migration/readback succeeds.
    if (!aiSettingsReady || applyingAiProviderSettings || !isDataLoaded.value || restoreState.blocked || !writerAdmission.isOpen()) return
    const value = Capacitor.isNativePlatform()
      ? nativeProviderValue(aiProviderUrl.value,aiModel.value,typeof credentialRef==='string'&&/^[a-f0-9]{64}$/.test(credentialRef)?credentialRef:null)
      : JSON.stringify({ url:aiProviderUrl.value, model:aiModel.value, key:aiApiKey.value })
    queuePreferenceWrite(STORAGE_KEYS.aiProviderSettings, value)
  }
  const loadAiSettings = () => {
    if (aiSettingsLoadPromise) return aiSettingsLoadPromise
    aiSettingsReady = false
    apiKeyStorageStatus.value = 'loading'
    aiSettingsLoadPromise = (async () => {
      try {
        const [aiRes, legacyRes] = await Promise.all([
          Preferences.get({ key: STORAGE_KEYS.aiProviderSettings }),
          Preferences.get({ key: STORAGE_KEYS.legacyAiSettings })
        ])
        const current = JSON.parse(aiRes.value || '{}')
        const legacy = JSON.parse(legacyRes.value || '{}')
        if(Capacitor.isNativePlatform())aiProviderRevision=Math.max(aiProviderRevision,readNativeProviderRevision(current))
        if (!aiProviderLoaded) {
          aiProviderUrl.value = current.url || legacy.url || aiProviderUrl.value
          aiModel.value = current.model || legacy.model || aiModel.value
          aiProviderLoaded = true
        }
        let key = current.key || legacy.key || ''
        if (Capacitor.isNativePlatform()) {
          const stored=await secureCredentials.getApiKeyBinding()
          const storedKey=stored.key
          let credentialRef=stored.credentialRef
          if (!restoreState.blocked && writerAdmission.isOpen()) {
            await writerAdmission.withBatchLease(
              { scope: 'settings', label: 'migrateAiSettings' },
              async lease => {
                if (!storedKey && key) credentialRef=await secureCredentials.storeApiKey(key, lease)
                else key = storedKey
                // Never discard the legacy copy before a successful read or verified migration.
                await Preferences.set({
                  key: STORAGE_KEYS.aiProviderSettings,
                  value: nativeProviderValue(aiProviderUrl.value,aiModel.value,credentialRef)
                }, lease)
                if (legacyRes.value) await Preferences.remove({ key: STORAGE_KEYS.legacyAiSettings }, lease)
              },
            )
          } else {
            key = storedKey || key
          }
        }
        applyLoadedApiKey(key)
        aiSettingsReady = true
        apiKeyStorageStatus.value = Capacitor.isNativePlatform() ? (key ? 'saved' : 'empty') : 'ready'
        return true
      } catch {
        apiKeyStorageStatus.value = 'load-error'
        appToast('API Key 读取失败，原配置已保留，请在 AI 服务中重试', { tone: 'danger', duration: 5000 })
        return false
      }
    })().finally(() => { aiSettingsLoadPromise = null })
    return aiSettingsLoadPromise
  }
  const saveAiSettings = async () => {
    if (aiSettingsLoadPromise) await aiSettingsLoadPromise
    if (!aiSettingsReady) throw new Error('API Key 读取失败，请先重试读取')
    await flushApiKeyWrite()
    if(Capacitor.isNativePlatform()){
      const binding=await secureCredentials.getApiKeyBinding()
      if(binding.key!==aiApiKey.value||pendingApiKey!==null||apiKeyWritePromise)throw Error('AI_PROVIDER_REFERENCE_REVISED')
      queueAiProviderWrite(binding.credentialRef)
    }else queueAiProviderWrite()
    await flushPreferenceWrite(STORAGE_KEYS.aiProviderSettings)
  }
  const retryApiKeyStorage = async () => {
    if (apiKeyStorageStatus.value === 'load-error' || apiKeyStorageStatus.value === 'loading') return loadAiSettings()
    try {
      await saveAiSettings()
      return true
    } catch {
      return false
    }
  }

  const viewLabels = Object.fromEntries(moduleRegistry.list.map(m => [m.id, m.title]))
  const generalSectionLabels = {
    appearance: '外观与首页',
    notifications: '通知与提醒',
    security: '安全与解锁',
    labels: '内容标签',
    health: '健康与趋势',
    data: '数据与备份',
    ai: 'AI 服务',
    widgets: '桌面小组件'
  }
  const viewTitle = computed(() => {
    if (currentView.value === 'settings' && settingsScope.value === 'general' && settingsSection.value) {
      return generalSectionLabels[settingsSection.value] || '通用配置'
    }
    if (currentView.value === 'settings' && settingsScope.value !== 'general') {
      return `${viewLabels[settingsScope.value] || '模块'}设置`
    }
    return viewLabels[currentView.value]
  })

  let appearanceLoadPromise = null
  const loadAppearanceSettings = () => {
    if (appearanceLoadPromise) return appearanceLoadPromise
    appearanceLoadPromise = (async () => {
      const [bgRes, effectsRes, transparencyRes, themeRes] = await Promise.all([
        Preferences.get({ key: STORAGE_KEYS.customBackground }),
        Preferences.get({ key: STORAGE_KEYS.backgroundEffects }),
        Preferences.get({ key: STORAGE_KEYS.componentTransparency }),
        Preferences.get({ key: STORAGE_KEYS.themeSettings })
      ])
      const parse = (value, fallback) => {
        try { return value == null ? fallback : JSON.parse(value) } catch { return fallback }
      }
      backgroundEffects.value = normalizeBackgroundEffects(parse(effectsRes.value, {}))
      componentTransparency.value = normalizeComponentTransparency(parse(transparencyRes.value, undefined))
      themeSettings.value = normalizeThemeSettings(parse(themeRes.value, {}))
      if (bgRes.value) {
        try {
          await decodeBackground(bgRes.value)
          customBg.value = bgRes.value
        } catch (error) {
          console.warn('背景图片无法解码，使用默认背景', error)
        }
      }
    })().catch(error => { console.warn('读取外观设置失败，使用默认外观', error) })
    return appearanceLoadPromise
  }

  const loadSettings = async () => {
    try {
      await loadAppearanceSettings()
      const warmHomeRes = await Preferences.get({ key: STORAGE_KEYS.warmHomeEnabled })
      const warmHomeState = warmHomeRes.value ? JSON.parse(warmHomeRes.value) : true
      warmHomePausedAt.value = Math.max(0, Number(warmHomeState?.pausedAt) || 0)
      warmHomeEnabled.value = warmHomeState !== false && warmHomeState?.enabled !== false
      const bannerRes = await Preferences.get({ key: STORAGE_KEYS.bannerSettings })
      if (bannerRes.value) bannerSettings.value = JSON.parse(bannerRes.value)
      await loadAiSettings()
      await loadSecuritySettings()
      const notificationRes = await Preferences.get({ key: STORAGE_KEYS.notificationSettings })
      if (notificationRes.value) {
        notificationSettings.value = normalizeReminderSettings(JSON.parse(notificationRes.value))
      }
      const notificationAiRes = await Preferences.get({ key: STORAGE_KEYS.notificationAiContent })
      if (notificationAiRes.value) {
        notificationAiContent.value = normalizeNotificationAiCache(JSON.parse(notificationAiRes.value))
      }
      const notesResult = await Preferences.get({ key: STORAGE_KEYS.commonNotes })
      commonNotes.value = normalizeCommonNotes(notesResult.value ? JSON.parse(notesResult.value) : {})
      const healthRes = await Preferences.get({ key: STORAGE_KEYS.healthSettings })
      if (healthRes.value) {
        const health = normalizeHealthSettings(JSON.parse(healthRes.value))
        targetWeight.value = health.targetWeight
        heightCm.value = health.heightCm
        weightChangeReminderEnabled.value = health.weightChangeReminderEnabled
        weightChangeThreshold.value = health.weightChangeThreshold
      }

      const cacheRes = await Preferences.get({ key: STORAGE_KEYS.homeCache })
      if (cacheRes.value) {
        const c = JSON.parse(cacheRes.value)
        if (c.cachedQuote) cachedQuote.value = c.cachedQuote
        if (c.dataFingerprint) dataFingerprint.value = c.dataFingerprint
        if (c.lastEncouragement) lastEncouragement.value = c.lastEncouragement
      }
    } catch (e) { console.error('读取设置数据失败', e) } finally { isDataLoaded.value = true }
  }

  const persistHomeCache = async () => {
    if (isDataLoaded.value) {
      queuePreferenceWrite(STORAGE_KEYS.homeCache, JSON.stringify({ cachedQuote: cachedQuote.value, dataFingerprint: dataFingerprint.value, lastEncouragement: lastEncouragement.value }))
    }
  }

  watch(bannerSettings, v => queuePreferenceWrite(STORAGE_KEYS.bannerSettings, JSON.stringify(v)), { deep: true })
  watch(backgroundEffects, value => queuePreferenceWrite(STORAGE_KEYS.backgroundEffects, JSON.stringify(normalizeBackgroundEffects(value))), { deep: true })
  watch(componentTransparency, value => queuePreferenceWrite(STORAGE_KEYS.componentTransparency, JSON.stringify(normalizeComponentTransparency(value))))
  watch(themeSettings, value => {
    queuePreferenceWrite(STORAGE_KEYS.themeSettings, JSON.stringify(normalizeThemeSettings(value)))
  }, { deep: true })
  watch([aiProviderUrl, aiModel], queueAiProviderWrite, { flush: 'sync' })
  watch(aiApiKey, value => {
    if (applyingApiKey || applyingAiProviderSettings || !aiSettingsReady) return
    if (Capacitor.isNativePlatform()) queueApiKeyWrite(value)
    else queueAiProviderWrite()
  }, { flush: 'sync' })
  watch(autoLockDelaySeconds, value => {
    queuePreferenceWrite(STORAGE_KEYS.securitySettings, JSON.stringify({ requireAppUnlock: requireAppUnlock.value, autoLockDelaySeconds: normalizeAutoLockDelay(value) }))
  })
  const updateRequireAppUnlock = async value => {
    const previous = requireAppUnlock.value
    await writerAdmission.withBatchLease(
      { scope: 'settings', label: 'updateRequireAppUnlock' },
      async lease => {
        await flushPreferenceWriteInternal(STORAGE_KEYS.securitySettings, lease)
        const serialize = required => JSON.stringify({ requireAppUnlock: required, autoLockDelaySeconds: autoLockDelaySeconds.value })
        try {
          await Preferences.set({ key: STORAGE_KEYS.securitySettings, value: serialize(value !== false) }, lease)
          const stored = await Preferences.get({ key: STORAGE_KEYS.securitySettings })
          if (JSON.parse(stored.value || '{}').requireAppUnlock !== (value !== false)) throw new Error('SECURITY_SETTINGS_WRITE_FAILED')
          requireAppUnlock.value = value !== false
        } catch (error) {
          await Preferences.set({ key: STORAGE_KEYS.securitySettings, value: serialize(previous) }, lease).catch(() => {})
          throw error
        }
      },
    )
  }
  watch(notificationSettings, value => {
    queuePreferenceWrite(STORAGE_KEYS.notificationSettings, JSON.stringify(normalizeReminderSettings(value)))
  }, { deep: true })
  watch(notificationAiContent, value => {
    queuePreferenceWrite(STORAGE_KEYS.notificationAiContent, JSON.stringify(normalizeNotificationAiCache(value)))
  }, { deep: true })
  watch(() => ({
    targetWeight: targetWeight.value,
    heightCm: heightCm.value,
    weightChangeReminderEnabled: weightChangeReminderEnabled.value,
    weightChangeThreshold: weightChangeThreshold.value
  }), value => {
    queuePreferenceWrite(STORAGE_KEYS.healthSettings, JSON.stringify(normalizeHealthSettings(value)))
  }, { deep: true })

  watch(cachedQuote, () => persistHomeCache(), { deep: true })
  watch(dataFingerprint, () => persistHomeCache())
  watch(lastEncouragement, () => persistHomeCache())

  const updateBanner = async (v) => { bannerSettings.value = v; queuePreferenceWrite(STORAGE_KEYS.bannerSettings, JSON.stringify(v)) }
  const updateBg = async b => {
    if (b) await Preferences.set({ key: STORAGE_KEYS.customBackground, value: b })
    else await Preferences.remove({ key: STORAGE_KEYS.customBackground })
    customBg.value = b
  }
  const updateWarmHomeEnabled = async enabled => {
    const pausedAt = enabled ? warmHomePausedAt.value : Date.now()
    await Preferences.set({ key: STORAGE_KEYS.warmHomeEnabled, value: JSON.stringify({ enabled: Boolean(enabled), pausedAt }) })
    warmHomePausedAt.value = pausedAt
    warmHomeEnabled.value = Boolean(enabled)
  }
  const updateThemeSettings = async value => {
    themeSettings.value = normalizeThemeSettings(value)
    queuePreferenceWrite(STORAGE_KEYS.themeSettings, JSON.stringify(themeSettings.value))
  }
  const updateHealthSettings = (value) => {
    const health = normalizeHealthSettings(value)
    targetWeight.value = health.targetWeight
    heightCm.value = health.heightCm
    weightChangeReminderEnabled.value = health.weightChangeReminderEnabled
    weightChangeThreshold.value = health.weightChangeThreshold
  }

  watch(commonNotes, value => queuePreferenceWrite(STORAGE_KEYS.commonNotes, JSON.stringify(value), 0), { deep: true })

  const getBackupSnapshot = () => {
    if (!aiSettingsReady) throw new Error('AI 配置尚未读取成功，请重试后再备份')
    return {
      commonNotes: normalizeCommonNotes(commonNotes.value),
      banner: { ...bannerSettings.value },
      customBg: customBg.value,
      backgroundEffects: normalizeBackgroundEffects(backgroundEffects.value),
      componentTransparency: normalizeComponentTransparency(componentTransparency.value),
      warmHomeEnabled: warmHomeEnabled.value,
      warmHomePausedAt: warmHomePausedAt.value,
      theme: { ...themeSettings.value },
      ai: {
        url: aiProviderUrl.value,
        key: aiApiKey.value,
        model: aiModel.value
      },
      autoLockDelaySeconds: autoLockDelaySeconds.value,
      requireAppUnlock: requireAppUnlock.value,
      notificationSettings: notificationSettings.value,
      notificationAiContent: notificationAiContent.value,
      health: {
        targetWeight: targetWeight.value,
        heightCm: heightCm.value,
        weightChangeReminderEnabled: weightChangeReminderEnabled.value,
        weightChangeThreshold: weightChangeThreshold.value
      },
      homeCache: {
        cachedQuote: cachedQuote.value,
        dataFingerprint: dataFingerprint.value,
        lastEncouragement: lastEncouragement.value
      }
    }
  }

  const restoreBackupSnapshot = async (value) => {
    const backup = normalizeFullBackupSettings(value)
    return writerAdmission.withBatchLease(
      { scope: 'settings', label: 'restoreBackupSnapshot' },
      async lease => {
        const wasApplyingProvider=applyingAiProviderSettings
        applyingAiProviderSettings=true
        try {
          if (aiSettingsLoadPromise) await aiSettingsLoadPromise
          await flushPreferenceWriteInternal(STORAGE_KEYS.aiProviderSettings,lease)
          let credentialRef=null
          if (Capacitor.isNativePlatform()) {
            const saved=await Preferences.get({key:STORAGE_KEYS.aiProviderSettings})
            aiProviderRevision=Math.max(aiProviderRevision,readNativeProviderRevision(JSON.parse(saved.value||'{}')))
            await flushApiKeyWriteInternal(lease)
            credentialRef=await secureCredentials.storeApiKey(backup.ai.key, lease)
          }
          commonNotes.value = backup.commonNotes
          bannerSettings.value = backup.banner
          customBg.value = backup.customBg
          backgroundEffects.value = backup.backgroundEffects
          componentTransparency.value = backup.componentTransparency
          warmHomePausedAt.value = backup.warmHomePausedAt
          warmHomeEnabled.value = backup.warmHomeEnabled
          themeSettings.value = backup.theme
          aiProviderUrl.value = backup.ai.url
          applyLoadedApiKey(backup.ai.key)
          aiSettingsReady = true
          apiKeyStorageStatus.value = Capacitor.isNativePlatform() ? (backup.ai.key ? 'saved' : 'empty') : 'ready'
          aiModel.value = backup.ai.model
          autoLockDelaySeconds.value = backup.autoLockDelaySeconds
          requireAppUnlock.value = backup.requireAppUnlock
          notificationSettings.value = backup.notificationSettings
          notificationAiContent.value = backup.notificationAiContent
          updateHealthSettings(backup.health)
          cachedQuote.value = backup.homeCache.cachedQuote
          dataFingerprint.value = backup.homeCache.dataFingerprint
          lastEncouragement.value = backup.homeCache.lastEncouragement

          const writes = [
            Preferences.set({ key: STORAGE_KEYS.backgroundEffects, value: JSON.stringify(backup.backgroundEffects) }, lease),
            Preferences.set({ key: STORAGE_KEYS.componentTransparency, value: JSON.stringify(backup.componentTransparency) }, lease),
            Preferences.set({ key: STORAGE_KEYS.warmHomeEnabled, value: JSON.stringify({ enabled: backup.warmHomeEnabled, pausedAt: backup.warmHomePausedAt }) }, lease),
            Preferences.set({ key: STORAGE_KEYS.commonNotes, value: JSON.stringify(backup.commonNotes) }, lease),
            Preferences.set({ key: STORAGE_KEYS.bannerSettings, value: JSON.stringify(backup.banner) }, lease),
            Preferences.set({ key: STORAGE_KEYS.themeSettings, value: JSON.stringify(backup.theme) }, lease),
            Preferences.set({
              key: STORAGE_KEYS.aiProviderSettings,
              value: Capacitor.isNativePlatform()
                ? nativeProviderValue(backup.ai.url,backup.ai.model,credentialRef)
                : JSON.stringify(backup.ai)
            }, lease),
            Preferences.set({
              key: STORAGE_KEYS.securitySettings,
              value: JSON.stringify({ requireAppUnlock: backup.requireAppUnlock, autoLockDelaySeconds: backup.autoLockDelaySeconds })
            }, lease),
            Preferences.set({ key: STORAGE_KEYS.notificationSettings, value: JSON.stringify(backup.notificationSettings) }, lease),
            Preferences.set({ key: STORAGE_KEYS.notificationAiContent, value: JSON.stringify(backup.notificationAiContent) }, lease),
            Preferences.set({ key: STORAGE_KEYS.healthSettings, value: JSON.stringify(backup.health) }, lease),
            Preferences.set({ key: STORAGE_KEYS.homeCache, value: JSON.stringify(backup.homeCache) }, lease)
          ]
          if (backup.customBg) {
            writes.push(Preferences.set({ key: STORAGE_KEYS.customBackground, value: backup.customBg }, lease))
          } else {
            writes.push(Preferences.remove({ key: STORAGE_KEYS.customBackground }, lease))
          }
          await Promise.all(writes)
          if (Capacitor.isNativePlatform()) {
            await Preferences.remove({ key: STORAGE_KEYS.legacyAiSettings }, lease)
          }
          return backup
        } finally { applyingAiProviderSettings=wasApplyingProvider }
      },
    )
  }

  return { apiKeyStorageStatus, saveAiSettings, retryApiKeyStorage, requireAppUnlock, loadSecuritySettings, updateRequireAppUnlock, componentTransparency, componentCssVariables, loadAppearanceSettings, backgroundEffects, warmHomePausedAt, warmHomeEnabled, updateWarmHomeEnabled, todoTarget, commonNotes, bannerSettings, customBg, themeSettings, themeCssVariables, currentView, settingsScope, settingsSection, settingsReturnView, scheduleTarget, isDrawerOpen, navigationStack, navigationRevision, currentRoute, currentRouteKey, canGoBack, isDataLoaded, viewTitle, cachedQuote, dataFingerprint, lastEncouragement, aiProviderUrl, aiApiKey, aiModel, autoLockDelaySeconds, notificationSettings, notificationAiContent, targetWeight, heightCm, weightChangeReminderEnabled, weightChangeThreshold, loadSettings, flushPendingSettingsWrites, navigate, replaceRoute, goBack, updateLastHistoryScroll, updateCurrentRouteScroll, switchView, openGeneralSettingsSection, closeGeneralSettingsSection, openModuleSettings, closeModuleSettings, openScheduleTarget, updateBanner, updateBg, updateThemeSettings, updateHealthSettings, getBackupSnapshot, restoreBackupSnapshot }
})
