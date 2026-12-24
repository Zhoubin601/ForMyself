import { createKanataProtectedChatModule, confirmLegacyMigrationStorage } from './kanataP7ProtectedChatRuntime.js'
import { resolveKanataChatEntryIdentity } from '../platform/runtime/kanataEntryIdentity.js'

export function createProtectedModuleRegistry(modules, { allowsLegacyMigration = async () => true } = {}) {
  const byId = new Map()
  for (const module of modules) {
    if (!module.id || byId.has(module.id) || typeof module.resolve !== 'function' || typeof module.load !== 'function') throw new Error('INVALID_PROTECTED_MODULE')
    byId.set(module.id, module)
  }
  const ids = Object.freeze([...byId.keys()])
  return Object.freeze({ ids, allowsLegacyMigration, has: id => byId.has(id), async resolve(id) {
    const module = byId.get(id)
    if (!module) throw new Error('UNKNOWN_PROTECTED_MODULE')
    const store = await module.resolve()
    if (!store || typeof store !== 'object') throw new Error('INVALID_PROTECTED_RUNTIME')
    for (const method of ['release', 'reencrypt', 'suspendPersistence', 'flush']) {
      if (typeof store[method] !== 'function') throw new Error('INVALID_PROTECTED_RUNTIME')
    }
    return { id: module.id, store, load: password => module.load(store, password), release: () => store.release(),
      reencrypt: password => store.reencrypt(password), flush: () => store.flush(), suspendPersistence: () => store.suspendPersistence(),
      rotationParticipant: typeof store.preparePasswordRotation === 'function' && typeof store.commitPasswordRotation === 'function'
        ? {
            id: module.id,
            capturePreGateBinding: typeof store.capturePreGateRotationBinding === 'function' ? ctx => store.capturePreGateRotationBinding(ctx) : undefined,
            prepare: ctx => store.preparePasswordRotation(ctx),
            verifyTarget: typeof store.verifyPasswordRotationTarget === 'function' ? ctx => store.verifyPasswordRotationTarget(ctx) : undefined,
            commitTarget: ctx => store.commitPasswordRotation(ctx),
            verifyActiveTarget: typeof store.verifyActivePasswordRotationTarget === 'function' ? ctx => store.verifyActivePasswordRotationTarget(ctx) : undefined,
            rollbackPrepared: ctx => store.rollbackPasswordRotation(ctx),
            cleanupRetired: typeof store.cleanupPasswordRotation === 'function' ? ctx => store.cleanupPasswordRotation(ctx) : undefined,
          }
        : null,
      get isDataLoaded() { return store.isDataLoaded }, get loadError() { return store.loadError }, get saveError() { return store.saveError } }
  } })
}

export function createDefaultProtectedModules(options = {}) {
  const loadPasswordVaultStore = options.loadPasswordVaultStore || (async () => (await import('../stores/passwordVault.js')).usePasswordVaultStore())
  const registry = createProtectedModuleRegistry([
    { id: 'passwords', resolve: () => loadPasswordVaultStore(), load: (store, password) => store.loadRecords(password) },
    createKanataProtectedChatModule(options)
  ], {
    async allowsLegacyMigration() {
      try {
        return await confirmLegacyMigrationStorage(await (options.resolveEntryIdentity ?? resolveKanataChatEntryIdentity)(), options.readNativeRoute)
      } catch {
        return false
      }
    },
  })
  return Object.freeze({
    ...registry,
    // Only this registry knows how to replace its Kanata route; custom registries
    // keep their own explicitly supplied protected participants.
    withP7ChatRuntime: p7ChatRuntime => createDefaultProtectedModules({ ...options, p7ChatRuntime }),
  })
}

export const protectedModules = createDefaultProtectedModules()
