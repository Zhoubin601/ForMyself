import { classifyP7LoadBridgeStage, classifyP7LoadError } from '../application/kanataP7LoadDiagnostics.js'
import { protectedModules } from '../application/protectedModules.js'
import { assertOrdinaryWriteAllowed, restoreState } from '../platform/storage/restoreState.js'
import { computed, onScopeDispose, reactive, ref, watch } from 'vue'
import { defineStore } from 'pinia'
import { useAuthStore } from './auth.js'
import { appAlert, appChoose, appPrompt, resolveFeedbackDialog } from '../services/uiFeedback.js'
import { markAppPerformance, measureAppPerformance } from '../services/appPerformance.js'

export const createProtectedAccessStore = (baseRegistry = protectedModules, id = 'protectedAccess', { enableP7Chat = false } = {}) => defineStore(id, () => {
  const auth = useAuthStore()
  let p7Runtime
  let disposed = false
  const getP7Adapter = async () => {
    if (disposed) throw Object.assign(new Error('P7_SQLITE_SESSION_UNAVAILABLE'), { code: 'P7_SQLITE_SESSION_UNAVAILABLE' })
    const [{ createKanataP7SqliteChatStore }, { completeChat }, { createKanataP7FirstInstall }] = await Promise.all([
      import('../application/kanataP7SqliteChatStore.js'), import('../application/aiClient.js'),
      import('../application/kanataP7FirstInstall.js'),
    ]).catch(() => {
      throw Object.assign(new Error('P7_ADAPTER_IMPORT_FAILED'), { code: 'P7_ADAPTER_IMPORT_FAILED' })
    })
    if (disposed) throw Object.assign(new Error('P7_SQLITE_SESSION_UNAVAILABLE'), { code: 'P7_SQLITE_SESSION_UNAVAILABLE' })
    p7Runtime ??= createKanataP7SqliteChatStore({
      auth, access: { runOperation, ensureModule }, completion: completeChat,
      firstInstall: createKanataP7FirstInstall(),
    })
    return p7Runtime.adapter
  }
  // Opt into the single native router only if the actual registry supports that composition.
  const p7Registry = enableP7Chat ? baseRegistry.withP7ChatRuntime?.({
    resolve: async () => (await getP7Adapter()).resolve(),
    load: async (store, password) => {
      if (disposed || !p7Runtime) throw new Error('P7_SQLITE_SESSION_UNAVAILABLE')
      return p7Runtime.adapter.load(store, password)
    },
  }) : null
  const registry = p7Registry ?? baseRegistry
  onScopeDispose(() => {
    disposed = true
    void p7Runtime?.dispose().catch(() => {})
  })
  const status = reactive(Object.fromEntries(registry.ids.map(id => [id, 'idle'])))
  const revision = ref(0)
  const recoveryRequired = ref(false)
  const releaseError = ref('')
  const authenticated = computed(() => Boolean(auth.savedMasterPwd) && !auth.isLocked)
  const stores = {}
  const pending = {}
  let authenticationPromise = null
  let dialogActive = false
  let releasePromise = Promise.resolve()
  const operations = new Set()
  let operationQueue = Promise.resolve()

  const authenticate = ({ force = false } = {}) => {
    if (!force && authenticated.value) return Promise.resolve(true)
    if (authenticationPromise) return authenticationPromise
    const session = auth.sessionRevision
    const task = (async () => {
      if (auth.isLocked || auth.loadError) return false
      dialogActive = true
      let method = 'password'
      try {
        if (auth.canUnlockWithBiometric) {
          method = await appChoose({ title: '验证身份', message: '验证后继续使用受保护功能。', options: [
            { value: 'biometric', label: '指纹验证' }, { value: 'password', label: '主密码验证' }
          ] })
        }
        if (!method || session !== auth.sessionRevision) return false
        let ok = false
        if (method === 'biometric') ok = await auth.unlockWithBiometric({ unlockApp: false })
        else {
          const password = await appPrompt('请输入主密码以继续。', '', {
            title: '安全验证', placeholder: '主密码', inputType: 'password', confirmText: '验证'
          })
          if (password === null || session !== auth.sessionRevision) return false
          ok = await auth.unlockWithPassword(password, { unlockApp: false })
        }
        if (session !== auth.sessionRevision) return false
        if (!ok) void appAlert('身份验证未通过，请重试。')
        return ok
      } finally {
        dialogActive = false
      }
    })()
    authenticationPromise = task
    task.finally(() => { if (authenticationPromise === task) authenticationPromise = null }).catch(() => {})
    return task
  }

  const runtime = async module => {
    if (!stores[module]) stores[module] = await registry.resolve(module)
    return stores[module]
  }

  const ensureModule = module => {
    if (!registry.has(module)) return Promise.resolve(false)
    if (recoveryRequired.value) return Promise.resolve(false)
    if (authenticated.value && status[module] === 'ready' && stores[module]?.isDataLoaded) return Promise.resolve(true)
    if (pending[module]) return pending[module]
    const session = auth.sessionRevision
    const task = (async () => {
      if (!await authenticate()) return false
      await releasePromise
      if (session !== auth.sessionRevision || !authenticated.value) return false
      status[module] = 'loading'
      markAppPerformance(`protected:${module}:start`)
      let loadStage = 'resolve'
      try {
        const target = await runtime(module)
        if (session !== auth.sessionRevision) return false
        loadStage = 'read'
        await target.load(auth.savedMasterPwd)
        if (session !== auth.sessionRevision) return false
        loadStage = 'ready-check'
        if (target.loadError || !target.isDataLoaded) throw new Error('PROTECTED_DATA_LOAD_FAILED')
        status[module] = 'ready'
        if (Object.values(stores).every(target => !target.saveError)) releaseError.value = ''
        markAppPerformance(`protected:${module}:ready`)
        measureAppPerformance(`protected:${module}:load`, `protected:${module}:start`, `protected:${module}:ready`)
        loadStage = 'post-load'
        // A current verifier has nothing to migrate. Never start a cleanup
        // route probe or delete legacy credentials during an active restore.
        if (auth.isLegacyPasswordPending && !restoreState.blocked && !restoreState.busy
            && registry.ids.every(id => status[id] === 'ready')
            && (typeof registry.allowsLegacyMigration !== 'function' || await registry.allowsLegacyMigration())
            && session === auth.sessionRevision && authenticated.value && !restoreState.blocked && !restoreState.busy) {
          await auth.finalizeLegacyMigration()
        }
        return session === auth.sessionRevision
      } catch (error) {
        // Only fixed participants and phases; never record the exception or user data.
        if (p7Registry && (module === 'chat' || module === 'passwords')) {
          markAppPerformance(`kanata:p7:protected-failure:${module}:${loadStage}`)
        }
        if (module === 'chat' && p7Registry) {
          const code = classifyP7LoadError(error)
          const bridgeStage = classifyP7LoadBridgeStage(error)
          markAppPerformance(`kanata:p7:load-error:${code}`)
          markAppPerformance(`kanata:p7:load-bridge-stage:${bridgeStage ?? 'none'}`)
          if (code === 'KANATA_P7_FIRST_INSTALL_FAILED' && typeof error?.reason === 'string'
              && /^(NONCE_GENERATION_FAILED|NONCE_INVALID|STATUS_FAILED|BEGIN_FAILED|KDF_FAILED|KDF_OUTPUT_INVALID|COMMIT_FAILED)$/.test(error.reason)) {
            markAppPerformance(`kanata:p7:first-install-failure:${error.reason}`)
          }
        }
        if (session === auth.sessionRevision) {
          status[module] = 'error'
          void appAlert('受保护数据无法安全载入，请保留现有数据并重试。', { title: '数据加载失败' })
        }
        return false
      }
    })().catch(() => false)
    pending[module] = task
    task.finally(() => { if (pending[module] === task) delete pending[module] }).catch(() => {})
    return task
  }

  const ensureModules = async (modules = registry.ids) => {
    if (!modules.length) return authenticate()
    const results = await Promise.all(modules.map(ensureModule))
    return results.every(Boolean)
  }

  // Keep existing data available to an already-started write transaction until it finishes.
  // UI access is revoked immediately; reloads wait for these writes and the subsequent release.
  const performOperation = async (modules, action, requireReady = false) => {
    if (recoveryRequired.value) return false
    // Foreground automatic consumers may use only an already-authorized,
    // still-loaded module. Recheck after queue wait without ensure/authenticate.
    if (requireReady) {
      if (!authenticated.value || modules.some(id => status[id] !== 'ready' || !stores[id]?.isDataLoaded)) return false
    } else if (!await ensureModules(modules) || !authenticated.value) return false
    const password = auth.savedMasterPwd
    const session = auth.sessionRevision
    let finish
    const lease = new Promise(resolve => { finish = resolve })
    operations.add(lease)
    try {
      return await action(password, session)
    } catch (error) {
      if (error.rollbackFailed) {
        recoveryRequired.value = true
        registry.ids.forEach(id => { status[id] = 'error' })
        Object.values(stores).forEach(target => target.suspendPersistence())
      }
      throw error
    } finally {
      operations.delete(lease)
      finish()
    }
  }
  const runOperation = (modules, action, { recovering = false, requireReady = false, beforeStart = () => {} } = {}) => {
    const task = operationQueue.catch(() => {}).then(() => {
      beforeStart()
      if (!recovering) assertOrdinaryWriteAllowed()
      return performOperation(modules, action, requireReady)
    })
    // Keep only settlement in the serialization tail, never an exported plaintext DTO.
    operationQueue = task.then(() => undefined, () => undefined)
    return task
  }

  watch(() => auth.sessionRevision, () => {
    revision.value += 1
    registry.ids.forEach(id => { status[id] = 'idle' })
    if (dialogActive) resolveFeedbackDialog(null)
    authenticationPromise = null
    registry.ids.forEach(id => { delete pending[id] })
    const previous = releasePromise
    const targets = Object.values(stores)
    const finishRelease = results => {
      if (results.some(result => result.status === 'rejected')) {
        releaseError.value = '部分数据尚未保存，请重新验证后重试；恢复前请勿强制结束或卸载应用。'
        void appAlert(releaseError.value, { title: '数据尚未保存' })
      }
    }
    if (operations.size) {
      releasePromise = Promise.all([previous, ...operations]).then(() => Promise.allSettled(targets.map(target => target.release()))).then(finishRelease)
    } else {
      const releases = targets.map(target => target.release())
      releasePromise = Promise.allSettled([previous, ...releases]).then(finishRelease)
    }
  }, { flush: 'sync' })

  const prepareRecovery = async (modules = registry.ids) => {
    if (!await authenticate()) return false
    if (recoveryRequired.value) {
      recoveryRequired.value = false
      for (const module of Object.keys(status)) status[module] = 'idle'
    }
    return ensureModules(modules)
  }

  const reencryptors = async () => Promise.all(registry.ids.map(async id => (await runtime(id)).reencrypt))
  const rotationParticipants = async () => {
    const resolved = await Promise.all(registry.ids.map(id => runtime(id)))
    return resolved.map(target => target.rotationParticipant).filter(Boolean)
  }
  const getRuntimeStore = async id => (await runtime(id)).store

  const persistenceIssues = computed(() => registry.ids.flatMap(id => status[id] === 'ready' && stores[id]?.saveError
    ? [{ id, message: stores[id].saveError, action: '重试保存', retry: () => stores[id].flush() }] : []))

  return { persistenceIssues, moduleIds: registry.ids, reencryptors, rotationParticipants, getRuntimeStore, prepareRecovery, status, revision, recoveryRequired, releaseError, authenticated, authenticate, ensureModule, ensureModules, runOperation }
})

export const useProtectedAccessStore = createProtectedAccessStore(protectedModules, 'protectedAccess', { enableP7Chat: true })
