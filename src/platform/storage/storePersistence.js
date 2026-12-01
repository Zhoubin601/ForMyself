import { assertOrdinaryWriteAllowed, restoreState } from './restoreState.js'
import { writerAdmission } from './writerAdmission.js'
import { getCurrentScope, onScopeDispose, ref } from 'vue'

let persistenceInstanceSeq = 0

// The driver is injected; stores share failure semantics without sharing business data.
export function createStorePersistence(
  isDataLoaded,
  driver,
  { admission = writerAdmission, id = '' } = {},
) {
  const loadStatus = ref('idle'), loadError = ref(''), saveStatus = ref('saved'), saveError = ref('')
  const pending = new Map()
  let chain = Promise.resolve(), loading = null
  let inFlightWrites = 0

  const assertLoaded = () => {
    if (!isDataLoaded.value) throw new Error('数据尚未安全加载，请先重试读取')
  }
  const assertReady = () => {
    assertLoaded()
    assertOrdinaryWriteAllowed()
    if (!admission.isOpen()) {
      throw Object.assign(new Error('完整数据恢复尚未完成，请先恢复数据再继续修改'), {
        code: 'WRITER_ADMISSION_CLOSED',
      })
    }
  }
  const canAutosave = () => isDataLoaded.value && !restoreState.blocked && admission.isOpen()

  const write = (options, leaseOrToken = null) => {
    assertLoaded()
    let lease
    try {
      lease = admission.acquireLease({
        scope: 'store_persistence',
        label: options?.key || id || 'write',
        kind: 'write',
        token: leaseOrToken,
      })
    } catch (error) {
      return Promise.reject(error)
    }
    const entry = { ...options }
    pending.set(entry.key, entry)
    saveStatus.value = 'saving'
    inFlightWrites += 1
    const result = chain.then(async () => {
      try {
        await driver.set(entry, lease)
        if (pending.get(entry.key) === entry) pending.delete(entry.key)
        if (!pending.size) { saveStatus.value = 'saved'; saveError.value = '' }
      } catch (error) {
        saveStatus.value = 'error'
        saveError.value = '保存失败，最新修改仍在当前应用中，请重试保存，成功前请勿关闭应用'
        throw error
      } finally {
        inFlightWrites = Math.max(0, inFlightWrites - 1)
        lease.release()
      }
    })
    chain = result.catch(() => {})
    return result
  }

  const flushInternal = async (drainToken = null) => {
    assertLoaded()
    await chain
    if (pending.size) {
      // Snapshot the latest values, including edits made while a previous write failed.
      for (const entry of [...pending.values()]) await write(entry, drainToken)
    }
    await chain
    if (pending.size) throw new Error(saveError.value || '数据尚未保存')
  }

  const flush = () => flushInternal(null)

  const drainHookId = id || `storePersistence:${++persistenceInstanceSeq}`
  const unregisterDrainHook = admission.registerDrainHook(drainHookId, async drainToken => {
    if (!isDataLoaded.value) return
    if (!pending.size && inFlightWrites === 0) {
      await chain
      if (!pending.size) return
    }
    await flushInternal(drainToken)
  })
  if (getCurrentScope()) {
    onScopeDispose(unregisterDrainHook)
  }

  const load = (read, commit, afterLoad = async () => {}) => {
    if (loading) return loading
    loading = (async () => {
      if (pending.size || inFlightWrites > 0) await flush() // Never replace an unsaved draft with an older disk value.
      loadStatus.value = 'loading'; loadError.value = ''; isDataLoaded.value = false
      let value
      try { value = await read() }
      catch {
        loadStatus.value = 'error'; loadError.value = '读取失败，原数据已保留，请重试读取'
        return false
      }
      commit(value)
      isDataLoaded.value = true; loadStatus.value = 'ready'
      try { if (!restoreState.blocked && admission.isOpen()) await afterLoad() } catch { /* write() retains the failed value and visible status */ }
      return true
    })().finally(() => { loading = null })
    return loading
  }

  const expose = { loadStatus, loadError, saveStatus, saveError, flush, retrySave: flush }
  return {
    load,
    assertReady,
    assertLoaded,
    canAutosave,
    write,
    dispose: unregisterDrainHook,
    expose,
    storage: { get: options => driver.get(options), set: write }
  }
}

export function parseStoredJson(value, fallback, kind = 'array') {
  if (value == null) return fallback
  const parsed = JSON.parse(value)
  const object = item => item && typeof item === 'object' && !Array.isArray(item)
  const valid = kind === 'records' ? Array.isArray(parsed) && parsed.every(object)
    : kind === 'array' ? Array.isArray(parsed) : object(parsed)
  if (!valid) throw new Error('INVALID_STORED_DATA')
  return parsed
}
