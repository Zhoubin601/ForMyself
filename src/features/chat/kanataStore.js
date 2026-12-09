// @ts-check
import { computed, readonly, ref, shallowRef } from 'vue'
import { defineStore } from 'pinia'
import { assertOrdinaryWriteAllowed, restoreState } from '../../platform/storage/restoreState.js'
import { writerAdmission } from '../../platform/storage/writerAdmission.js'
import { createEmptyKanataData } from './domain/kanataCore.js'
import { instantiateWorldPreset } from './domain/presetCore.js'
import { isKanataInitializationAllowed } from './domain/initializationGate.js'
import { validateKanataData, assertKanataData } from './domain/kanataValidation.js'
import { createKanataRepository } from './storage/kanataRepository.js'
import { createMessageArchiveRepository } from './storage/messageArchiveRepository.js'
import { planMessageArchive, messageOrder } from './storage/messageArchiveCore.js'
import {mapInBatches} from '../../shared/async/mapInBatches.js'
import {kanataRestoreDraft} from './domain/kanataOwnedImage.js'
import { sha256Text } from '../../shared/crypto/sha256Text.js'

/** @typedef {import('./domain/kanataTypes').KanataData} KanataData */
/** @typedef {ReturnType<typeof createKanataRepository>} KanataRepository */
/** @param {string} code */
const failure = (code) => Object.assign(new Error(code), { code })
/** @param {unknown} error @param {string} fallback */
const safeErrorCode = (error, fallback) => {
  const code = error && typeof error === 'object' && 'code' in error ? error.code : undefined
  return typeof code === 'string' && /^[A-Z][A-Z0-9_]*$/.test(code) ? code : fallback
}

/**
 * Session-owned plaintext facade. The repository retains only ciphertext between operations.
 * Initialization is an internal composition capability; production must supply a guard backed by
 * the protected cleanup coordinator, never a page-only flag.
 * @param {KanataRepository} repository
 * @param {string} [id]
 * @param {{ userId?: string, canInitialize?: () => boolean, archives?: ReturnType<typeof createMessageArchiveRepository> }} [options]
 */
export function createKanataStore(repository, id = 'kanata', { userId = 'user-local', canInitialize = () => false, archives = repository.archives ?? createMessageArchiveRepository() } = {}) {
  return defineStore(id, () => {
    /** @type {import('vue').ShallowRef<KanataData | null>} */
    const data = shallowRef(null)
    const isDataLoaded = ref(false)
    const loadStatus = ref('idle')
    const loadError = ref('')
    const saveStatus = ref('saved')
    const saveError = ref('')
    const hasPendingSave = ref(false)
    const needsInitialization = ref(false)
    const recoveredFromBackup = ref(false)
    const snapshot = computed(() => data.value === null ? null : readonly(data.value))
    let password = ''
    let revision = 0
    let persistenceSuspended = false
    let reencrypting = false
    let reencryptRecoveryRequired = false
    let writeError = ''
    let activeWrites = 0
    let archiveBusy = false
    let dataGeneration = 0
    const archiveError = ref('')
    /** @type {KanataData | null} */
    let preparedBackup = null
    /** @type {import('./domain/kanataTypes').MessageArchiveDescriptor[]} */
    let retiredArchives = []
    /** @type {string[]} */
    let stagedRotationArchiveKeys = []
    /** @type {Promise<boolean> | null} */
    let loading = null
    let releasing = Promise.resolve()
    /** @param {unknown} error */
    const noteArchiveFailure = error => {
      const code = safeErrorCode(error, 'KANATA_ARCHIVE_READ_FAILED')
      if (['KANATA_ARCHIVE_READ_FAILED','KANATA_ARCHIVE_VERIFY_FAILED','KANATA_ARCHIVE_DECRYPT_FAILED','KANATA_ARCHIVE_INDEX_MISMATCH','KANATA_ARCHIVE_INVALID','UNSUPPORTED_KANATA_ARCHIVE_VERSION','SHA256_PLATFORM_FAILED'].includes(code)) archiveError.value = code
    }

    const syncPersistence = () => {
      const state = repository.getState()
      hasPendingSave.value = state.hasPendingSave || activeWrites > 0
      saveError.value = state.saveError || writeError || (reencryptRecoveryRequired ? 'KANATA_REENCRYPT_RECOVERY_REQUIRED' : '')
      saveStatus.value = saveError.value ? 'error' : hasPendingSave.value ? 'saving' : 'saved'
    }
    const assertLoaded = () => {
      if (!isDataLoaded.value || data.value === null || !password) throw failure('KANATA_NOT_LOADED')
    }
    const assertReady = () => {
      assertLoaded()
      assertOrdinaryWriteAllowed()
      if (persistenceSuspended) throw failure('KANATA_PERSISTENCE_SUSPENDED')
      if (reencrypting) throw failure('KANATA_REENCRYPT_IN_PROGRESS')
      if (reencryptRecoveryRequired) throw failure('KANATA_REENCRYPT_RECOVERY_REQUIRED')
      if (archiveBusy) throw failure('KANATA_ARCHIVE_BUSY')
      if (archiveError.value) throw failure(archiveError.value)
    }
    /** @param {KanataData} value */
    const commitDraft = value => {
      data.value = value
      ++dataGeneration
      preparedBackup = null
      needsInitialization.value = value.worlds.length === 0
    }
    /** Encrypt before any asynchronous wait; never capture the password in deferred work.
     * @param {KanataData} value
     * @param {unknown} [leaseOrToken]
     */
    const persist = (value, leaseOrToken = null) => {
      activeWrites += 1
      hasPendingSave.value = true
      saveStatus.value = 'saving'
      let task
      try { task = repository.write(value, password, leaseOrToken) }
      catch (error) { task = Promise.reject(error) }
      return Promise.resolve(task).then(() => {
        writeError = ''
      }).catch(error => {
        writeError = safeErrorCode(error, 'KANATA_SAVE_FAILED')
        saveError.value = writeError
        throw error
      }).finally(() => {
        activeWrites -= 1
        syncPersistence()
        if (saveError.value) saveStatus.value = 'error'
      })
    }

    /** Successful read+validation only; a missing namespace is not permission to seed or write.
     * @param {string} nextPassword
     * @returns {Promise<boolean>}
     */
    const load = nextPassword => {
      if (loading) return loading
      const session = ++revision
      isDataLoaded.value = false
      loadStatus.value = 'loading'
      loadError.value = ''
      const task = (async () => {
        try {
          if (typeof nextPassword !== 'string' || !nextPassword) throw failure('KANATA_PASSWORD_REQUIRED')
          await releasing
          // A reload must never replace an unsaved latest draft with older disk content.
          const persistence = repository.getState()
          if (persistence.loaded && !reencryptRecoveryRequired && (persistence.hasPendingSave || writeError)) {
            if (writeError && !persistence.hasPendingSave && data.value && password) await persist(validateKanataData(data.value))
            await repository.flush()
          }
          if (session !== revision) return false
          const result = await repository.read(nextPassword)
          if (session !== revision) return false
          const value = result.status === 'missing'
            ? createEmptyKanataData(userId)
            : validateKanataData(result.data)
          await archives.inspectAll(value.messageArchives ?? [])
          if (session !== revision) return false
          // A valid interrupted save is already authorized ciphertext, not a new seed.
          // Finish it only after the complete graph and archive metadata have passed.
          // Full-backup recovery owns its own flush while its global barrier is raised.
          if (repository.getState().hasPendingSave && !restoreState.blocked && !restoreState.busy) {
            await repository.flush()
            if (session !== revision) return false
            if (repository.getState().hasPendingSave || repository.getState().saveError) throw failure('KANATA_PENDING_RECOVERY')
          }
          password = nextPassword
          commitDraft(value)
          recoveredFromBackup.value = result.recovered
          persistenceSuspended = false
          reencryptRecoveryRequired = false
          writeError = ''
          archiveError.value = ''
          isDataLoaded.value = true
          loadStatus.value = 'ready'
          syncPersistence()
          return true
        } catch (error) {
          if (session !== revision) return false
          password = ''
          data.value = null
          isDataLoaded.value = false
          loadStatus.value = 'error'
          loadError.value = safeErrorCode(error, 'KANATA_READ_FAILED')
          syncPersistence()
          return false
        }
      })()
      loading = task
      task.finally(() => { if (loading === task) loading = null }).catch(() => {})
      return task
    }

    /** All ordinary mutation goes through a detached, validated draft.
     * @param {(draft: KanataData) => void} change
     * @returns {Promise<KanataData>}
     */
    const update = async change => {
      assertReady()
      if (needsInitialization.value) throw failure('KANATA_INITIALIZATION_REQUIRED')
      if (typeof change !== 'function') throw failure('KANATA_MUTATOR_REQUIRED')
      const draft = validateKanataData(data.value)
      const outcome = /** @type {unknown} */(change(draft))
      if (outcome && typeof outcome === 'object' && 'then' in outcome) {
        // A rejected async callback must not become an unhandled rejection after we refuse it.
        void Promise.resolve(outcome).catch(() => {})
        throw failure('KANATA_ASYNC_MUTATOR')
      }
      const value = validateKanataData(draft)
      commitDraft(value)
      await persist(value)
      return validateKanataData(value)
    }
    /** Only the protected cleanup runtime may authorize the first seed.
     * @param {import('./domain/kanataTypes').WorldPreset} preset
     * @param {import('./domain/kanataTypes').SeedOptions} seedOptions
     * @returns {Promise<KanataData>}
     */
    const initializePreset = async (preset, seedOptions) => {
      assertReady()
      if (canInitialize() !== true) throw failure('KANATA_CLEANUP_REQUIRED')
      const value = instantiateWorldPreset(/** @type {KanataData} */(data.value), preset, seedOptions)
      // Re-entering after a saved initialization must not schedule another whole-file write.
      if (JSON.stringify(value) === JSON.stringify(data.value) && !needsInitialization.value) {
        await flush()
        return value
      }
      commitDraft(value)
      await persist(value)
      return validateKanataData(value)
    }

    /** Internal only: actual full-backup coordinator supplies its lease and write barrier.
     * Ordinary callers must use update(), not a recovering flag.
     * @param {unknown} input
     */
    const restoreSnapshot = async input => {
      assertLoaded()
      if (persistenceSuspended) throw failure('KANATA_PERSISTENCE_SUSPENDED')
      if (reencrypting) throw failure('KANATA_REENCRYPT_IN_PROGRESS')
      if (reencryptRecoveryRequired) throw failure('KANATA_REENCRYPT_RECOVERY_REQUIRED')
      if (archiveBusy) throw failure('KANATA_ARCHIVE_BUSY')
      const value = kanataRestoreDraft(input)
      if (value.messageArchives?.length) throw failure('KANATA_ARCHIVE_BACKUP_NOT_HYDRATED')
      const owner=revision,captured=data.value
      const assertCurrent=()=>{assertLoaded();if(owner!==revision||captured!==data.value)throw failure('KANATA_ARCHIVE_SESSION_CHANGED')}
      archiveBusy=true
      try {
        // Large portable imports enter bounded files directly. Never encrypt a second giant monolith first.
        const counts=new Map()
        for(const message of value.messages)counts.set(message.conversationId,(counts.get(message.conversationId)||0)+1)
        for(const conversation of value.conversations)if((counts.get(conversation.id)||0)>1000){
          const scope={worldId:conversation.worldId,conversationId:conversation.id}
          const plan=planMessageArchive(value,{...scope,keepRecent:200})
          const pages=await mapInBatches(plan.pages,messages=>archives.write(messages,password,scope,assertCurrent))
          value.messages=plan.remaining
          if(pages.length){value.messageArchives=[...(value.messageArchives??[]),...pages];value.version=2}
        }
        assertCurrent()
        // `value` is the detached import draft. Page planning/writes do not share caller objects.
        const packed=assertKanataData(value)
        // Old files remain encrypted until successful rekey retires them. No deletion on restore.
        retiredArchives.push(...(captured?.messageArchives ?? []))
        commitDraft(packed)
        await persist(packed)
        archiveError.value = ''
        return validateKanataData(packed)
      } finally {archiveBusy=false}
    }

    /** @param {unknown} [leaseOrToken] */
    const flush = async (leaseOrToken = null) => {
      assertLoaded()
      if (persistenceSuspended) throw failure('KANATA_PERSISTENCE_SUSPENDED')
      if (reencryptRecoveryRequired) throw failure('KANATA_REENCRYPT_RECOVERY_REQUIRED')
      try {
        if (writeError && !repository.getState().hasPendingSave) await persist(validateKanataData(data.value), leaseOrToken)
        await repository.flush(leaseOrToken)
        writeError = ''
      }
      catch (error) {
        syncPersistence()
        saveError.value ||= safeErrorCode(error, 'KANATA_SAVE_FAILED')
        saveStatus.value = 'error'
        throw error
      }
      syncPersistence()
    }
    const release = () => {
      const unqueuedSaveFailure = Boolean(writeError && !repository.getState().hasPendingSave)
      revision += 1
      loading = null
      password = ''
      data.value = null
      preparedBackup = null
      archiveError.value = ''
      isDataLoaded.value = false
      loadStatus.value = 'idle'
      loadError.value = ''
      needsInitialization.value = false
      recoveredFromBackup.value = false
      // release() invalidates a repository read before returning its awaitable work.
      const task = repository.release().then(() => {
        if (unqueuedSaveFailure) throw failure('KANATA_PENDING_SAVE')
      })
      releasing = task.catch(() => {})
      return task.finally(syncPersistence)
    }
    /** This internal capability intentionally permits compensation after an earlier failed reencrypt.
     * @param {string} nextPassword
     */
    const reencrypt = async nextPassword => {
      assertLoaded()
      if (persistenceSuspended) throw failure('KANATA_PERSISTENCE_SUSPENDED')
      if (reencrypting) throw failure('KANATA_REENCRYPT_IN_PROGRESS')
      if (archiveBusy) throw failure('KANATA_ARCHIVE_BUSY')
      if (typeof nextPassword !== 'string' || !nextPassword) throw failure('KANATA_PASSWORD_REQUIRED')
      const session = revision
      reencrypting = true
      saveStatus.value = 'saving'
      try {
        const captured = data.value
        const previousPages = [...(captured?.messageArchives ?? []), ...retiredArchives]
        const assertCurrent = () => {
          assertLoaded()
          if (session !== revision || captured !== data.value) throw failure('KANATA_ARCHIVE_SESSION_CHANGED')
        }
        const value = validateKanataData(captured)
        // Copy-on-write page rekey: retain all old files until both canonical copies reference verified new pages.
        const nextPages = await mapInBatches(value.messageArchives ?? [],page=>archives.reencrypt(page,password,nextPassword,page,assertCurrent))
        if (value.messageArchives) value.messageArchives = nextPages
        assertCurrent()
        await repository.reencrypt(value, nextPassword)
        if (session === revision) {
          commitDraft(value)
          password = nextPassword
          const currentKeys=new Set(nextPages.map(page=>page.key))
          retiredArchives = previousPages.filter(page=>!currentKeys.has(page.key))
          await archives.retire(retiredArchives)
          // Also retire verified-unreferenced files left by an interrupted conversion or an older restore.
          await repository.retireArchives?.(nextPages.map(page=>page.key))
          retiredArchives = []
          reencryptRecoveryRequired = false
          writeError = ''
        } else throw failure('KANATA_ARCHIVE_SESSION_CHANGED')
      } catch (error) {
        if (session === revision) reencryptRecoveryRequired = true
        throw error
      } finally {
        reencrypting = false
        syncPersistence()
      }
    }
    const hydrateSnapshot = async () => {
      assertLoaded()
      const owner = revision, captured = data.value
      const assertCurrent = () => {
        assertLoaded()
        if (owner !== revision || captured !== data.value) throw failure('KANATA_ARCHIVE_SESSION_CHANGED')
      }
      const value = validateKanataData(captured)
      try {
        const pages=await mapInBatches(value.messageArchives ?? [],descriptor=>archives.read(descriptor,password,descriptor,assertCurrent))
        for(const messages of pages)value.messages.push(...messages)
      } catch (error) { if(owner===revision)noteArchiveFailure(error);throw error }
      value.messages.sort(messageOrder)
      delete value.messageArchives
      value.version = 1
      assertCurrent()
      // The header was privately cloned, and read() returns detached verified page DTOs.
      return assertKanataData(value)
    }
    const prepareBackup = async () => {
      assertLoaded()
      if (!data.value?.messageArchives?.length) { preparedBackup = null; return }
      const owner = revision, captured = data.value
      const result = await hydrateSnapshot()
      assertLoaded()
      if (owner !== revision || captured !== data.value) throw failure('KANATA_ARCHIVE_SESSION_CHANGED')
      preparedBackup = result
    }
    const backupSnapshot = () => {
      assertLoaded()
      if (data.value?.messageArchives?.length && !preparedBackup) throw failure('KANATA_ARCHIVE_BACKUP_NOT_PREPARED')
      // Transfer ownership of the private prepared image, never of the live Store graph.
      const result = preparedBackup ? assertKanataData(preparedBackup) : validateKanataData(data.value)
      preparedBackup = null
      return result
    }
    /** Explicit conversion, protected by the same Store gates as every mutation.
     * @param {{worldId:string,conversationId:string,keepRecent?:number}} options
     */
    const archiveHistory = async options => {
      assertReady()
      if (needsInitialization.value) throw failure('KANATA_INITIALIZATION_REQUIRED')
      await flush()
      assertReady()
      const captured = data.value, owner = revision
      const assertCurrent = () => {
        assertLoaded()
        if (owner !== revision || captured !== data.value) throw failure('KANATA_ARCHIVE_SESSION_CHANGED')
        assertOrdinaryWriteAllowed()
        if (persistenceSuspended) throw failure('KANATA_PERSISTENCE_SUSPENDED')
      }
      const draft = validateKanataData(captured), plan = planMessageArchive(draft, options)
      if (draft.worlds.find(w=>w.id===options.worldId)?.archived) throw failure('KANATA_WORLD_ARCHIVED')
      if (!plan.archivedCount) return { archivedCount: 0, pages: 0 }
      archiveBusy = true
      try {
        const pages=await mapInBatches(plan.pages,messages=>archives.write(messages,password,options,assertCurrent))
        assertCurrent()
        draft.messages = plan.remaining
        draft.messageArchives = [...(draft.messageArchives ?? []), ...pages]
        draft.version = 2
        const value = validateKanataData(draft)
        commitDraft(value)
        await persist(value)
        return { archivedCount: plan.archivedCount, pages: pages.length }
      } finally { archiveBusy = false }
    }
    /** No unrequested historical bodies enter the snapshot or a retained cache.
     * @param {import('./domain/kanataTypes').MessageHistoryRequest} request
     */
    const readHistory = async request => {
      assertReady()
      const captured = data.value, owner = revision, generation = dataGeneration
      if (!captured?.conversations.some(c => c.id === request.conversationId && c.worldId === request.worldId)) throw failure('KANATA_ARCHIVE_SCOPE_DENIED')
      const text = request.text ?? '', cursor = request.cursor
      if (cursor && (cursor.worldId !== request.worldId || cursor.conversationId !== request.conversationId || cursor.text !== text || cursor.generation !== generation)) throw failure('KANATA_ARCHIVE_CURSOR_EXPIRED')
      const assertCurrent = () => {
        assertReady()
        if (owner !== revision || captured !== data.value) throw failure('KANATA_ARCHIVE_SESSION_CHANGED')
      }
      try {
        const result = await archives.query(captured.messageArchives ?? [], captured.messages, password, { ...request, text, before: cursor?.before ?? null }, assertCurrent)
        const last = result.messages.at(-1)
        return { ...result, cursor: result.hasMore && last ? { worldId:request.worldId, conversationId:request.conversationId, text, generation, before:{id:last.id,createdAt:last.createdAt} } : null }
      } catch (error) {
        if (owner === revision) noteArchiveFailure(error)
        throw error
      }
    }
    /** Restore one complete archive page to the active graph before a revision/deletion.
     * The old encrypted file stays available to the previous canonical backup.
     * @param {{worldId:string,conversationId:string,messageId:string}} request
     */
    const activateHistoryMessage = async request => {
      assertReady()
      const captured = data.value, owner = revision
      if (!captured?.worlds.some(w=>w.id===request.worldId&&!w.archived)) throw failure('KANATA_ARCHIVE_SCOPE_DENIED')
      const page=captured.messageArchives?.find(p=>p.worldId===request.worldId&&p.conversationId===request.conversationId&&p.messages.some(m=>m.id===request.messageId))
      if (!page) {
        if (!captured.messages.some(m=>m.id===request.messageId&&m.worldId===request.worldId&&m.conversationId===request.conversationId)) throw failure('KANATA_ARCHIVE_SCOPE_DENIED')
        return
      }
      const assertCurrent=()=>{assertReady();if(owner!==revision||captured!==data.value)throw failure('KANATA_ARCHIVE_SESSION_CHANGED')}
      let messages
      try { messages=await archives.read(page,password,request,assertCurrent) }
      catch (error) {if(owner===revision)noteArchiveFailure(error);throw error}
      assertCurrent()
      const draft=validateKanataData(captured)
      draft.messages.push(...messages);draft.messages.sort(messageOrder)
      draft.messageArchives=draft.messageArchives?.filter(p=>p.key!==page.key)
      if (!draft.messageArchives?.length) {delete draft.messageArchives;draft.version=1}
      const value=validateKanataData(draft)
      retiredArchives.push(page)
      commitDraft(value)
      await persist(value)
    }
    const suspendPersistence = () => {
      persistenceSuspended = true
      loadError.value = 'KANATA_PERSISTENCE_SUSPENDED'
    }

    /** Compute deterministic business identity summary for worlds, conversations, active messages, and archive pages.
     * @param {KanataData} value
     */
    const summarizeKanataIdentity = value => {
      const worldIds = value.worlds.map(w => w.id).sort()
      const conversationIds = value.conversations.map(c => c.id).sort()
      const messageIds = value.messages.map(m => `${m.id}:${m.revision}`).sort()
      const archivePageSummaries = (value.messageArchives ?? []).map(p => ({
        worldId: p.worldId,
        conversationId: p.conversationId,
        messageIds: p.messages.map(m => `${m.id}:${m.revision}`),
      }))
      return {
        worldCount: worldIds.length,
        conversationCount: conversationIds.length,
        activeMessageCount: messageIds.length,
        archivePageCount: archivePageSummaries.length,
        archivedMessageCount: archivePageSummaries.reduce((acc, p) => acc + p.messageIds.length, 0),
        identityDigest: sha256Text(JSON.stringify({
          worldIds,
          conversationIds,
          messageIds,
          archivePageSummaries,
        })),
      }
    }

    /** @param {'previous' | 'target'} direction @param {any} slot */
    const resolveVerifiedChatBinding = (direction, slot) => {
      if (direction !== 'target' && direction !== 'previous') {
        throw failure('KANATA_ROTATION_DIRECTION_INVALID')
      }
      if (!slot || typeof slot !== 'object' || slot.metadata?.nativeRecoveryPlaceholder) {
        throw failure('KANATA_ROTATION_BINDING_MISSING')
      }
      const meta = slot.metadata && typeof slot.metadata === 'object' ? slot.metadata : null
      if (!meta) {
        throw failure('KANATA_ROTATION_BINDING_MISSING')
      }
      const hasHeader = direction === 'target'
        ? (typeof meta.hasTargetHeader === 'boolean' ? meta.hasTargetHeader : Boolean(slot.targetDigest))
        : (typeof meta.hasPreviousHeader === 'boolean' ? meta.hasPreviousHeader : Boolean(slot.previousDigest))
      const expectedDigest = direction === 'target' ? (slot.targetDigest || '') : (slot.previousDigest || '')
      const expectedIdentityDigest = direction === 'target'
        ? (meta.targetIdentityDigest || meta.identityDigest || '')
        : (meta.previousIdentityDigest || meta.identityDigest || '')
      const expectedKeys = direction === 'target' ? meta.targetArchiveKeys : meta.previousArchiveKeys

      if (hasHeader) {
        if (typeof expectedDigest !== 'string' || !expectedDigest) {
          throw failure(direction === 'target' ? 'KANATA_TARGET_DIGEST_REQUIRED' : 'KANATA_PREVIOUS_DIGEST_REQUIRED')
        }
        if (typeof expectedIdentityDigest !== 'string' || !expectedIdentityDigest) {
          throw failure(direction === 'target' ? 'KANATA_TARGET_IDENTITY_REQUIRED' : 'KANATA_PREVIOUS_IDENTITY_REQUIRED')
        }
        if (!Array.isArray(expectedKeys)) {
          throw failure('KANATA_ARCHIVE_KEYSET_REQUIRED')
        }
      } else if (expectedDigest || expectedIdentityDigest || (Array.isArray(expectedKeys) && expectedKeys.length > 0)) {
        throw failure('KANATA_ROTATION_BINDING_CORRUPT')
      }
      return {
        hasHeader,
        expectedDigest,
        expectedIdentityDigest,
        expectedKeys: expectedKeys ?? [],
      }
    }

    /** @param {Array<{ key: string }>} activeDescriptors @param {string[]} expectedKeys */
    const verifyKanataArchiveKeySet = (activeDescriptors, expectedKeys) => {
      const activeKeys = (activeDescriptors ?? []).map(page => page.key)
      const activeSet = new Set(activeKeys)
      const expectedSet = new Set(expectedKeys)
      if (activeKeys.length !== expectedKeys.length
        || activeSet.size !== expectedSet.size
        || [...expectedSet].some(k => !activeSet.has(k))) {
        throw failure('KANATA_ARCHIVE_KEYSET_MISMATCH')
      }
      return activeKeys
    }

    /** @param {{ currentPassword?: string }} [params] */
    const capturePreGateRotationBinding = async ({ currentPassword } = {}) => {
      if (typeof currentPassword !== 'string' || !currentPassword) {
        throw failure('KANATA_PASSWORD_REQUIRED')
      }
      if (typeof repository.readPrimaryStrict !== 'function') {
        throw failure('KANATA_ROTATION_UNSUPPORTED')
      }
      const primary = await repository.readPrimaryStrict(currentPassword)
      if (!primary.exists || !primary.data) {
        const hasCanonical = typeof repository.hasAnyCanonicalCopy === 'function'
          ? await repository.hasAnyCanonicalCopy()
          : false
        const hasArchiveFiles = typeof archives.hasAnyFiles === 'function'
          ? await archives.hasAnyFiles()
          : false
        if (hasCanonical || hasArchiveFiles) {
          throw failure('KANATA_PRIMARY_HEADER_MISSING')
        }
        return {
          participantId: 'chat',
          previousSlot: 'kanata',
          targetSlot: '',
          previousDigest: '',
          targetDigest: '',
          metadata: {
            hasPreviousHeader: false,
            hasTargetHeader: false,
            identityDigest: '',
            previousIdentityDigest: '',
            targetIdentityDigest: '',
            previousArchiveKeys: [],
            targetArchiveKeys: [],
          },
        }
      }
      const verified = validateKanataData(primary.data)
      const identity = summarizeKanataIdentity(verified)
      return {
        participantId: 'chat',
        previousSlot: 'kanata',
        targetSlot: '',
        previousDigest: primary.digest,
        targetDigest: '',
        metadata: {
          hasPreviousHeader: true,
          hasTargetHeader: false,
          identityDigest: identity.identityDigest,
          previousIdentityDigest: identity.identityDigest,
          targetIdentityDigest: '',
          previousArchiveKeys: (verified.messageArchives ?? []).map(page => page.key),
          targetArchiveKeys: [],
        },
      }
    }

    /**
     * M6-04 dual-slot Kanata Chat + historical archive pages preparation:
     * - Copy-on-write reencrypts every historical archive page with newPassword into new hash-named files.
     * - Independently reads back every target archive page with newPassword to verify content & index.
     * - Encrypts target header referencing target archive pages into KANATA_ROTATION_TARGET_PATH & reads back.
     * - Preserves original primary header and all previous archive pages untouched until post-FINALIZED cleanup.
     * @param {{ currentPassword: string, newPassword: string, lease?: unknown }} params
     */
    const preparePasswordRotation = async ({ currentPassword, newPassword, lease = null }) => {
      assertLoaded()
      if (persistenceSuspended) throw failure('KANATA_PERSISTENCE_SUSPENDED')
      if (reencrypting) throw failure('KANATA_REENCRYPT_IN_PROGRESS')
      if (archiveBusy) throw failure('KANATA_ARCHIVE_BUSY')
      if (typeof currentPassword !== 'string' || !currentPassword || typeof newPassword !== 'string' || !newPassword) {
        throw failure('KANATA_PASSWORD_REQUIRED')
      }
      const session = revision
      reencrypting = true
      saveStatus.value = 'saving'
      try {
        await flush(lease)
        const captured = data.value
        if (!captured) throw failure('KANATA_NOT_LOADED')
        const assertCurrent = () => {
          assertLoaded()
          if (session !== revision || captured !== data.value) throw failure('KANATA_ARCHIVE_SESSION_CHANGED')
        }
        const value = validateKanataData(captured)
        const expectedIdentity = summarizeKanataIdentity(value)
        const previousArchiveKeys = (value.messageArchives ?? []).map(page => page.key)

        // Verify previous primary file (if present) and previous archive pages remain readable with currentPassword.
        if (typeof repository.readPrimaryStrict === 'function') {
          const prevPrimary = await repository.readPrimaryStrict(currentPassword)
          if (prevPrimary.exists && prevPrimary.data) {
            const prevId = summarizeKanataIdentity(prevPrimary.data)
            if (prevId.identityDigest !== expectedIdentity.identityDigest) {
              throw failure('KANATA_PREVIOUS_IDENTITY_MISMATCH')
            }
          }
        }

        // Copy-on-write rekey every archive page without touching or deleting old page files,
        // fenced under writerAdmission.withBatchLease and tracking every written target page key immediately.
        stagedRotationArchiveKeys = []
        const prevKeySet = new Set(previousArchiveKeys)
        const nextPages = await writerAdmission.withBatchLease(
          { scope: 'kanata', label: 'preparePasswordRotationArchives', token: lease },
          async () => mapInBatches(
            value.messageArchives ?? [],
            async page => {
              const nextPage = await archives.reencrypt(page, currentPassword, newPassword, page, assertCurrent)
              if (!prevKeySet.has(nextPage.key)) stagedRotationArchiveKeys.push(nextPage.key)
              return nextPage
            },
            8,
          ),
        )
        // Independently read back every newly created target archive page with newPassword and verify digest.
        const targetArchiveContentDigests = await mapInBatches(
          nextPages,
          async nextPage => {
            const decodedMessages = await archives.read(nextPage, newPassword, nextPage, assertCurrent)
            return sha256Text(JSON.stringify(decodedMessages))
          },
          8,
        )

        if (value.messageArchives) value.messageArchives = nextPages
        assertCurrent()

        if (typeof repository.writeRotationTarget !== 'function' || typeof repository.readRotationTarget !== 'function') {
          throw failure('KANATA_ROTATION_UNSUPPORTED')
        }
        const written = await repository.writeRotationTarget(value, newPassword, lease)
        const readBack = await repository.readRotationTarget(newPassword)
        if (!readBack.exists || !readBack.data || readBack.digest !== written.targetDigest) {
          throw failure('KANATA_ROTATION_TARGET_VERIFY_FAILED')
        }
        const targetIdentity = summarizeKanataIdentity(readBack.data)
        if (targetIdentity.identityDigest !== expectedIdentity.identityDigest) {
          throw failure('KANATA_ROTATION_TARGET_IDENTITY_MISMATCH')
        }
        const targetArchiveKeys = nextPages.map(page => page.key)
        return {
          participantId: 'chat',
          previousSlot: written.previousSlot,
          targetSlot: written.targetSlot,
          previousDigest: written.previousDigest,
          targetDigest: written.targetDigest,
          metadata: {
            hasPreviousHeader: Boolean(written.previousDigest),
            hasTargetHeader: Boolean(written.targetDigest),
            identityDigest: expectedIdentity.identityDigest,
            previousIdentityDigest: expectedIdentity.identityDigest,
            targetIdentityDigest: targetIdentity.identityDigest,
            worldCount: expectedIdentity.worldCount,
            conversationCount: expectedIdentity.conversationCount,
            activeMessageCount: expectedIdentity.activeMessageCount,
            archivePageCount: expectedIdentity.archivePageCount,
            archivedMessageCount: expectedIdentity.archivedMessageCount,
            previousArchiveKeys,
            targetArchiveKeys,
            archiveContentDigest: sha256Text(JSON.stringify(targetArchiveContentDigests)),
          },
        }
      } finally {
        reencrypting = false
        syncPersistence()
      }
    }

    /** @param {{ newPassword: string, slot?: any }} params */
    const verifyPasswordRotationTarget = async ({ newPassword, slot = null }) => {
      if (typeof repository.readRotationTarget !== 'function') throw failure('KANATA_ROTATION_UNSUPPORTED')
      const binding = resolveVerifiedChatBinding('target', slot)
      if (!binding.hasHeader) throw failure('KANATA_ROTATION_TARGET_MISSING')
      const readBack = await repository.readRotationTarget(newPassword)
      if (!readBack.exists || !readBack.data) throw failure('KANATA_ROTATION_TARGET_MISSING')
      if (readBack.digest !== binding.expectedDigest) {
        throw failure('KANATA_ROTATION_TARGET_DIGEST_MISMATCH')
      }
      const targetIdentity = summarizeKanataIdentity(readBack.data)
      if (targetIdentity.identityDigest !== binding.expectedIdentityDigest) {
        throw failure('KANATA_ROTATION_TARGET_IDENTITY_MISMATCH')
      }
      verifyKanataArchiveKeySet(readBack.data.messageArchives ?? [], binding.expectedKeys)
      // Independently verify every referenced historical archive page with newPassword.
      await mapInBatches(
        readBack.data.messageArchives ?? [],
        page => archives.read(page, newPassword, page),
        8,
      )
    }

    /** Post-DECISION(target) idempotent promotion (works in-session and on cold-start recovery).
     * @param {{ newPassword: string, slot?: any, lease?: unknown }} params
     */
    const commitPasswordRotation = async ({ newPassword, slot = null, lease = null }) => {
      if (typeof repository.commitRotationTarget !== 'function') throw failure('KANATA_ROTATION_UNSUPPORTED')
      const binding = resolveVerifiedChatBinding('target', slot)
      if (!binding.hasHeader) throw failure('KANATA_ACTIVE_TARGET_MISSING')
      const committed = await repository.commitRotationTarget(newPassword, binding.expectedDigest, lease)
      const targetIdentity = summarizeKanataIdentity(committed.data)
      if (targetIdentity.identityDigest !== binding.expectedIdentityDigest) {
        throw failure('KANATA_ROTATION_COMMIT_IDENTITY_MISMATCH')
      }
      verifyKanataArchiveKeySet(committed.data.messageArchives ?? [], binding.expectedKeys)
      // Verify every archive page referenced by committed target header is readable with newPassword.
      await mapInBatches(
        committed.data.messageArchives ?? [],
        page => archives.read(page, newPassword, page),
        8,
      )
      if (isDataLoaded.value) {
        commitDraft(committed.data)
        password = newPassword
        reencryptRecoveryRequired = false
        writeError = ''
        syncPersistence()
      }
      return {
        committed: true,
        alreadyActive: committed.alreadyActive,
        archivePageCount: (committed.data.messageArchives ?? []).length,
      }
    }

    /** @param {{ newPassword: string, slot?: any }} params */
    const verifyActivePasswordRotationTarget = async ({ newPassword, slot = null }) => {
      if (typeof repository.readPrimaryStrict !== 'function') throw failure('KANATA_ROTATION_UNSUPPORTED')
      const binding = resolveVerifiedChatBinding('target', slot)
      if (!binding.hasHeader) throw failure('KANATA_ACTIVE_TARGET_MISSING')
      const primary = await repository.readPrimaryStrict(newPassword)
      if (!primary.exists || !primary.data) throw failure('KANATA_ACTIVE_TARGET_MISSING')
      if (primary.digest !== binding.expectedDigest) {
        throw failure('KANATA_ACTIVE_TARGET_DIGEST_MISMATCH')
      }
      const actualId = summarizeKanataIdentity(primary.data)
      if (actualId.identityDigest !== binding.expectedIdentityDigest) {
        throw failure('KANATA_ACTIVE_TARGET_IDENTITY_MISMATCH')
      }
      verifyKanataArchiveKeySet(primary.data.messageArchives ?? [], binding.expectedKeys)
      await mapInBatches(
        primary.data.messageArchives ?? [],
        page => archives.read(page, newPassword, page),
        8,
      )
    }

    /** Pre-DECISION rollback: verify previous primary & previous archive pages remain readable with currentPassword.
     * Preserves target header & target archive pages intact until FINALIZED(previous) cleanup so ROLLBACK_FAILED retains dual-slot materials.
     * @param {{ currentPassword: string, slot?: any, lease?: unknown }} params
     */
    const rollbackPasswordRotation = async ({ currentPassword, slot = null, lease = null }) => (
      writerAdmission.withBatchLease(
        { scope: 'kanata', label: 'rollbackPasswordRotation', token: lease },
        async () => {
          if (typeof repository.readPrimaryStrict !== 'function') throw failure('KANATA_ROTATION_UNSUPPORTED')
          const binding = resolveVerifiedChatBinding('previous', slot)
          const prevPrimary = await repository.readPrimaryStrict(currentPassword)
          if (!prevPrimary.exists || !prevPrimary.data) {
            const hasCanonical = typeof repository.hasAnyCanonicalCopy === 'function'
              ? await repository.hasAnyCanonicalCopy()
              : false
            const hasArchiveFiles = typeof archives.hasAnyFiles === 'function'
              ? await archives.hasAnyFiles()
              : false
            if (binding.hasHeader || hasCanonical || hasArchiveFiles) {
              throw failure('KANATA_PRIMARY_HEADER_MISSING')
            }
            return
          }
          if (!binding.hasHeader) {
            throw failure('KANATA_PREVIOUS_DIGEST_MISMATCH')
          }
          if (prevPrimary.digest !== binding.expectedDigest) {
            throw failure('KANATA_PREVIOUS_DIGEST_MISMATCH')
          }
          const prevId = summarizeKanataIdentity(prevPrimary.data)
          if (prevId.identityDigest !== binding.expectedIdentityDigest) {
            throw failure('KANATA_PREVIOUS_IDENTITY_MISMATCH')
          }
          verifyKanataArchiveKeySet(prevPrimary.data.messageArchives ?? [], binding.expectedKeys)
          await mapInBatches(
            prevPrimary.data.messageArchives ?? [],
            page => archives.read(page, currentPassword, page),
            8,
          )
        },
      )
    )

    /** Post-FINALIZED idempotent retirement of superseded slots and archive pages.
     * Fail-Closed whenever expected header digest, identity digest, or archive keyset binding is missing or mismatched.
     * @param {{ direction?: 'previous' | 'target', slot?: any, password?: string, newPassword?: string, currentPassword?: string, lease?: unknown }} [params]
     */
    const cleanupPasswordRotation = async ({
      direction = 'target',
      slot = null,
      password: verifiedPassword = '',
      newPassword = '',
      currentPassword = '',
      lease = null,
    } = {}) => (
      writerAdmission.withBatchLease(
        { scope: 'kanata', label: 'cleanupPasswordRotation', token: lease },
        async activeLease => {
          if (typeof repository.readPrimaryStrict !== 'function') {
            throw failure('KANATA_ROTATION_UNSUPPORTED')
          }
          const binding = resolveVerifiedChatBinding(direction, slot)
          const sessionPassword = isDataLoaded.value ? password : ''
          const activePassword = direction === 'target'
            ? (verifiedPassword || newPassword || sessionPassword)
            : (verifiedPassword || currentPassword || sessionPassword)
          if (typeof activePassword !== 'string' || !activePassword) {
            throw failure('KANATA_CLEANUP_PASSWORD_REQUIRED')
          }

          const primary = await repository.readPrimaryStrict(activePassword)
          if (!primary.exists || !primary.data) {
            const hasCanonical = typeof repository.hasAnyCanonicalCopy === 'function'
              ? await repository.hasAnyCanonicalCopy()
              : false
            const hasArchiveFiles = typeof archives.hasAnyFiles === 'function'
              ? await archives.hasAnyFiles()
              : false
            if (binding.hasHeader || hasCanonical || hasArchiveFiles) {
              throw failure('KANATA_PRIMARY_HEADER_MISSING')
            }
            if (typeof repository.removeRotationTarget === 'function') {
              await repository.removeRotationTarget(activeLease)
            }
            retiredArchives = []
            stagedRotationArchiveKeys = []
            return
          }

          if (!binding.hasHeader) {
            throw failure(direction === 'target' ? 'KANATA_ACTIVE_TARGET_DIGEST_MISMATCH' : 'KANATA_PREVIOUS_DIGEST_MISMATCH')
          }
          const verifiedHeader = validateKanataData(primary.data)
          if (primary.digest !== binding.expectedDigest) {
            throw failure(direction === 'target' ? 'KANATA_ACTIVE_TARGET_DIGEST_MISMATCH' : 'KANATA_PREVIOUS_DIGEST_MISMATCH')
          }
          const actualIdentity = summarizeKanataIdentity(verifiedHeader)
          if (actualIdentity.identityDigest !== binding.expectedIdentityDigest) {
            throw failure(direction === 'target' ? 'KANATA_ACTIVE_TARGET_IDENTITY_MISMATCH' : 'KANATA_PREVIOUS_IDENTITY_MISMATCH')
          }

          const activeDescriptors = verifiedHeader.messageArchives ?? []
          const activeKeys = verifyKanataArchiveKeySet(activeDescriptors, binding.expectedKeys)

          // Inspect directory metadata and read/decrypt/verify every active archive page with activePassword
          // BEFORE retiring any old or unreferenced archive files.
          await archives.inspectAll(activeDescriptors)
          await mapInBatches(
            activeDescriptors,
            page => archives.read(page, activePassword, page),
            8,
          )

          await repository.retireArchives?.(activeKeys)
          if (typeof repository.removeRotationTarget === 'function') {
            await repository.removeRotationTarget(activeLease)
          }
          retiredArchives = []
          stagedRotationArchiveKeys = []
        },
      )
    )

    return {
      snapshot, isDataLoaded, loadStatus, loadError, saveStatus, saveError, hasPendingSave,
      needsInitialization, recoveredFromBackup, archiveError,
      load, loadChatData: load, initializePreset, update, restoreSnapshot, restoreChatData: restoreSnapshot,
      flush, retrySave: flush, release, reencrypt, suspendPersistence,
      capturePreGateRotationBinding, preparePasswordRotation, verifyPasswordRotationTarget, commitPasswordRotation,
      verifyActivePasswordRotationTarget, rollbackPasswordRotation, cleanupPasswordRotation,
      archiveHistory, readHistory, activateHistoryMessage, prepareBackup, backupSnapshot
    }
  })
}

export const useKanataStore = createKanataStore(createKanataRepository(), 'kanata', { canInitialize: isKanataInitializationAllowed })
