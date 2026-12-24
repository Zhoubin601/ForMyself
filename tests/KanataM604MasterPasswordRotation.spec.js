import { webcrypto } from 'node:crypto'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import CryptoJS from 'crypto-js'

const env = vi.hoisted(() => ({
  preferences: new Map(),
  files: new Map(),
  failPrefOnce: null,
  alwaysFailPref: null,
  failFileOnce: null,
  alwaysFailFile: null,
  failDeleteFile: null,
  failArchiveWriteAtCount: 0,
  archiveWriteCount: 0,
  isNative: false,
  packageId: 'com.yubin.formyself',
  biometricAvailable: false,
  biometricSaved: false,
  failBiometricStore: false,
  biometricPassword: '',
  biometricDeleteCalls: 0,
  biometricGetCalls: 0,
  getSecureCredentialsOverride: null,
  alerts: [],
  toasts: [],
}))

vi.mock('@capacitor/core', () => ({
  Capacitor: {
    isNativePlatform: () => env.isNative,
    getPlatform: () => (env.isNative ? 'android' : 'web'),
    isPluginAvailable: () => false,
  },
  registerPlugin: name => name === 'KanataRuntimeCapability' ? {
    // This host scenario models the ordinary legacy JSON store, not an
    // activated native SQLite generation. Exact positive route observation.
    getChatStorageRoute: async () => ({ packageId: env.packageId, state: 'LEGACY' }),
    getSettingsStorageRoute: async () => ({ packageId: env.packageId, state: 'LEGACY' }),
  } : {},
}))

vi.mock('@capacitor/app', () => ({
  App: { getInfo: async () => ({ id: env.packageId }) },
}))

vi.mock('@capacitor/preferences', () => ({
  Preferences: {
    get: async ({ key }) => ({ value: env.preferences.has(key) ? env.preferences.get(key) : null }),
    set: async ({ key, value }) => {
      if (env.alwaysFailPref === key) throw new Error(`INJECTED_ALWAYS_PREF_FAIL:${key}`)
      if (env.failPrefOnce === key) {
        env.failPrefOnce = null
        throw new Error(`INJECTED_ONCE_PREF_FAIL:${key}`)
      }
      env.preferences.set(key, value)
    },
    remove: async ({ key }) => {
      if (env.alwaysFailPref === key) throw new Error(`INJECTED_ALWAYS_REMOVE_FAIL:${key}`)
      env.preferences.delete(key)
    },
  },
}))

vi.mock('@capacitor/filesystem', () => ({
  Directory: { Data: 'DATA' },
  Encoding: { UTF8: 'utf8' },
  Filesystem: {
    mkdir: async () => {},
    stat: async ({ path }) => {
      if (!env.files.has(path)) throw Object.assign(new Error('ENOENT'), { code: 'ENOENT' })
      const data = env.files.get(path)
      return { type: 'file', size: data.length }
    },
    readdir: async ({ path }) => {
      const prefix = path.endsWith('/') ? path : `${path}/`
      const files = []
      for (const [k, v] of env.files.entries()) {
        if (k.startsWith(prefix)) {
          const name = k.slice(prefix.length)
          if (!name.includes('/')) files.push({ name, type: 'file', size: v.length })
        }
      }
      return { files }
    },
    readFile: async ({ path }) => {
      if (!env.files.has(path)) throw Object.assign(new Error('ENOENT'), { code: 'ENOENT' })
      return { data: env.files.get(path) }
    },
    writeFile: async ({ path, data }) => {
      if (path.startsWith('formyself/kanata-pages-v1/')) {
        env.archiveWriteCount += 1
        if (env.failArchiveWriteAtCount > 0 && env.archiveWriteCount === env.failArchiveWriteAtCount) {
          env.failArchiveWriteAtCount = 0
          throw new Error(`INJECTED_ARCHIVE_PAGE_WRITE_FAIL:${path}`)
        }
      }
      if (env.alwaysFailFile && path.includes(env.alwaysFailFile)) {
        throw new Error(`INJECTED_ALWAYS_FILE_FAIL:${path}`)
      }
      if (env.failFileOnce && path.includes(env.failFileOnce)) {
        env.failFileOnce = null
        throw new Error(`INJECTED_ONCE_FILE_FAIL:${path}`)
      }
      env.files.set(path, data)
    },
    deleteFile: async ({ path }) => {
      if (env.failDeleteFile && path.includes(env.failDeleteFile)) {
        throw Object.assign(new Error(`INJECTED_DELETE_FAIL:${path}`), { code: 'EACCES' })
      }
      env.files.delete(path)
    },
    rename: async ({ from, to }) => {
      if (!env.files.has(from)) throw Object.assign(new Error('ENOENT'), { code: 'ENOENT' })
      env.files.set(to, env.files.get(from))
      env.files.delete(from)
    },
  },
}))

vi.mock('@capgo/capacitor-native-biometric', () => ({
  AccessControl: { BIOMETRY_CURRENT_SET: 2, NONE: 0 },
  NativeBiometric: {
    isAvailable: async () => ({ isAvailable: env.biometricAvailable, strongBiometryIsAvailable: env.biometricAvailable }),
    isCredentialsSaved: async () => ({ isSaved: env.biometricSaved }),
    setCredentials: async ({ password }) => {
      if (env.failBiometricStore) throw new Error('INJECTED_BIOMETRIC_STORE_FAIL')
      env.biometricPassword = password
      env.biometricSaved = true
    },
    deleteCredentials: async () => {
      env.biometricDeleteCalls += 1
      env.biometricPassword = ''
      env.biometricSaved = false
    },
    getSecureCredentials: async () => {
      env.biometricGetCalls += 1
      if (typeof env.getSecureCredentialsOverride === 'function') {
        return env.getSecureCredentialsOverride()
      }
      return { username: 'formyself', password: env.biometricPassword }
    },
    getCredentials: async () => {
      env.biometricGetCalls += 1
      if (typeof env.getSecureCredentialsOverride === 'function') {
        return env.getSecureCredentialsOverride()
      }
      return { username: 'formyself', password: env.biometricPassword }
    },
  },
}))

vi.mock('../src/services/uiFeedback.js', () => ({
  appAlert: (...args) => env.alerts.push(args),
  appToast: (...args) => env.toasts.push(args),
  appPrompt: vi.fn(),
  appChoose: vi.fn(),
  resolveFeedbackDialog: vi.fn(),
}))

import { replayP7DecidedTargetParticipants } from '../src/application/kanataP7RotationReplay.js'
import { useAuthStore } from '../src/stores/auth.js'
import { useProtectedAccessStore } from '../src/stores/protectedAccess.js'
import { usePasswordVaultStore } from '../src/features/vault/vaultStore.js'
import { useKanataStore } from '../src/features/chat/kanataStore.js'
import { useSecuritySettings } from '../src/composables/settings/useSecuritySettings.js'
import {
  createMasterPasswordRotationCoordinator,
  probeMasterPasswordRotation,
} from '../src/application/masterPasswordRotationCoordinator.js'
import {
  ROTATION_TX_STATE,
  changeMasterPasswordTransaction,
} from '../src/services/masterPasswordChange.js'
import { STORAGE_KEYS } from '../src/platform/storage/keys.js'
import { restoreState } from '../src/platform/storage/restoreState.js'
import { writerAdmission } from '../src/platform/storage/writerAdmission.js'
import { preferenceStorage } from '../src/platform/storage/preferences.js'
import { KANATA_DATA_PATH, KANATA_ROTATION_TARGET_PATH, decryptKanataData } from '../src/features/chat/storage/kanataRepository.js'
import { KANATA_ARCHIVE_DIRECTORY } from '../src/features/chat/storage/messageArchiveRepository.js'
import { createEmptyKanataData } from '../src/features/chat/domain/kanataCore.js'
import { instantiateWorldPreset } from '../src/features/chat/domain/presetCore.js'
import preset from '../src/features/chat/presets/abydos.v1.json' with { type: 'json' }

const OLD_PWD = 'Kanata-Old-Master-2026!'
const NEW_PWD = 'Kanata-New-Master-2027#'

function createSeededKanataDataset(messageCount = 260) {
  const base = instantiateWorldPreset(createEmptyKanataData('user-synth-rot'), preset, {
    initializationKey: 'm604-rot-seed',
    now: 1700000000000,
    timeZone: 'Asia/Shanghai',
    idFactory: (kind, key) => `${kind}-${[...key].reduce((v, c) => ((v * 31 + c.charCodeAt(0)) >>> 0), 1).toString(16)}`,
  })
  const worldId = base.worlds[0].id
  const conversationId = base.conversations[0].id
  const senderId = base.identities[0].id
  for (let i = 0; i < messageCount; i += 1) {
    base.messages.push({
      id: `msg-rot-${String(i).padStart(4, '0')}`,
      worldId,
      conversationId,
      role: 'user',
      senderType: 'user',
      senderId,
      senderNameSnapshot: '合成用户',
      content: `合成轮换消息内容 #${i} - 🔐`,
      createdAt: 1700000010000 + i * 1000,
      revision: 1,
      status: 'complete',
      turnId: `turn-rot-${i}`,
      batchId: `batch-rot-${i}`,
    })
  }
  return base
}

describe('M6-04 主密码与密钥轮换全矩阵回归（T01～T20）', () => {
  beforeEach(async () => {
    vi.stubGlobal('crypto', webcrypto)
    env.preferences.clear()
    env.files.clear()
    env.failPrefOnce = null
    env.alwaysFailPref = null
    env.failFileOnce = null
    env.alwaysFailFile = null
    env.failDeleteFile = null
    env.isNative = false
    env.packageId = 'com.yubin.formyself'
    env.biometricAvailable = false
    env.biometricSaved = false
    env.failBiometricStore = false
    env.biometricPassword = ''
    env.alerts.length = 0
    env.toasts.length = 0
    env.failArchiveWriteAtCount = 0
    env.archiveWriteCount = 0
    env.biometricDeleteCalls = 0
    env.biometricGetCalls = 0
    env.getSecureCredentialsOverride = null
    Object.assign(restoreState, { blocked: false, busy: false, message: '', syncError: '' })
    await writerAdmission.reopenAfterVerifiedReady(() => ({ allowed: true, reason: 'TEST_RESET' }))
    await preferenceStorage.flush()
    setActivePinia(createPinia())
  })

  function requireMockHead(args, head) {
    let code = ''
    if (args.txnId !== head.txnId) code = 'CAS_TXN_MISMATCH'
    else if (args.expectedOwnerId !== head.ownerId || args.expectedEpoch !== head.epoch) code = 'CAS_OWNER_OR_EPOCH_MISMATCH'
    else if (args.expectedSeq !== head.sequence) code = 'CAS_SEQUENCE_MISMATCH'
    else if (args.expectedDigest !== head.recordDigest) code = 'CAS_DIGEST_MISMATCH'
    if (code) throw Object.assign(new Error(code), { code })
  }

  /**
   * Strict state-machine Native Bridge mock enforcing real KanataDurableTxControl transition rules:
   * - finalizeRotationTransaction is STRICTLY REJECTED unless state === 'DECISION'!
   * - commitRotationDecision is STRICTLY REJECTED unless state === 'PREPARED'!
   * - recoverRotationAuthoritative legally converges GATE/PREPARED -> FINALIZED(previous) or DECISION(target) -> FINALIZED(target).
   */
  function createStrictNativeBridgeMock({
    failPrepareError = null,
    failCommitDecisionAfterPersistError = null,
    failCommitDecisionBeforePersistError = null,
    failProbeAfterCallError = null,
    advanceAfterNativeCleanup = false,
  } = {}) {
    let state = 'FINALIZED'
    let kind = 'genesis'
    let decisionDirection = ''
    let sequence = 0
    let epoch = 0
    let txnId = 'genesis-init'
    let ownerId = 'system-init'
    let preparedDigest = ''
    let abortOnly = false
    let cleanupStatus = 'NONE'
    let participants = []
    let cleanupPendingParticipants = []
    let cleanupCompletedParticipants = []
    let storedGatePayload = null
    let storedStatePayload = null
    let payloadOwnerId = ''
    let payloadEpoch = 0
    const calls = []
    const scopeOf = currentKind => (currentKind === 'kanata-master-password-rotation' ? 'master-password-rotation-v1' : 'kanata-portable-v1')
    const buildProbe = () => ({
      initialized: true,
      blocked: state !== 'FINALIZED' || cleanupStatus === 'PENDING',
      recoveryAction: state === 'FINALIZED'
        ? (cleanupStatus === 'PENDING' ? 'BLOCKED_FINALIZED_CLEANUP_PENDING' : 'READY')
        : `BLOCKED_${state}`,
      reasonCode: state === 'FINALIZED'
        ? (cleanupStatus === 'PENDING' ? 'ROTATION_CLEANUP_PENDING' : 'FINALIZED')
        : state,
      state,
      kind,
      scope: scopeOf(kind),
      abortOnly,
      decisionDirection,
      txnId,
      ownerId,
      sequence,
      epoch,
      preparedDigest,
      recordDigest: `dig-${sequence}`,
      cleanupStatus,
      cleanupPendingParticipants: [...cleanupPendingParticipants],
      cleanupCompletedParticipants: [...cleanupCompletedParticipants],
      payloadOwnerId,
      payloadEpoch,
      headRecord: {
        state,
        kind,
        scope: scopeOf(kind),
        abortOnly,
        decisionDirection,
        txnId,
        ownerId,
        sequence,
        epoch,
        preparedDigest,
        recordDigest: `dig-${sequence}`,
        cleanupStatus,
        cleanupPendingParticipants: [...cleanupPendingParticipants],
        cleanupCompletedParticipants: [...cleanupCompletedParticipants],
        payloadOwnerId,
        payloadEpoch,
      },
    })
    return {
      calls,
      getState: () => state,
      getCleanupStatus: () => cleanupStatus,
      getPendingCleanup: () => [...cleanupPendingParticipants],
      getSnapshot: () => buildProbe(),
      probeState: async () => {
        if (failProbeAfterCallError) throw failProbeAfterCallError
        return buildProbe()
      },
      beginRotationGateAndDrain: async args => {
        if (state !== 'FINALIZED' || cleanupStatus === 'PENDING') {
          throw Object.assign(new Error('TX_CONTROL_BLOCKED'), { code: 'TX_CONTROL_BLOCKED' })
        }
        calls.push('gate')
        state = 'GATE'
        kind = 'kanata-master-password-rotation'
        decisionDirection = ''
        abortOnly = false
        preparedDigest = ''
        cleanupStatus = 'NONE'
        participants = Array.isArray(args.participants) && args.participants.length > 0
          ? [...new Set(args.participants)]
          : ['auth', 'passwords', 'chat', 'kanata-sqlite']
        cleanupPendingParticipants = []
        cleanupCompletedParticipants = []
        txnId = args.txnId
        ownerId = args.ownerId
        epoch = args.epoch
        sequence += 1
        storedGatePayload = args.chatPreGatePayloadJson ? JSON.parse(args.chatPreGatePayloadJson) : null
        storedStatePayload = null
        payloadOwnerId = storedGatePayload ? ownerId : ''
        payloadEpoch = storedGatePayload ? epoch : 0
        return { txnId, ownerId, epoch, sequence, recordDigest: `dig-${sequence}` }
      },
      prepareRotationTransaction: async args => {
        if (state !== 'GATE') throw Object.assign(new Error('CAS_STATE_DRIFT'), { code: 'CAS_STATE_DRIFT' })
        calls.push('prepare')
        if (failPrepareError) throw failPrepareError
        const parsedPayload = args?.participantPayloadJson && args.participantPayloadJson !== '{}'
          ? JSON.parse(args.participantPayloadJson)
          : null
        if (participants.includes('chat') && !parsedPayload?.chat) {
          throw Object.assign(new Error('ROTATION_CHAT_BINDING_REQUIRED'), { code: 'ROTATION_CHAT_BINDING_REQUIRED' })
        }
        state = 'PREPARED'
        sequence += 1
        preparedDigest = `prep-${sequence}`
        storedStatePayload = parsedPayload
        payloadOwnerId = parsedPayload ? ownerId : payloadOwnerId
        payloadEpoch = parsedPayload ? epoch : payloadEpoch
        return {
          ...buildProbe().headRecord,
          sequence,
          recordDigest: `dig-${sequence}`,
          preparedDigest,
          previousGenerationId: 'gen-prev',
          targetGenerationId: 'gen-rot-1',
          dekFingerprintBefore: 'aa'.repeat(32),
          dekFingerprintAfter: 'aa'.repeat(32),
          targetEnvelopeSha256Hex: 'bb'.repeat(32),
          recoveryVerifierDigest: 'cc'.repeat(32),
        }
      },
      commitRotationDecision: async args => {
        if (state !== 'PREPARED') throw Object.assign(new Error('CAS_STATE_DRIFT'), { code: 'CAS_STATE_DRIFT' })
        calls.push(`decision:${args.direction}`)
        if (failCommitDecisionBeforePersistError) throw failCommitDecisionBeforePersistError
        state = 'DECISION'
        decisionDirection = args.direction
        sequence += 1
        if (failCommitDecisionAfterPersistError) throw failCommitDecisionAfterPersistError
        return { sequence, recordDigest: `dig-${sequence}`, decisionDirection }
      },
      applyRotationTarget: async () => {
        if (state !== 'DECISION' || decisionDirection !== 'target') {
          throw Object.assign(new Error('RECOVERY_CAPABILITY_STATE_INVALID'), { code: 'RECOVERY_CAPABILITY_STATE_INVALID' })
        }
        calls.push('apply')
        return { applied: true }
      },
      finalizeRotationTransaction: async () => {
        if (state !== 'DECISION') {
          throw Object.assign(new Error('RECOVERY_CAPABILITY_STATE_INVALID'), { code: 'RECOVERY_CAPABILITY_STATE_INVALID' })
        }
        calls.push('finalize')
        state = 'FINALIZED'
        cleanupStatus = 'PENDING'
        cleanupPendingParticipants = [...participants]
        cleanupCompletedParticipants = []
        sequence += 1
        return {
          ...buildProbe().headRecord,
          sequence,
          recordDigest: `dig-${sequence}`,
          finalized: true,
          blocked: true,
          decisionDirection,
          cleanupStatus,
          cleanupPendingParticipants: [...cleanupPendingParticipants],
          cleanupCompletedParticipants: [],
        }
      },
      cleanupRotationRetired: async args => {
        requireMockHead(args, buildProbe().headRecord)
        if (state !== 'FINALIZED') {
          throw Object.assign(new Error('ROTATION_CLEANUP_BEFORE_FINALIZED'), { code: 'ROTATION_CLEANUP_BEFORE_FINALIZED' })
        }
        calls.push('cleanup')
        if (participants.includes('kanata-sqlite') && !cleanupCompletedParticipants.includes('kanata-sqlite')) {
          cleanupCompletedParticipants.push('kanata-sqlite')
          cleanupPendingParticipants = participants.filter(p => !cleanupCompletedParticipants.includes(p))
          cleanupStatus = cleanupPendingParticipants.length === 0 ? 'COMPLETE' : 'PENDING'
          sequence += 1
        }
        const result = { ...buildProbe().headRecord, cleaned: true, blocked: cleanupStatus === 'PENDING' }
        if (advanceAfterNativeCleanup) {
          sequence += 1
          advanceAfterNativeCleanup = false
        }
        return result
      },
      confirmRotationCleanup: async args => {
        if (state !== 'FINALIZED') {
          throw Object.assign(new Error('CAS_STATE_DRIFT'), { code: 'CAS_STATE_DRIFT' })
        }
        requireMockHead(args, buildProbe().headRecord)
        const incoming = Array.isArray(args.completedParticipants) ? args.completedParticipants : []
        if (incoming.length === 0 || incoming.some(p => p === 'kanata-sqlite' || !participants.includes(p))) {
          throw Object.assign(new Error('CAS_CLEANUP_PARTICIPANT_INVALID'), { code: 'CAS_CLEANUP_PARTICIPANT_INVALID' })
        }
        calls.push(`confirmCleanup:${incoming.join(',')}`)
        for (const p of incoming) {
          if (!cleanupCompletedParticipants.includes(p)) cleanupCompletedParticipants.push(p)
        }
        cleanupPendingParticipants = participants.filter(p => !cleanupCompletedParticipants.includes(p))
        cleanupStatus = cleanupPendingParticipants.length === 0 ? 'COMPLETE' : 'PENDING'
        sequence += 1
        return {
          ...buildProbe().headRecord,
          confirmed: true,
          blocked: cleanupStatus === 'PENDING',
          ready: cleanupStatus === 'COMPLETE',
          cleanupStatus,
          cleanupPendingParticipants: [...cleanupPendingParticipants],
          cleanupCompletedParticipants: [...cleanupCompletedParticipants],
          sequence,
          recordDigest: `dig-${sequence}`,
        }
      },
      readRotationRecoveryMaterial: async args => {
        if (args?.txnId && args.txnId !== txnId) {
          throw Object.assign(new Error('ROTATION_RECOVERY_TXN_MISMATCH'), { code: 'ROTATION_RECOVERY_TXN_MISMATCH' })
        }
        if (args?.ownerId && args.ownerId !== ownerId) {
          throw Object.assign(new Error('ROTATION_RECOVERY_OWNER_MISMATCH'), { code: 'ROTATION_RECOVERY_OWNER_MISMATCH' })
        }
        if (args?.epoch && Number(args.epoch) !== epoch) {
          throw Object.assign(new Error('ROTATION_RECOVERY_EPOCH_MISMATCH'), { code: 'ROTATION_RECOVERY_EPOCH_MISMATCH' })
        }
        const activePayload = (state === 'GATE' || abortOnly) ? storedGatePayload : storedStatePayload
        if (!activePayload) {
          throw Object.assign(new Error('ROTATION_RECOVERY_MATERIAL_MISSING'), { code: 'ROTATION_RECOVERY_MATERIAL_MISSING' })
        }
        return {
          version: 1,
          kind,
          scope: scopeOf(kind),
          txnId,
          ownerId,
          epoch,
          payloadOwnerId,
          payloadEpoch,
          state,
          direction: decisionDirection,
          abortOnly,
          cleanupStatus,
          participants: [...participants],
          cleanupPendingParticipants: [...cleanupPendingParticipants],
          cleanupCompletedParticipants: [...cleanupCompletedParticipants],
          chat: activePayload.chat || null,
          auth: activePayload.auth || null,
          passwords: activePayload.passwords || null,
        }
      },
      recoverRotationAuthoritative: async args => {
        requireMockHead(args, buildProbe().headRecord)
        calls.push(`recover:${state}`)
        if (state === 'FINALIZED') {
          if (participants.includes('kanata-sqlite') && !cleanupCompletedParticipants.includes('kanata-sqlite')) {
            cleanupCompletedParticipants.push('kanata-sqlite')
            cleanupPendingParticipants = participants.filter(p => !cleanupCompletedParticipants.includes(p))
            cleanupStatus = cleanupPendingParticipants.length === 0 ? 'COMPLETE' : 'PENDING'
            sequence += 1
          }
          return {
            ...buildProbe(),
            recovered: cleanupStatus === 'COMPLETE',
            blocked: cleanupStatus === 'PENDING',
            state: 'FINALIZED',
            convergedDirection: decisionDirection,
            cleanupStatus,
            cleanupPendingParticipants: [...cleanupPendingParticipants],
            cleanupCompletedParticipants: [...cleanupCompletedParticipants],
          }
        }
        const dir = state === 'DECISION' && decisionDirection === 'target' ? 'target' : 'previous'
        if (state === 'GATE') abortOnly = true
        state = 'FINALIZED'
        decisionDirection = dir
        cleanupStatus = 'PENDING'
        cleanupPendingParticipants = [...participants]
        cleanupCompletedParticipants = []
        if (participants.includes('kanata-sqlite')) {
          cleanupCompletedParticipants.push('kanata-sqlite')
          cleanupPendingParticipants = participants.filter(p => !cleanupCompletedParticipants.includes(p))
          cleanupStatus = cleanupPendingParticipants.length === 0 ? 'COMPLETE' : 'PENDING'
        }
        sequence += 1
        return {
          ...buildProbe(),
          recovered: cleanupStatus === 'COMPLETE',
          blocked: cleanupStatus === 'PENDING',
          state: 'FINALIZED',
          convergedDirection: dir,
          cleanupStatus,
          cleanupPendingParticipants: [...cleanupPendingParticipants],
          cleanupCompletedParticipants: [...cleanupCompletedParticipants],
        }
      },
    }
  }

  async function seedFullProtectedWorld({ withArchives = true } = {}) {
    const auth = useAuthStore()
    await auth.setMasterPassword(OLD_PWD)
    const access = useProtectedAccessStore()
    expect(await access.ensureModules()).toBe(true)

    const vault = usePasswordVaultStore()
    vault.addRecord({ id: 'vault-rec-1', appName: 'SynthBank', account: 'alice', password: 'synthetic-password-1', category: '金融' })
    vault.addRecord({ id: 'vault-rec-2', appName: 'SynthMail', account: 'bob', password: 'synthetic-password-2', category: '通讯' })
    await vault.flush()

    const kanata = useKanataStore()
    const seeded = createSeededKanataDataset(withArchives ? 260 : 5)
    await kanata.restoreSnapshot(seeded)
    const worldId = seeded.worlds[0].id
    const conversationId = seeded.conversations[0].id
    if (withArchives) {
      const archived = await kanata.archiveHistory({ worldId, conversationId, keepRecent: 60 })
      expect(archived.archivedCount).toBeGreaterThanOrEqual(200)
      expect(archived.pages).toBe(4)
    }
    await kanata.flush()
    return { auth, access, vault, kanata, worldId, conversationId }
  }

  function buildCoordinator(auth, access, nativeBridge = null) {
    return createMasterPasswordRotationCoordinator({
      authStore: auth,
      getProtectedParticipants: () => access.rotationParticipants(),
      nativeBridge,
    })
  }

  it('does not fence writers or publish a transaction when the Settings legacy entry expires', async () => {
    const auth = useAuthStore()
    await auth.setMasterPassword(OLD_PWD)
    const access = useProtectedAccessStore()
    expect(await access.ensureModules()).toBe(true)
    const coordinator = buildCoordinator(auth, access)
    await expect(coordinator.rotate({
      currentPassword: OLD_PWD, newPassword: NEW_PWD,
      confirmLegacyEntry: async () => false,
    })).rejects.toMatchObject({ code: 'ROTATION_LEGACY_ENTRY_CHANGED' })
    expect(env.preferences.get(STORAGE_KEYS.masterPasswordRotationTx)).toBeUndefined()
    expect(env.preferences.get(STORAGE_KEYS.masterPasswordVerifierTarget)).toBeUndefined()
  })

  it('P7 constituent evidence: Auth and Vault replay stored targets after independent store restarts', async () => {
    const auth = useAuthStore()
    await auth.setMasterPassword(OLD_PWD)
    expect(await useProtectedAccessStore().ensureModules()).toBe(true)
    const vault = usePasswordVaultStore()
    vault.addRecord({ id: 'p7-vault-replay', appName: 'Fixture', account: 'synthetic',
      password: 'synthetic-password', category: '测试' })
    await vault.flush()

    const args = { transactionId: 'p7-synthetic-replay', currentPassword: OLD_PWD, newPassword: NEW_PWD }
    const authSlot = await auth.preparePasswordRotation(args)
    const vaultSlot = await vault.preparePasswordRotation(args)
    expect(JSON.parse(env.preferences.get(STORAGE_KEYS.masterPasswordVerifierTarget)).transactionId).toBe(args.transactionId)
    const authP7 = Object.freeze({ transactionId: args.transactionId, targetDigest: authSlot.targetDigest })
    const vaultP7 = Object.freeze({ transactionId: args.transactionId, targetDigest: vaultSlot.targetDigest })
    await expect(auth.commitPasswordRotation({ newPassword: NEW_PWD, slot: authSlot, p7Target: {} }))
      .rejects.toThrow('P7_AUTH_TARGET_BINDING_REQUIRED')
    await expect(vault.commitPasswordRotation({ newPassword: NEW_PWD, slot: vaultSlot, p7Target: {} }))
      .rejects.toThrow('P7_VAULT_TARGET_BINDING_REQUIRED')
    // Real preference-backed store implementations; only the storage device and data are fixtures.
    // Change Auth alone, as if the process exited before the Vault participant applied its target.
    await auth.commitPasswordRotation({ newPassword: NEW_PWD, slot: authSlot, p7Target: authP7 })
    await vault.rollbackPasswordRotation({ currentPassword: OLD_PWD, slot: vaultSlot })

    setActivePinia(createPinia())
    const resumedAuth = useAuthStore()
    const resumedVault = usePasswordVaultStore()
    expect(resumedAuth).not.toBe(auth)
    expect(resumedVault).not.toBe(vault)
    await resumedAuth.verifyActivePasswordRotationTarget({ newPassword: NEW_PWD, slot: authSlot })
    await resumedVault.verifyPasswordRotationTarget({ newPassword: NEW_PWD, slot: vaultSlot })
    const pin = { installationId: 'p7-test-install', ownerId: 'p7-test-owner', txnId: args.transactionId,
      epoch: 2, activeGenerationId: 'p7-test-gen', sequence: 3, recordDigest: 'a'.repeat(64),
      preparedDigest: 'b'.repeat(64) }
    const head = { ...pin, initialized: true, blocked: true, state: 'DECISION', decisionDirection: 'target',
      kind: 'kanata-master-password-rotation', scope: 'master-password-rotation-v1', abortOnly: false,
      recoveryAction: 'BLOCKED_REPLAY_TARGET', cleanupStatus: 'NONE',
      cleanupPendingParticipants: [], cleanupCompletedParticipants: [] }
    head.headRecord = { ...head, participants: ['auth', 'passwords', 'kanata-sqlite'],
      targetGeneration: { generationId: pin.activeGenerationId, absent: false } }
    const proof = Object.freeze({ ...pin, authTargetDigest: authSlot.targetDigest, vaultTargetDigest: vaultSlot.targetDigest })

    // Only the transport is a fixture here. Replay actually invokes both strict stores under the
    // existing drained exclusive JS lease, and must leave that barrier closed.
    writerAdmission.markClosed('synthetic-p7-interruption')
    const tx = writerAdmission.issueExclusiveTxToken('synthetic-p7-replay')
    try {
      const replay = () => replayP7DecidedTargetParticipants({
        pin, lease: tx.token, auth: resumedAuth, vault: resumedVault, newPassword: NEW_PWD,
        requireCurrentLease(lease) {
          if (lease !== tx.token || tx.isRevoked()) throw new Error('LEASE_REVOKED')
        },
        readAuthorizedSnapshot: async () => ({ head, digests: proof }),
      })
      expect(await replay()).toEqual({ appliedParticipants: ['auth', 'passwords'], txnId: pin.txnId })
      expect(await replay()).toEqual({ appliedParticipants: ['auth', 'passwords'], txnId: pin.txnId })
      tx.revoke()
      await expect(replay()).rejects.toThrow('LEASE_REVOKED')
    } finally {
      tx.revoke()
      await writerAdmission.reopenAfterVerifiedReady(() => ({ allowed: true, reason: 'TEST_FIXTURE_TEARDOWN' }))
    }
    await resumedVault.verifyActivePasswordRotationTarget({ newPassword: NEW_PWD, slot: vaultSlot })
    await resumedAuth.cleanupPasswordRotation()
    await resumedVault.cleanupPasswordRotation()

    setActivePinia(createPinia())
    await useAuthStore().commitPasswordRotation({ newPassword: NEW_PWD, slot: authSlot, p7Target: authP7 })
    expect(await usePasswordVaultStore().commitPasswordRotation({ newPassword: NEW_PWD, slot: vaultSlot, p7Target: vaultP7 }))
      .toMatchObject({ committed: true, alreadyActive: true })
    await useAuthStore().verifyActivePasswordRotationTarget({ newPassword: NEW_PWD, slot: authSlot })
    await usePasswordVaultStore().verifyActivePasswordRotationTarget({ newPassword: NEW_PWD, slot: vaultSlot })
  })

  it('T01 & T02: 错误旧密码与新密码确认不一致均拒绝且零写入', async () => {
    const { auth } = await seedFullProtectedWorld({ withArchives: false })
    const beforePrefKeys = [...env.preferences.keys()].sort()
    const beforeVault = env.preferences.get(STORAGE_KEYS.passwordVault)

    const security = useSecuritySettings()
    await security.triggerPasswordChange()
    expect(security.isChangingPwd.value).toBe(true)
    security.oldPwdInput.value = 'Wrong-Old-Password'
    security.newPwdInput.value = NEW_PWD
    security.confirmNewPwdInput.value = NEW_PWD
    await security.changeMasterPassword()
    expect(env.alerts.at(-1)[0]).toContain('原密码错误')

    security.oldPwdInput.value = OLD_PWD
    security.newPwdInput.value = NEW_PWD
    security.confirmNewPwdInput.value = 'Different-Confirm'
    await security.changeMasterPassword()
    expect(env.alerts.at(-1)[0]).toContain('不一致')

    expect([...env.preferences.keys()].sort()).toEqual(beforePrefKeys)
    expect(env.preferences.get(STORAGE_KEYS.passwordVault)).toBe(beforeVault)
    expect(auth.savedMasterPwd).toBe(OLD_PWD)
    expect((await probeMasterPasswordRotation()).pending).toBe(false)
  })

  it.each(['com.yubin.formyself.p7qa', ''])(
    'settings fail closed before authenticating or writing for guarded Android identity %s',
    async (packageId) => {
      const { auth, access } = await seedFullProtectedWorld({ withArchives: false })
      const preferences = new Map(env.preferences)
      const files = new Map(env.files)
      env.isNative = true
      env.packageId = packageId
      const security = useSecuritySettings()
      const unlock = vi.spyOn(auth, 'unlockWithPassword')
      const biometric = vi.spyOn(auth, 'authorizeBiometricPasswordChange')
      const runOperation = vi.spyOn(access, 'runOperation')
      try {
        security.oldPwdInput.value = OLD_PWD
        security.newPwdInput.value = NEW_PWD
        security.confirmNewPwdInput.value = NEW_PWD
        await security.changeMasterPassword()
        await security.triggerBioChangePwd()
        await security.changeMasterPasswordBio()
        expect(unlock).not.toHaveBeenCalled()
        expect(biometric).not.toHaveBeenCalled()
        expect(runOperation).not.toHaveBeenCalled()
        expect(env.preferences).toEqual(preferences)
        expect(env.files).toEqual(files)
        expect(env.alerts.at(-1)[0]).toContain('原密码未更改')
      } finally {
        unlock.mockRestore()
        biometric.mockRestore()
        runOperation.mockRestore()
      }
    },
  )

  it('T03 & T04: 重复提交被单飞锁拒绝；会话失效竞争阻止提交', async () => {
    const { auth, access } = await seedFullProtectedWorld({ withArchives: false })
    const coordinator = buildCoordinator(auth, access)

    let releaseGate
    const gateBlocked = new Promise(resolve => { releaseGate = resolve })
    const first = coordinator.rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: { afterGate: () => gateBlocked },
    })

    // Duplicate concurrent submission must fail immediately.
    await expect(coordinator.rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
    })).rejects.toMatchObject({ code: 'ROTATION_ALREADY_IN_PROGRESS' })

    releaseGate()
    const result = await first
    expect(result.finalized).toBe(true)

    // T04: Real session invalidation / expired revision during changeMasterPassword blocks mutation and keeps NEW_PWD intact!
    const security = useSecuritySettings()
    await security.triggerPasswordChange()
    expect(security.isChangingPwd.value).toBe(true)
    security.oldPwdInput.value = NEW_PWD
    security.newPwdInput.value = 'Another-New-Pwd-2028!'
    security.confirmNewPwdInput.value = 'Another-New-Pwd-2028!'
    const originalRunOp = access.runOperation
    access.runOperation = async (modules, fn) => {
      const oldRev = auth.sessionRevision
      auth.expireSession({ lockApp: true })
      return fn(NEW_PWD, oldRev)
    }
    await security.changeMasterPassword()
    access.runOperation = originalRunOp
    expect(auth.isLocked).toBe(true)
    expect(auth.savedMasterPwd).toBe('')
    expect(await auth.unlockWithPassword('Another-New-Pwd-2028!')).toBe(false)
    expect(await auth.unlockWithPassword(NEW_PWD)).toBe(true)
  })

  it('T20: 全参与者（Auth、Vault、Kanata主文件、4页历史归档、Native SQLite Mock）双槽轮换完成且新旧密码独立验证', async () => {
    const { auth, access, worldId, conversationId } = await seedFullProtectedWorld({ withArchives: true })
    const prevArchiveFiles = [...env.files.keys()].filter(k => k.startsWith(KANATA_ARCHIVE_DIRECTORY))
    expect(prevArchiveFiles).toHaveLength(4)

    const nativeCalls = []
    let t20State = 'FINALIZED'
    let t20Kind = 'genesis'
    let t20TxnId = 'genesis-init'
    let t20Owner = 'system-init'
    let t20Epoch = 0
    let t20Seq = 0
    let t20Dir = ''
    let t20Prep = ''
    let t20CleanupStatus = 'NONE'
    let t20Participants = []
    let t20PendingCleanup = []
    let t20DoneCleanup = []
    let t20Payload = null
    const t20Head = () => ({
      txnId: t20TxnId, ownerId: t20Owner, epoch: t20Epoch, sequence: t20Seq, recordDigest: 'dig-' + t20Seq,
    })
    const nativeBridge = {
      probeState: async () => ({
        initialized: true,
        blocked: t20State !== 'FINALIZED' || t20CleanupStatus === 'PENDING',
        recoveryAction: t20State === 'FINALIZED'
          ? (t20CleanupStatus === 'PENDING' ? 'BLOCKED_FINALIZED_CLEANUP_PENDING' : 'READY')
          : `BLOCKED_${t20State}`,
        reasonCode: t20State === 'FINALIZED'
          ? (t20CleanupStatus === 'PENDING' ? 'ROTATION_CLEANUP_PENDING' : 'FINALIZED')
          : t20State,
        state: t20State,
        kind: t20Kind,
        scope: t20Kind === 'kanata-master-password-rotation' ? 'master-password-rotation-v1' : 'kanata-portable-v1',
        txnId: t20TxnId,
        ownerId: t20Owner,
        epoch: t20Epoch,
        sequence: t20Seq,
        decisionDirection: t20Dir,
        preparedDigest: t20Prep,
        recordDigest: `dig-${t20Seq}`,
        cleanupStatus: t20CleanupStatus,
        cleanupPendingParticipants: [...t20PendingCleanup],
        cleanupCompletedParticipants: [...t20DoneCleanup],
      }),
      beginRotationGateAndDrain: async args => {
        nativeCalls.push('gate')
        t20State = 'GATE'; t20Kind = 'kanata-master-password-rotation'
        t20TxnId = args.txnId; t20Owner = args.ownerId; t20Epoch = args.epoch
        t20Seq += 1; t20Dir = ''; t20Prep = ''
        t20CleanupStatus = 'NONE'
        t20Participants = [...new Set(args.participants || ['auth', 'passwords', 'chat', 'kanata-sqlite'])]
        t20PendingCleanup = []; t20DoneCleanup = []
        return { ...args, sequence: t20Seq, recordDigest: `dig-${t20Seq}` }
      },
      prepareRotationTransaction: async args => {
        nativeCalls.push('prepare')
        t20Payload = JSON.parse(args.participantPayloadJson)
        expect(t20Payload.chat.hasPreviousHeader).toBe(true)
        expect(t20Payload.chat.hasTargetHeader).toBe(true)
        expect(t20Payload.chat.previousArchiveKeys).toHaveLength(4)
        expect(t20Payload.chat.targetArchiveKeys).toHaveLength(4)
        t20State = 'PREPARED'; t20Seq += 1; t20Prep = 'prep-4'
        return {
          sequence: t20Seq, recordDigest: `dig-${t20Seq}`, preparedDigest: t20Prep,
          previousGenerationId: 'gen-prev', targetGenerationId: 'gen-rot-1',
          dekFingerprintBefore: 'aa'.repeat(32), dekFingerprintAfter: 'aa'.repeat(32),
          targetEnvelopeSha256Hex: 'bb'.repeat(32), recoveryVerifierDigest: 'cc'.repeat(32),
        }
      },
      commitRotationDecision: async args => {
        nativeCalls.push('decision')
        t20State = 'DECISION'; t20Dir = args.direction || 'target'; t20Seq += 1
        return { sequence: t20Seq, recordDigest: `dig-${t20Seq}`, decisionDirection: t20Dir }
      },
      applyRotationTarget: async () => { nativeCalls.push('apply'); return { applied: true } },
      finalizeRotationTransaction: async () => {
        nativeCalls.push('finalize')
        t20State = 'FINALIZED'; t20Seq += 1
        t20CleanupStatus = 'PENDING'; t20PendingCleanup = [...t20Participants]; t20DoneCleanup = []
        return {
          ...t20Head(),
          sequence: t20Seq,
          recordDigest: `dig-${t20Seq}`,
          finalized: true,
          blocked: true,
          decisionDirection: t20Dir,
          cleanupStatus: t20CleanupStatus,
        }
      },
      cleanupRotationRetired: async args => {
        requireMockHead(args, t20Head())
        nativeCalls.push('cleanup')
        t20DoneCleanup.push('kanata-sqlite')
        t20PendingCleanup = t20Participants.filter(p => !t20DoneCleanup.includes(p))
        t20CleanupStatus = t20PendingCleanup.length === 0 ? 'COMPLETE' : 'PENDING'
        t20Seq += 1
        return { ...t20Head(), cleaned: true, blocked: t20CleanupStatus === 'PENDING', cleanupStatus: t20CleanupStatus }
      },
      confirmRotationCleanup: async args => {
        requireMockHead(args, t20Head())
        expect(args.completedParticipants).not.toContain('kanata-sqlite')
        nativeCalls.push('confirmCleanup')
        for (const p of args.completedParticipants || []) {
          if (!t20DoneCleanup.includes(p)) t20DoneCleanup.push(p)
        }
        t20PendingCleanup = t20Participants.filter(p => !t20DoneCleanup.includes(p))
        t20CleanupStatus = t20PendingCleanup.length === 0 ? 'COMPLETE' : 'PENDING'
        t20Seq += 1
        return {
          ...t20Head(),
          confirmed: true,
          blocked: t20CleanupStatus === 'PENDING',
          ready: t20CleanupStatus === 'COMPLETE',
          cleanupStatus: t20CleanupStatus,
        }
      },
      readRotationRecoveryMaterial: async () => ({
        version: 1,
        txnId: t20TxnId,
        ownerId: t20Owner,
        epoch: t20Epoch,
        chat: t20Payload?.chat || null,
        auth: t20Payload?.auth || null,
        passwords: t20Payload?.passwords || null,
      }),
      recoverRotationAuthoritative: async () => {
        nativeCalls.push('recover')
        t20State = 'FINALIZED'; t20Seq += 1
        return { recovered: t20CleanupStatus === 'COMPLETE', blocked: t20CleanupStatus === 'PENDING', decisionDirection: t20Dir || 'previous' }
      },
    }

    const phases = []
    const coordinator = buildCoordinator(auth, access, nativeBridge)
    const res = await coordinator.rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      onPhase: phase => phases.push(phase),
    })

    expect(res.finalized).toBe(true)
    expect(res.cleanupErrors).toEqual([])
    expect(phases).toEqual(['GATE', 'PREPARED', 'DECISION', 'FINALIZED', 'CLEANUP', 'OPEN'])
    expect(nativeCalls).toEqual(['gate', 'prepare', 'decision', 'apply', 'finalize', 'cleanup', 'confirmCleanup'])
    expect(res.slots['kanata-sqlite'].metadata.dekFingerprintBefore).toBe(res.slots['kanata-sqlite'].metadata.dekFingerprintAfter)

    // Temporary target slots & tx record must be cleaned up after FINALIZED.
    expect(env.preferences.has(STORAGE_KEYS.masterPasswordRotationTx)).toBe(false)
    expect(env.preferences.has(STORAGE_KEYS.masterPasswordVerifierTarget)).toBe(false)
    expect(env.preferences.has(STORAGE_KEYS.passwordVaultTarget)).toBe(false)
    expect(env.files.has(KANATA_ROTATION_TARGET_PATH)).toBe(false)
    expect(restoreState.blocked).toBe(false)
    expect(writerAdmission.isOpen()).toBe(true)

    // Old archive pages retired, 4 brand-new encrypted archive pages exist.
    const nextArchiveFiles = [...env.files.keys()].filter(k => k.startsWith(KANATA_ARCHIVE_DIRECTORY))
    expect(nextArchiveFiles).toHaveLength(4)
    expect(nextArchiveFiles.every(f => !prevArchiveFiles.includes(f))).toBe(true)

    // Cold restart with fresh Pinia: OLD_PWD must be rejected, NEW_PWD unlocks Auth, Vault, Kanata + all 4 archive pages!
    setActivePinia(createPinia())
    const freshAuth = useAuthStore()
    await freshAuth.loadAuthData({ checkBiometric: false })
    expect(await freshAuth.unlockWithPassword(OLD_PWD)).toBe(false)
    expect(await freshAuth.unlockWithPassword(NEW_PWD)).toBe(true)

    const freshAccess = useProtectedAccessStore()
    expect(await freshAccess.ensureModules()).toBe(true)
    const freshVault = usePasswordVaultStore()
    expect(freshVault.records.map(r => r.id)).toEqual(['vault-rec-1', 'vault-rec-2'])
    expect(freshVault.categories).toContain('金融')

    const freshKanata = useKanataStore()
    expect(freshKanata.snapshot.messages.length).toBeGreaterThanOrEqual(60)
    expect(freshKanata.snapshot.messageArchives).toHaveLength(4)
    const history = await freshKanata.readHistory({ worldId, conversationId, limit: 50 })
    expect(history.messages).toHaveLength(50)
    // Decrypting active Kanata primary with OLD_PWD must fail.
    expect(() => decryptKanataData(env.files.get(KANATA_DATA_PATH), OLD_PWD)).toThrow()
    // Decrypting active Vault with OLD_PWD must fail (either throw Malformed UTF-8 or empty plaintext).
    let oldVaultPlain = ''
    let oldVaultThrew = false
    try {
      oldVaultPlain = CryptoJS.AES.decrypt(env.preferences.get(STORAGE_KEYS.passwordVault), OLD_PWD).toString(CryptoJS.enc.Utf8)
    } catch {
      oldVaultThrew = true
    }
    expect(oldVaultThrew || oldVaultPlain === '').toBe(true)
  })

  it('FR-01: stale cleanup confirmation keeps the transaction blocked until an explicit recovery probe', async () => {
    const { auth, access } = await seedFullProtectedWorld({ withArchives: false })
    const bridge = createStrictNativeBridgeMock({ advanceAfterNativeCleanup: true })
    const coordinator = buildCoordinator(auth, access, bridge)

    await expect(coordinator.rotate({ currentPassword: OLD_PWD, newPassword: NEW_PWD }))
      .rejects.toMatchObject({ code: 'CAS_SEQUENCE_MISMATCH' })
    expect(bridge.getPendingCleanup()).toEqual(['auth', 'passwords', 'chat'])
    expect(bridge.calls.some(call => call.startsWith('confirmCleanup:'))).toBe(false)
    expect(env.preferences.has(STORAGE_KEYS.masterPasswordRotationTx)).toBe(true)
    expect(writerAdmission.isOpen()).toBe(false)

    setActivePinia(createPinia())
    const recoveryAuth = useAuthStore()
    recoveryAuth.setNativeRotationBridge(bridge)
    await recoveryAuth.loadAuthData({ checkBiometric: false })
    const recovery = buildCoordinator(recoveryAuth, useProtectedAccessStore(), bridge)
    await expect(recovery.recover(NEW_PWD)).resolves.toMatchObject({ recovered: true, direction: 'target' })
    expect(bridge.getCleanupStatus()).toBe('COMPLETE')
    expect(writerAdmission.isOpen()).toBe(true)
  })

  it('T05/T06/T07/T08/T09/T11: 各参与者及第2页归档写入失败在严格状态机 Native Bridge 下无假性 ROLLBACK_FAILED 并完整保留旧密码', { timeout: 30000 }, async () => {
    const failureCases = [
      { name: 'T07 Auth verifier target write failure', inject: () => { env.failPrefOnce = STORAGE_KEYS.masterPasswordVerifierTarget } },
      { name: 'T05 Vault target write failure', inject: () => { env.failPrefOnce = STORAGE_KEYS.passwordVaultTarget } },
      { name: 'T06 Chat target write failure', inject: () => { env.failFileOnce = 'rotation-target.enc' } },
      { name: 'T11 Chat 4-page archive failure on page 2', inject: () => { env.archiveWriteCount = 0; env.failArchiveWriteAtCount = 2 } },
    ]

    for (const testCase of failureCases) {
      env.preferences.clear()
      env.files.clear()
      setActivePinia(createPinia())
      const { auth, access } = await seedFullProtectedWorld({ withArchives: true })
      const prevArchiveFiles = [...env.files.keys()].filter(k => k.startsWith(KANATA_ARCHIVE_DIRECTORY)).sort()

      // Use STRICT Native Bridge state machine: verifies early JS participant failure cleanly converges
      // Native from GATE -> FINALIZED(previous) via recoverRotationAuthoritative without triggering ROLLBACK_FAILED!
      const strictBridge = createStrictNativeBridgeMock()
      testCase.inject()
      const coordinator = buildCoordinator(auth, access, strictBridge)
      await expect(coordinator.rotate({
        currentPassword: OLD_PWD,
        newPassword: NEW_PWD,
      })).rejects.toThrow()

      expect(strictBridge.getState()).toBe('FINALIZED')
      expect(strictBridge.calls).toContain('recover:GATE')
      expect(restoreState.blocked).toBe(false)
      expect(writerAdmission.isOpen()).toBe(true)
      expect((await probeMasterPasswordRotation()).pending).toBe(false)
      expect([...env.files.keys()].filter(k => k.startsWith(KANATA_ARCHIVE_DIRECTORY)).sort()).toEqual(prevArchiveFiles)

      // Fresh Pinia reload with OLD_PWD succeeds, NEW_PWD fails.
      setActivePinia(createPinia())
      const freshAuth = useAuthStore()
      await freshAuth.loadAuthData({ checkBiometric: false })
      expect(await freshAuth.unlockWithPassword(NEW_PWD)).toBe(false)
      expect(await freshAuth.unlockWithPassword(OLD_PWD)).toBe(true)
      const freshAccess = useProtectedAccessStore()
      expect(await freshAccess.ensureModules()).toBe(true)
      expect(usePasswordVaultStore().records).toHaveLength(2)
      expect(useKanataStore().snapshot.messageArchives).toHaveLength(4)
    }

    // T08 & T09: Native recovery verifier / SQLite envelope failure in strict Bridge reverses prepared JS participants.
    for (const errCode of ['RECOVERY_VERIFIER_WRITE_FAILED', 'SQLITE_ENVELOPE_WRITE_FAILED']) {
      env.preferences.clear()
      env.files.clear()
      setActivePinia(createPinia())
      const { auth, access } = await seedFullProtectedWorld({ withArchives: false })
      const strictBridgeFail = createStrictNativeBridgeMock({
        failPrepareError: Object.assign(new Error(errCode), { code: 'IO_FAILED' }),
      })
      const coord = buildCoordinator(auth, access, strictBridgeFail)
      await expect(coord.rotate({ currentPassword: OLD_PWD, newPassword: NEW_PWD })).rejects.toThrow(errCode)
      expect(strictBridgeFail.getState()).toBe('FINALIZED')
      expect(restoreState.blocked).toBe(false)
      expect(writerAdmission.isOpen()).toBe(true)
      expect(env.preferences.has(STORAGE_KEYS.masterPasswordVerifierTarget)).toBe(false)
      expect(env.preferences.has(STORAGE_KEYS.passwordVaultTarget)).toBe(false)
    }
  })

  it('T10: GATE 与 PREPARED 强杀 -> 冷启动恢复只能向 previous 收敛且拒绝 NEW_PWD', async () => {
    const { auth, access } = await seedFullProtectedWorld({ withArchives: true })
    const coordinator = buildCoordinator(auth, access)

    // Snapshot exact disk state at GATE and at PREPARED.
    let snapGatePrefs = null
    let snapGateFiles = null
    await expect(coordinator.rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: {
        afterGate: () => {
          snapGatePrefs = new Map(env.preferences)
          snapGateFiles = new Map(env.files)
          throw new Error('SIGKILL_AT_GATE')
        },
      },
    })).rejects.toThrow('SIGKILL_AT_GATE')

    // Restore GATE snapshot -> cold start recovers to previous with OLD_PWD and rejects NEW_PWD!
    env.preferences.clear(); for (const [k, v] of snapGatePrefs) env.preferences.set(k, v)
    env.files.clear(); for (const [k, v] of snapGateFiles) env.files.set(k, v)
    expect((await probeMasterPasswordRotation()).state).toBe(ROTATION_TX_STATE.GATE)
    setActivePinia(createPinia())
    const gateAuth = useAuthStore(); await gateAuth.loadAuthData({ checkBiometric: false })
    const gateCoord = buildCoordinator(gateAuth, useProtectedAccessStore())
    await expect(gateCoord.recover(NEW_PWD)).rejects.toThrow()
    const gateRec = await gateCoord.recover(OLD_PWD)
    expect(gateRec.recovered).toBe(true)
    expect(gateRec.direction).toBe('previous')

    // Now test SIGKILL right after PREPARED!
    setActivePinia(createPinia())
    const a2 = useAuthStore(); await a2.loadAuthData({ checkBiometric: false }); await a2.unlockWithPassword(OLD_PWD)
    const ac2 = useProtectedAccessStore(); await ac2.ensureModules()
    const coord2 = buildCoordinator(a2, ac2)
    let snapPrefs = null
    let snapFiles = null
    await expect(coord2.rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: {
        afterPrepared: () => {
          snapPrefs = new Map(env.preferences)
          snapFiles = new Map(env.files)
          throw new Error('SNAP_PREPARED')
        },
      },
    })).rejects.toThrow('SNAP_PREPARED')

    env.preferences.clear(); for (const [k, v] of snapPrefs) env.preferences.set(k, v)
    env.files.clear(); for (const [k, v] of snapFiles) env.files.set(k, v)
    const capturedPrepared = await probeMasterPasswordRotation()
    expect(capturedPrepared.pending).toBe(true)
    expect(capturedPrepared.state).toBe(ROTATION_TX_STATE.PREPARED)

    // Cold-start recovery with NEW_PWD MUST fail; OLD_PWD converges cleanly to previous!
    setActivePinia(createPinia())
    const recAuth = useAuthStore(); await recAuth.loadAuthData({ checkBiometric: false })
    const recAccess = useProtectedAccessStore()
    const recCoord = buildCoordinator(recAuth, recAccess)
    await expect(recCoord.recover(NEW_PWD)).rejects.toThrow()
    const recResult = await recCoord.recover(OLD_PWD)
    expect(recResult.recovered).toBe(true)
    expect(recResult.direction).toBe('previous')
    expect((await probeMasterPasswordRotation()).pending).toBe(false)
    expect(await recAuth.unlockWithPassword(OLD_PWD)).toBe(true)
    expect(await recAccess.ensureModules()).toBe(true)
    expect(useKanataStore().snapshot.messageArchives).toHaveLength(4)
  })

  it('T12/T13/T14/T17/T18: DECISION/beforeFinalized/afterFinalized 强杀只向 target 收敛、preparedDigest 篡改拒绝、冷启动认证与 cleanup 幂等', async () => {
    const { auth, access } = await seedFullProtectedWorld({ withArchives: true })
    const coordinator = buildCoordinator(auth, access)

    let snapAfterDecisionPrefs = null
    let snapAfterDecisionFiles = null
    await expect(coordinator.rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: {
        afterDecision: () => {
          snapAfterDecisionPrefs = new Map(env.preferences)
          snapAfterDecisionFiles = new Map(env.files)
          throw new Error('SIGKILL_AFTER_DECISION')
        },
      },
    })).rejects.toMatchObject({ postDecision: true })

    // Verify disk state is DECISION(target) and ordinary writes remain blocked!
    const probed = await probeMasterPasswordRotation()
    expect(probed.pending).toBe(true)
    expect(probed.state).toBe(ROTATION_TX_STATE.DECISION)
    expect(probed.decisionDirection).toBe('target')
    expect(writerAdmission.isOpen()).toBe(false)

    // Tampered preparedDigest on DECISION(target) MUST fail closed!
    const tampered = { ...probed.record, preparedDigest: '00'.repeat(32) }
    env.preferences.set(STORAGE_KEYS.masterPasswordRotationTx, JSON.stringify(tampered))
    setActivePinia(createPinia())
    const tamperAuth = useAuthStore(); await tamperAuth.loadAuthData({ checkBiometric: false })
    await expect(buildCoordinator(tamperAuth, useProtectedAccessStore()).recover(NEW_PWD))
      .rejects.toMatchObject({ code: 'PREPARED_DIGEST_MISMATCH' })

    // Restore exact post-DECISION disk snapshot and verify cold-start auth accepts ONLY NEW_PWD (rejects OLD_PWD)!
    env.preferences.clear(); for (const [k, v] of snapAfterDecisionPrefs) env.preferences.set(k, v)
    env.files.clear(); for (const [k, v] of snapAfterDecisionFiles) env.files.set(k, v)
    setActivePinia(createPinia())
    const recAuth = useAuthStore(); await recAuth.loadAuthData({ checkBiometric: false })
    expect(await recAuth.unlockWithPassword(OLD_PWD, { unlockApp: false })).toBe(false)
    expect(await recAuth.unlockWithPassword(NEW_PWD, { unlockApp: false })).toBe(true)

    const recAccess = useProtectedAccessStore()
    const recCoord = buildCoordinator(recAuth, recAccess)

    // Attempting recovery with OLD_PWD after DECISION(target) MUST fail (never roll back to previous!).
    await expect(recCoord.recover(OLD_PWD)).rejects.toThrow()
    expect((await probeMasterPasswordRotation()).decisionDirection).toBe('target')

    // Cold-start recovery with NEW_PWD converges forward to target!
    const rec1 = await recCoord.recover(NEW_PWD)
    expect(rec1.recovered).toBe(true)
    expect(rec1.direction).toBe('target')
    expect(writerAdmission.isOpen()).toBe(true)
    expect(restoreState.blocked).toBe(false)

    // T14/T17/T18: Crash right after FINALIZED before CLEANUP -> repeated finalize/cleanup is idempotent!
    env.preferences.set(STORAGE_KEYS.masterPasswordRotationTx, JSON.stringify({
      ...probed.record,
      state: ROTATION_TX_STATE.FINALIZED,
      decisionDirection: 'target',
    }))
    const recFinalized = await recCoord.recover(NEW_PWD)
    expect(recFinalized.recovered).toBe(true)
    expect(recFinalized.alreadyFinalized).toBe(true)
    expect(recFinalized.direction).toBe('target')

    const rec2 = await recCoord.recover(NEW_PWD)
    expect(rec2.recovered).toBe(true)
    expect(rec2.alreadyClean).toBe(true)

    // Verify NEW_PWD unlocks all data including all 4 archive pages, OLD_PWD rejected.
    setActivePinia(createPinia())
    const finalAuth = useAuthStore(); await finalAuth.loadAuthData({ checkBiometric: false })
    expect(await finalAuth.unlockWithPassword(OLD_PWD)).toBe(false)
    expect(await finalAuth.unlockWithPassword(NEW_PWD)).toBe(true)
    const finalAccess = useProtectedAccessStore()
    expect(await finalAccess.ensureModules()).toBe(true)
    expect(usePasswordVaultStore().records.map(r => r.id)).toEqual(['vault-rec-1', 'vault-rec-2'])
    expect(useKanataStore().snapshot.messageArchives).toHaveLength(4)
  })

  it('T15: rollbackFailed 持久化后持续 blocked，阻断普通写入，真正保留双槽材料且跨重启保持阻断', async () => {
    const { auth, access } = await seedFullProtectedWorld({ withArchives: false })
    const coordinator = buildCoordinator(auth, access)

    // Let auth prepare target verifier slot first, then fail passwords target write AND corrupt/block rollback verification!
    env.failPrefOnce = STORAGE_KEYS.passwordVaultTarget
    const origRollback = auth.rollbackPasswordRotation
    let t15Handle = null
    try {
      await expect(changeMasterPasswordTransaction({
        currentPassword: OLD_PWD,
        newPassword: NEW_PWD,
        participants: [
          {
            id: 'auth',
            prepare: ctx => auth.preparePasswordRotation(ctx),
            verifyTarget: ctx => auth.verifyPasswordRotationTarget(ctx),
            commitTarget: ctx => auth.commitPasswordRotation(ctx),
            rollbackPrepared: async () => { throw new Error('INJECTED_AUTH_ROLLBACK_FAIL') },
          },
          {
            id: 'passwords',
            prepare: async () => { throw new Error('INJECTED_VAULT_PREPARE_FAIL') },
            commitTarget: async () => {},
            rollbackPrepared: async () => {},
          },
        ],
        durableControl: {
          enterGate: async () => {
            restoreState.blocked = true
            await writerAdmission.closeAndDrain({ reason: 't15_test' })
            t15Handle = writerAdmission.issueExclusiveTxToken('t15_test')
            return { lease: t15Handle.token }
          },
          persistPrepared: async () => {},
          persistDecision: async () => {},
          persistFinalized: async () => {},
          persistRollbackFailed: async rec => {
            env.preferences.set(STORAGE_KEYS.masterPasswordRotationTx, JSON.stringify(rec))
            restoreState.blocked = true
          },
          reopenAfterFinalized: async () => {},
        },
      })).rejects.toMatchObject({ rollbackFailed: true })
    } finally {
      t15Handle?.revoke()
    }
    void origRollback

    // BOTH previous AND target auth verifier slots MUST remain preserved on disk!
    expect(env.preferences.has(STORAGE_KEYS.masterPasswordVerifier)).toBe(true)
    expect(env.preferences.has(STORAGE_KEYS.masterPasswordVerifierTarget)).toBe(true)
    expect(restoreState.blocked).toBe(true)
    expect(writerAdmission.isOpen()).toBe(false)

    // Cross-restart fresh Pinia probe MUST remain blocked & reject rotate/recover!
    setActivePinia(createPinia())
    const freshAuth = useAuthStore(); await freshAuth.loadAuthData({ checkBiometric: false })
    const freshCoord = buildCoordinator(freshAuth, useProtectedAccessStore())
    const probed = await probeMasterPasswordRotation()
    expect(probed.rollbackFailed).toBe(true)
    expect(probed.state).toBe(ROTATION_TX_STATE.ROLLBACK_FAILED)
    await expect(preferenceStorage.set({ key: 'my_theme_settings', value: '{}' }))
      .rejects.toMatchObject({ code: 'WRITER_ADMISSION_CLOSED' })
    await expect(freshCoord.rotate({ currentPassword: OLD_PWD, newPassword: NEW_PWD }))
      .rejects.toMatchObject({ rollbackFailed: true })
    await expect(freshCoord.recover(OLD_PWD))
      .rejects.toMatchObject({ rollbackFailed: true })
    void coordinator
  })

  it('T16: Bridge 回调丢失（无回应/抛错）后可通过幂等冷启动恢复收敛', async () => {
    const { auth, access } = await seedFullProtectedWorld({ withArchives: false })
    const flakyBridge = createStrictNativeBridgeMock()
    let applyDropOnce = true
    const origApply = flakyBridge.applyRotationTarget
    flakyBridge.applyRotationTarget = async args => {
      await origApply(args)
      if (applyDropOnce) {
        applyDropOnce = false
        throw Object.assign(new Error('BRIDGE_CALLBACK_LOST'), { code: 'BRIDGE_CALLBACK_LOST' })
      }
      return { applied: true }
    }

    const coord = buildCoordinator(auth, access, flakyBridge)
    await expect(coord.rotate({ currentPassword: OLD_PWD, newPassword: NEW_PWD }))
      .rejects.toMatchObject({ postDecision: true })

    const rec = await coord.recover(NEW_PWD)
    expect(rec.recovered).toBe(true)
    expect(rec.direction).toBe('target')
    expect(restoreState.blocked).toBe(false)
    expect(writerAdmission.isOpen()).toBe(true)
  })

  it('RV01-01: SIGKILL_AFTER_NATIVE_DECISION_BEFORE_JS_DECISION 跨重启只能拒绝旧密码并向 target 幂等收敛', { timeout: 30000 }, async () => {
    env.isNative = true
    env.biometricAvailable = true
    env.biometricSaved = true
    const { auth, access, worldId, conversationId } = await seedFullProtectedWorld({ withArchives: true })
    await auth.refreshBiometricAvailability()
    expect(await auth.enableBiometricUnlock()).toBe(true)

    const nativeStateMachine = createStrictNativeBridgeMock()
    let capturedSnap = null
    // Simulate Native committing DECISION(target) cleanly, while process dies (ENOSPC/SIGKILL) before JS persists DECISION(target).
    const baseBridge = {
      ...nativeStateMachine,
      commitRotationDecision: async args => {
        const res = await nativeStateMachine.commitRotationDecision(args)
        env.failPrefOnce = STORAGE_KEYS.masterPasswordRotationTx
        return res
      },
    }
    const coord1 = buildCoordinator(auth, access, baseBridge)
    await expect(coord1.rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
    })).rejects.toMatchObject({ postDecision: true })

    // Verify exact split-brain persisted state on disk: Native = DECISION(target), JS = PREPARED!
    const nativeSnapAfterCrash = await nativeStateMachine.probeState()
    expect(nativeSnapAfterCrash.state).toBe('DECISION')
    expect(nativeSnapAfterCrash.decisionDirection).toBe('target')
    const rawJsAfterCrash = JSON.parse(env.preferences.get(STORAGE_KEYS.masterPasswordRotationTx))
    expect(rawJsAfterCrash.state).toBe('PREPARED')
    expect(restoreState.blocked).toBe(true)
    expect(writerAdmission.isOpen()).toBe(false)
    capturedSnap = {
      prefs: new Map(env.preferences),
      files: new Map(env.files),
    }

    // Cold-start simulation with fresh Pinia stores & Native bridge!
    setActivePinia(createPinia())
    const coldAuth = useAuthStore()
    coldAuth.setNativeRotationBridge(nativeStateMachine)
    await coldAuth.loadAuthData({ checkBiometric: true })
    expect(coldAuth.hasPendingRotation).toBe(true)
    expect(coldAuth.canUnlockWithBiometric).toBe(false)
    // Old password & biometric MUST be rejected; new password MUST be accepted via authoritative Target verifier!
    expect(await coldAuth.unlockWithPassword(OLD_PWD)).toBe(false)
    expect(await coldAuth.unlockWithBiometric()).toBe(false)
    expect(await coldAuth.unlockWithPassword(NEW_PWD)).toBe(true)

    const coldAccess = useProtectedAccessStore()
    const coldCoord = buildCoordinator(coldAuth, coldAccess, nativeStateMachine)
    const coldProbe = await coldCoord.probe()
    expect(coldProbe.pending).toBe(true)
    expect(coldProbe.direction).toBe('target')
    expect(coldProbe.unlockMode).toBe('TARGET')
    expect(coldProbe.action).toBe('RECONCILE_TARGET_FROM_NATIVE')

    // Attempting recovery with OLD_PWD MUST fail!
    await expect(coldCoord.recover(OLD_PWD)).rejects.toMatchObject({ code: 'AUTH_FAILED' })
    expect(nativeStateMachine.getState()).toBe('DECISION')

    // Recover with NEW_PWD -> converges Auth, Vault, Chat + 4 Archive pages & Native SQLite to target!
    const rec1 = await coldCoord.recover(NEW_PWD)
    expect(rec1.recovered).toBe(true)
    expect(rec1.direction).toBe('target')
    expect(rec1.reconciledFromNative).toBe(true)
    expect(nativeStateMachine.getState()).toBe('FINALIZED')
    expect(restoreState.blocked).toBe(false)
    expect(writerAdmission.isOpen()).toBe(true)

    // Simulate second crash recovery replay (idempotency)!
    const rec2 = await coldCoord.recover(NEW_PWD)
    expect(rec2.recovered).toBe(true)
    expect(rec2.alreadyClean).toBe(true)
    expect(writerAdmission.isOpen()).toBe(true)

    // Fresh reload after convergence: OLD_PWD rejected, NEW_PWD unlocks all protected domains intact!
    setActivePinia(createPinia())
    const verifyAuth = useAuthStore()
    verifyAuth.setNativeRotationBridge(nativeStateMachine)
    await verifyAuth.loadAuthData({ checkBiometric: false })
    expect(await verifyAuth.unlockWithPassword(OLD_PWD)).toBe(false)
    expect(await verifyAuth.unlockWithPassword(NEW_PWD)).toBe(true)
    const verifyAccess = useProtectedAccessStore()
    expect(await verifyAccess.ensureModules()).toBe(true)
    expect(usePasswordVaultStore().records.map(r => r.id)).toEqual(['vault-rec-1', 'vault-rec-2'])
    const finalKanata = useKanataStore()
    expect(finalKanata.snapshot.messageArchives).toHaveLength(4)
    const hist = await finalKanata.readHistory({ worldId, conversationId, limit: 50 })
    expect(hist.messages).toHaveLength(50)
    void capturedSnap
  })

  it('RV01-02: Native DECISION 已落盘但 Bridge 返回异常 & Bridge 调用前失败的精确区分', { timeout: 30000 }, async () => {
    const { auth, access } = await seedFullProtectedWorld({ withArchives: false })
    // Case A: Native commits DECISION(target) natively BEFORE Bridge throws exception back to JS!
    const callbackLostBridge = createStrictNativeBridgeMock({
      failCommitDecisionAfterPersistError: Object.assign(new Error('BRIDGE_CALLBACK_DROPPED'), { code: 'BRIDGE_CALLBACK_LOST' }),
    })
    const coordA = buildCoordinator(auth, access, callbackLostBridge)
    await expect(coordA.rotate({ currentPassword: OLD_PWD, newPassword: NEW_PWD }))
      .rejects.toMatchObject({ postDecision: true, nativeDecisionConfirmed: true })
    // Must forbid previous rollback; Native stays in DECISION(target), JS blocked!
    expect(callbackLostBridge.getState()).toBe('DECISION')
    expect(callbackLostBridge.calls).not.toContain('recover:DECISION')
    expect(restoreState.blocked).toBe(true)
    expect(writerAdmission.isOpen()).toBe(false)
    expect(await auth.unlockWithPassword(OLD_PWD, { unlockApp: false, nativeBridge: callbackLostBridge })).toBe(false)
    expect(await auth.unlockWithPassword(NEW_PWD, { unlockApp: false, nativeBridge: callbackLostBridge })).toBe(true)
    const recA = await coordA.recover(NEW_PWD)
    expect(recA.recovered).toBe(true)
    expect(recA.direction).toBe('target')
    expect(restoreState.blocked).toBe(false)

    // Case B: Bridge fails BEFORE Native persists DECISION (re-probe proves still PREPARED) -> safely rolls back to previous!
    env.preferences.clear(); env.files.clear(); setActivePinia(createPinia())
    const { auth: authB, access: accessB } = await seedFullProtectedWorld({ withArchives: false })
    const preDecisionFailBridge = createStrictNativeBridgeMock({
      failCommitDecisionBeforePersistError: Object.assign(new Error('IPC_REJECTED_BEFORE_WRITE'), { code: 'IPC_ERROR' }),
    })
    const coordB = buildCoordinator(authB, accessB, preDecisionFailBridge)
    await expect(coordB.rotate({ currentPassword: OLD_PWD, newPassword: NEW_PWD })).rejects.toMatchObject({ code: 'IPC_ERROR' })
    expect(preDecisionFailBridge.getState()).toBe('FINALIZED')
    expect(restoreState.blocked).toBe(false)
    expect(await authB.unlockWithPassword(OLD_PWD)).toBe(true)
  })

  it('RV01-03: 跨层异常与身份冲突（JS-target/Native-abnormal、txnId/ownerId/epoch/preparedDigest 不一致、重放旧事务）全 Fail-Closed', { timeout: 30000 }, async () => {
    const { auth, access } = await seedFullProtectedWorld({ withArchives: false })
    const bridge = createStrictNativeBridgeMock()
    const coord = buildCoordinator(auth, access, bridge)
    let prepSnapPrefs = null
    let baseNative = null
    await expect(coord.rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: {
        afterPrepared: () => {
          prepSnapPrefs = new Map(env.preferences)
          baseNative = bridge.getSnapshot()
          throw new Error('SNAP_PREPARED_FOR_MATRIX')
        },
      },
    })).rejects.toThrow('SNAP_PREPARED_FOR_MATRIX')

    const baseJsRecord = JSON.parse(prepSnapPrefs.get(STORAGE_KEYS.masterPasswordRotationTx))
    const rolledBackNative = bridge.getSnapshot()

    const expectConflictFailClosed = async ({ jsRecordOverride, nativeOverride, expectedReason }) => {
      env.preferences.clear()
      for (const [k, v] of prepSnapPrefs) env.preferences.set(k, v)
      if (jsRecordOverride !== undefined) {
        env.preferences.set(STORAGE_KEYS.masterPasswordRotationTx, JSON.stringify(jsRecordOverride))
      }
      const probeBridge = {
        ...bridge,
        probeState: async () => nativeOverride,
      }
      setActivePinia(createPinia())
      const freshAuth = useAuthStore()
      freshAuth.setNativeRotationBridge(probeBridge)
      await freshAuth.loadAuthData({ checkBiometric: false })
      expect(await freshAuth.unlockWithPassword(OLD_PWD, { unlockApp: false })).toBe(false)
      expect(await freshAuth.unlockWithPassword(NEW_PWD, { unlockApp: false })).toBe(false)
      const freshCoord = buildCoordinator(freshAuth, useProtectedAccessStore(), probeBridge)
      await expect(freshCoord.recover(NEW_PWD)).rejects.toMatchObject({ conflict: true, code: expectedReason })
      expect(restoreState.blocked).toBe(true)
      expect(writerAdmission.isOpen()).toBe(false)
      // Dual-slot verifiers must remain untouched on disk!
      expect(env.preferences.has(STORAGE_KEYS.masterPasswordVerifier)).toBe(true)
      expect(env.preferences.has(STORAGE_KEYS.masterPasswordVerifierTarget)).toBe(true)
    }

    // 1. JS DECISION(target) while Native stayed PREPARED (JS persisted without Native DECISION)
    await expectConflictFailClosed({
      jsRecordOverride: { ...baseJsRecord, state: ROTATION_TX_STATE.DECISION, decisionDirection: 'target' },
      nativeOverride: baseNative,
      expectedReason: 'JS_DECIDED_WITHOUT_NATIVE_DECISION',
    })
    // 1b. JS DECISION(target) while Native already rolled back to FINALIZED(previous)
    await expectConflictFailClosed({
      jsRecordOverride: { ...baseJsRecord, state: ROTATION_TX_STATE.DECISION, decisionDirection: 'target' },
      nativeOverride: rolledBackNative,
      expectedReason: 'CROSS_LAYER_DIRECTION_CONFLICT',
    })
    // 2. Native DECISION(target) with txnId mismatch
    await expectConflictFailClosed({
      nativeOverride: {
        ...baseNative,
        state: 'DECISION',
        decisionDirection: 'target',
        txnId: 'foreign-txn',
        headRecord: { ...baseNative.headRecord, state: 'DECISION', decisionDirection: 'target', txnId: 'foreign-txn' },
      },
      expectedReason: 'CROSS_LAYER_TXN_ID_MISMATCH',
    })
    // 3. ownerId mismatch
    await expectConflictFailClosed({
      nativeOverride: {
        ...baseNative,
        state: 'DECISION',
        decisionDirection: 'target',
        ownerId: 'evil-owner',
        headRecord: { ...baseNative.headRecord, state: 'DECISION', decisionDirection: 'target', ownerId: 'evil-owner' },
      },
      expectedReason: 'CROSS_LAYER_OWNER_MISMATCH',
    })
    // 4. epoch stale / mismatch
    await expectConflictFailClosed({
      nativeOverride: {
        ...baseNative,
        state: 'DECISION',
        decisionDirection: 'target',
        epoch: baseNative.epoch + 5,
        headRecord: { ...baseNative.headRecord, state: 'DECISION', decisionDirection: 'target', epoch: baseNative.epoch + 5 },
      },
      expectedReason: 'CROSS_LAYER_EPOCH_MISMATCH',
    })
    // 5. Native preparedDigest drifted
    await expectConflictFailClosed({
      nativeOverride: {
        ...baseNative,
        state: 'DECISION',
        decisionDirection: 'target',
        preparedDigest: 'ff'.repeat(32),
        headRecord: { ...baseNative.headRecord, state: 'DECISION', decisionDirection: 'target', preparedDigest: 'ff'.repeat(32) },
      },
      expectedReason: 'NATIVE_PREPARED_DIGEST_MISMATCH',
    })
    // 5b. Native top-level vs headRecord spoofing
    await expectConflictFailClosed({
      nativeOverride: { ...baseNative, state: 'DECISION', decisionDirection: 'target', txnId: 'spoofed-top-only' },
      expectedReason: 'NATIVE_CONTROL_HEADER_INVALID',
    })
    // 6. JS preparedDigest tampered
    await expectConflictFailClosed({
      jsRecordOverride: { ...baseJsRecord, preparedDigest: 'aa'.repeat(32) },
      nativeOverride: {
        ...baseNative,
        state: 'DECISION',
        decisionDirection: 'target',
        headRecord: { ...baseNative.headRecord, state: 'DECISION', decisionDirection: 'target' },
      },
      expectedReason: 'PREPARED_DIGEST_MISMATCH',
    })
    // 7. Replay old transaction record after Native already moved to newer txn/finalized state
    await expectConflictFailClosed({
      nativeOverride: {
        ...baseNative,
        state: 'FINALIZED',
        blocked: false,
        recoveryAction: 'READY',
        txnId: 'newer-txn-999',
        epoch: baseNative.epoch + 1,
        decisionDirection: 'target',
        cleanupStatus: 'COMPLETE',
        cleanupPendingParticipants: [],
        cleanupCompletedParticipants: ['auth', 'passwords', 'chat', 'kanata-sqlite'],
        headRecord: {
          ...baseNative.headRecord,
          state: 'FINALIZED',
          txnId: 'newer-txn-999',
          epoch: baseNative.epoch + 1,
          decisionDirection: 'target',
          cleanupStatus: 'COMPLETE',
          cleanupPendingParticipants: [],
          cleanupCompletedParticipants: ['auth', 'passwords', 'chat', 'kanata-sqlite'],
        },
      },
      expectedReason: 'CROSS_LAYER_TXN_ID_MISMATCH',
    })
  })

  it('T19: 生物凭据刷新失败安全清除 binding 并禁用生物入口，主密码解锁保持有效', async () => {
    env.isNative = true
    env.biometricAvailable = true
    env.biometricSaved = true
    const { auth, access } = await seedFullProtectedWorld({ withArchives: false })
    await auth.refreshBiometricAvailability()
    // Simulate previously enabled biometric unlock.
    expect(await auth.enableBiometricUnlock()).toBe(true)
    expect(auth.biometricCredentialReady).toBe(true)

    // Inject biometric credential store failure during rotation commit.
    env.failBiometricStore = true
    const coordinator = buildCoordinator(auth, access)
    const res = await coordinator.rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
    })

    expect(res.finalized).toBe(true)
    expect(res.biometricAttempted).toBe(true)
    expect(res.biometricReady).toBe(false)
    expect(auth.biometricCredentialReady).toBe(false)
    // Must NEVER call NativeBiometric.deleteCredentials() (which clears Android shared prefs & wipes API key)!
    expect(env.biometricDeleteCalls).toBe(0)
    expect(env.preferences.has(STORAGE_KEYS.masterPasswordBiometricBinding)).toBe(false)

    // Master password unlock still works cleanly for all protected data!
    auth.lockApp()
    expect(await auth.unlockWithPassword(NEW_PWD)).toBe(true)
    expect(await access.ensureModules()).toBe(true)
    expect(usePasswordVaultStore().records).toHaveLength(2)
  })

  it('协议契约：逆序补偿顺序与未知协议版本 Fail-Closed 校验', async () => {
    const order = []
    const dummyControl = {
      enterGate: async () => ({}),
      persistPrepared: async () => {},
      persistDecision: async () => {},
      persistFinalized: async () => {},
      persistRollbackFailed: async () => {},
      reopenAfterFinalized: async () => {},
    }
    const makeParticipant = (id, shouldFail = false) => ({
      id,
      prepare: async () => {
        order.push(`prepare:${id}`)
        if (shouldFail) throw new Error(`FAIL:${id}`)
        return { participantId: id, previousSlot: `prev:${id}`, targetSlot: `targ:${id}`, targetDigest: `dig:${id}` }
      },
      commitTarget: async () => {},
      rollbackPrepared: async () => { order.push(`rollback:${id}`) },
    })

    await expect(changeMasterPasswordTransaction({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      participants: [makeParticipant('p1'), makeParticipant('p2'), makeParticipant('p3', true)],
      durableControl: dummyControl,
    })).rejects.toThrow('FAIL:p3')

    expect(order).toEqual([
      'prepare:p1', 'prepare:p2', 'prepare:p3',
      'rollback:p3', 'rollback:p2', 'rollback:p1',
    ])

    // Unknown future protocol version must fail closed on probe!
    env.preferences.set(STORAGE_KEYS.masterPasswordRotationTx, JSON.stringify({
      protocolVersion: 99,
      transactionId: 'rot-future',
      state: 'DECISION',
    }))
    await expect(probeMasterPasswordRotation()).rejects.toMatchObject({
      code: 'UNSUPPORTED_ROTATION_PROTOCOL_VERSION',
    })
  })

  it('RV01-05: RECOVER_TARGET_NATIVE_ONLY 收敛全部 JS 域并拒绝缺目标槽时的 OLD_PW 绕过', { timeout: 30000 }, async () => {
    const { auth, access, worldId, conversationId } = await seedFullProtectedWorld({ withArchives: true })
    const nativeStateMachine = createStrictNativeBridgeMock()
    const baseBridge = {
      ...nativeStateMachine,
      commitRotationDecision: async args => {
        const res = await nativeStateMachine.commitRotationDecision(args)
        env.failPrefOnce = STORAGE_KEYS.masterPasswordRotationTx
        return res
      },
    }
    const coord1 = buildCoordinator(auth, access, baseBridge)
    await expect(coord1.rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      ownerId: 'custom-caller-owner',
    })).rejects.toMatchObject({ postDecision: true })

    // Verify requested ownerId propagated through gate/decision.
    expect((await nativeStateMachine.probeState()).ownerId).toBe('custom-caller-owner')

    // Simulate loss of JS control record while Native holds authoritative DECISION(target).
    const savedTargetVerifier = env.preferences.get(STORAGE_KEYS.masterPasswordVerifierTarget)
    env.preferences.delete(STORAGE_KEYS.masterPasswordRotationTx)

    // Case A: Even if masterPasswordVerifierTarget is also deleted while primary holds OLD_PWD,
    // unlockWithPassword MUST fail closed and NEVER accept OLD_PWD!
    env.preferences.delete(STORAGE_KEYS.masterPasswordVerifierTarget)
    setActivePinia(createPinia())
    const noTargetVerifierAuth = useAuthStore()
    noTargetVerifierAuth.setNativeRotationBridge(nativeStateMachine)
    await noTargetVerifierAuth.loadAuthData({ checkBiometric: false })
    expect(await noTargetVerifierAuth.unlockWithPassword(OLD_PWD)).toBe(false)
    expect(await noTargetVerifierAuth.unlockWithPassword(NEW_PWD)).toBe(false)

    // Restore target verifier and also verify transactionId mismatch rejects cleanly.
    const parsedTarget = JSON.parse(savedTargetVerifier)
    env.preferences.set(STORAGE_KEYS.masterPasswordVerifierTarget, JSON.stringify({
      ...parsedTarget,
      transactionId: undefined,
    }))
    expect(await noTargetVerifierAuth.unlockWithPassword(NEW_PWD)).toBe(false)

    // Case B: Corrupt Vault target slot during RECOVER_TARGET_NATIVE_ONLY -> MUST throw and keep blocked & closed!
    env.preferences.set(STORAGE_KEYS.masterPasswordVerifierTarget, savedTargetVerifier)
    const savedVaultTarget = env.preferences.get(STORAGE_KEYS.passwordVaultTarget)
    env.preferences.delete(STORAGE_KEYS.passwordVaultTarget)

    setActivePinia(createPinia())
    const failAccess = useProtectedAccessStore()
    const failAuth = useAuthStore()
    failAuth.setNativeRotationBridge(nativeStateMachine)
    await failAuth.loadAuthData({ checkBiometric: false })
    expect(await failAuth.unlockWithPassword(OLD_PWD)).toBe(false)
    expect(await failAuth.unlockWithPassword(NEW_PWD)).toBe(true)
    const failCoord = buildCoordinator(failAuth, failAccess, nativeStateMachine)
    const failProbe = await failCoord.probe()
    expect(failProbe.action).toBe('RECOVER_TARGET_NATIVE_ONLY')
    await expect(failCoord.recover(NEW_PWD)).rejects.toThrow(/VAULT_ACTIVE_TARGET_DECRYPT_FAILED|Malformed UTF-8 data|VAULT_TARGET_MISSING/)
    expect(restoreState.blocked).toBe(true)
    expect(writerAdmission.isOpen()).toBe(false)
    expect(nativeStateMachine.getState()).toBe('DECISION')

    // Seed an unreferenced orphan archive page alongside previous + target archives before Native-only recovery.
    const orphanArchivePath = `${KANATA_ARCHIVE_DIRECTORY}/${'de'.repeat(32)}.enc`
    env.files.set(orphanArchivePath, 'orphan-corrupt-payload')
    expect([...env.files.keys()].filter(k => k.startsWith(KANATA_ARCHIVE_DIRECTORY))).toHaveLength(9)

    // Case C: Restore intact Vault target slot -> RECOVER_TARGET_NATIVE_ONLY converges ALL domains (Auth, Vault, Chat+Archives, Native SQLite)!
    env.preferences.set(STORAGE_KEYS.passwordVaultTarget, savedVaultTarget)
    const rec = await failCoord.recover(NEW_PWD)
    expect(rec.recovered).toBe(true)
    expect(rec.direction).toBe('target')
    expect(rec.cleanupErrors).toEqual([])
    expect(nativeStateMachine.getState()).toBe('FINALIZED')
    expect(restoreState.blocked).toBe(false)
    expect(writerAdmission.isOpen()).toBe(true)
    expect(env.preferences.has(STORAGE_KEYS.masterPasswordVerifierTarget)).toBe(false)
    expect(env.preferences.has(STORAGE_KEYS.passwordVaultTarget)).toBe(false)

    setActivePinia(createPinia())
    const verifyAuth = useAuthStore()
    verifyAuth.setNativeRotationBridge(nativeStateMachine)
    await verifyAuth.loadAuthData({ checkBiometric: false })
    expect(await verifyAuth.unlockWithPassword(OLD_PWD)).toBe(false)
    expect(await verifyAuth.unlockWithPassword(NEW_PWD)).toBe(true)
    const verifyAccess = useProtectedAccessStore()
    expect(await verifyAccess.ensureModules()).toBe(true)
    expect(usePasswordVaultStore().records.map(r => r.id)).toEqual(['vault-rec-1', 'vault-rec-2'])
    const finalKanata = useKanataStore()
    expect(finalKanata.snapshot.messageArchives).toHaveLength(4)
    const targetArchivePaths = finalKanata.snapshot.messageArchives
      .map(page => `${KANATA_ARCHIVE_DIRECTORY}/${page.key}.enc`)
      .sort()
    const afterRecoveryArchivePaths = [...env.files.keys()]
      .filter(k => k.startsWith(KANATA_ARCHIVE_DIRECTORY))
      .sort()
    expect(afterRecoveryArchivePaths).toEqual(targetArchivePaths)
    expect(env.files.has(orphanArchivePath)).toBe(false)
    expect(env.files.has(KANATA_ROTATION_TARGET_PATH)).toBe(false)
    const hist = await finalKanata.readHistory({ worldId, conversationId, limit: 50 })
    expect(hist.messages).toHaveLength(50)

    // Calling cleanupPasswordRotation without an authoritative slot/binding MUST fail closed (R3-01).
    await expect(finalKanata.cleanupPasswordRotation({ direction: 'target', password: NEW_PWD, slot: null }))
      .rejects.toMatchObject({ code: 'KANATA_ROTATION_BINDING_MISSING' })
    expect([...env.files.keys()].filter(k => k.startsWith(KANATA_ARCHIVE_DIRECTORY)).sort()).toEqual(targetArchivePaths)

    // Repeated cold-start / idempotent recovery & cleanup with authoritative Native binding NEVER deletes valid target archives!
    const mat = await nativeStateMachine.readRotationRecoveryMaterial({
      txnId: (await nativeStateMachine.probeState()).txnId,
      ownerId: (await nativeStateMachine.probeState()).ownerId,
      epoch: (await nativeStateMachine.probeState()).epoch,
    })
    await finalKanata.cleanupPasswordRotation({
      direction: 'target',
      password: NEW_PWD,
      slot: {
        participantId: 'chat',
        targetDigest: mat.chat.targetDigest,
        metadata: {
          hasTargetHeader: mat.chat.hasTargetHeader,
          targetIdentityDigest: mat.chat.targetIdentityDigest,
          targetArchiveKeys: mat.chat.targetArchiveKeys,
        },
      },
    })
    setActivePinia(createPinia())
    const coldAuth2 = useAuthStore()
    coldAuth2.setNativeRotationBridge(nativeStateMachine)
    await coldAuth2.loadAuthData({ checkBiometric: false })
    expect(await coldAuth2.unlockWithPassword(NEW_PWD)).toBe(true)
    const coldAccess2 = useProtectedAccessStore()
    expect(await coldAccess2.ensureModules()).toBe(true)
    expect(useKanataStore().snapshot.messageArchives).toHaveLength(4)
    expect([...env.files.keys()].filter(k => k.startsWith(KANATA_ARCHIVE_DIRECTORY)).sort()).toEqual(targetArchivePaths)
  })

  it('RV01-06: NATIVE_FINALIZED_BLOCKED、FINALIZED(target) 缺 preparedDigest 及跨层缺 nativePreparedDigest 均 Fail-Closed', async () => {
    const baseHeader = {
      initialized: true,
      kind: 'kanata-master-password-rotation',
      scope: 'master-password-rotation-v1',
      txnId: 'rot-rv01-06',
      ownerId: 'owner-rv01-06',
      epoch: 3,
      sequence: 4,
      recordDigest: 'r'.repeat(64),
      preparedDigest: 'p'.repeat(64),
      abortOnly: false,
    }

    // 1. JS absent + Native FINALIZED + cleanupStatus COMPLETE + blocked: true -> CONFLICT_BLOCKED.
    const p1 = await probeMasterPasswordRotation({
      throwOnCorrupt: false,
      nativeBridge: {
        probeState: async () => ({
          ...baseHeader,
          state: 'FINALIZED',
          decisionDirection: 'previous',
          cleanupStatus: 'COMPLETE',
          cleanupPendingParticipants: [],
          cleanupCompletedParticipants: ['auth', 'passwords', 'chat', 'kanata-sqlite'],
          blocked: true,
        }),
      },
    })
    expect(p1.conflict).toBe(true)
    expect(p1.reasonCode).toBe('NATIVE_FINALIZED_BLOCKED')

    // 1b. Native FINALIZED missing cleanupStatus -> fail closed with NATIVE_CLEANUP_STATE_INVALID.
    const p1b = await probeMasterPasswordRotation({
      throwOnCorrupt: false,
      nativeBridge: {
        probeState: async () => ({
          ...baseHeader,
          state: 'FINALIZED',
          decisionDirection: 'previous',
          blocked: false,
        }),
      },
    })
    expect(p1b.conflict).toBe(true)
    expect(p1b.reasonCode).toBe('NATIVE_CLEANUP_STATE_INVALID')

    // 2. Native FINALIZED(target) missing preparedDigest -> fail closed.
    const p2 = await probeMasterPasswordRotation({
      throwOnCorrupt: false,
      nativeBridge: {
        probeState: async () => ({
          ...baseHeader,
          preparedDigest: '',
          state: 'FINALIZED',
          decisionDirection: 'target',
          blocked: false,
        }),
      },
    })
    expect(p2.conflict).toBe(true)
    expect(p2.reasonCode).toBe('NATIVE_PREPARED_DIGEST_MISSING')

    // 3. Active JS PREPARED record with kanata-sqlite participant stripped of nativePreparedDigest -> fail closed.
    const {
      computeRotationPreparedDigest,
      MASTER_PASSWORD_ROTATION_PROTOCOL_VERSION,
      ROTATION_TX_STATE,
    } = await import('../src/services/masterPasswordChange.js')
    const slots = {
      auth: { participantId: 'auth', targetDigest: 'auth-t' },
      'kanata-sqlite': { participantId: 'kanata-sqlite', targetDigest: 'sql-t', metadata: {} },
    }
    const participants = ['auth', 'kanata-sqlite']
    const preparedDigest = computeRotationPreparedDigest({
      transactionId: 'rot-rv01-06',
      ownerId: 'owner-rv01-06',
      epoch: 3,
      protocolVersion: MASTER_PASSWORD_ROTATION_PROTOCOL_VERSION,
      participants,
      slots,
    })
    env.preferences.set(STORAGE_KEYS.masterPasswordRotationTx, JSON.stringify({
      protocolVersion: MASTER_PASSWORD_ROTATION_PROTOCOL_VERSION,
      scope: 'master-password-rotation-v1',
      transactionId: 'rot-rv01-06',
      ownerId: 'owner-rv01-06',
      epoch: 3,
      state: ROTATION_TX_STATE.PREPARED,
      decisionDirection: '',
      participants,
      slots,
      preparedDigest,
      updatedAtMs: Date.now(),
    }))
    const p3 = await probeMasterPasswordRotation({
      throwOnCorrupt: false,
      nativeBridge: {
        probeState: async () => ({
          ...baseHeader,
          state: 'PREPARED',
          decisionDirection: '',
          blocked: true,
        }),
      },
    })
    expect(p3.conflict).toBe(true)
    expect(p3.reasonCode).toBe('JS_NATIVE_PREPARED_DIGEST_MISSING')
  })

  it('RV01-05b: RECOVER_TARGET_NATIVE_ONLY 清理失败保持恢复阻塞、不吞错、保留可重试状态并在重试后收敛；Header/Archive 未核验绝不删除', { timeout: 30000 }, async () => {
    const { auth, access, kanata, worldId, conversationId } = await seedFullProtectedWorld({ withArchives: true })
    const prevArchivePaths = [...env.files.keys()].filter(k => k.startsWith(KANATA_ARCHIVE_DIRECTORY)).sort()
    expect(prevArchivePaths).toHaveLength(4)

    const nativeStateMachine = createStrictNativeBridgeMock()
    const baseBridge = {
      ...nativeStateMachine,
      commitRotationDecision: async args => {
        const res = await nativeStateMachine.commitRotationDecision(args)
        env.failPrefOnce = STORAGE_KEYS.masterPasswordRotationTx
        return res
      },
    }
    await expect(buildCoordinator(auth, access, baseBridge).rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
    })).rejects.toMatchObject({ postDecision: true })

    // Simulate loss of JS control record so Native-only recovery path runs with slot = null.
    env.preferences.delete(STORAGE_KEYS.masterPasswordRotationTx)
    const orphanPath = `${KANATA_ARCHIVE_DIRECTORY}/${'fe'.repeat(32)}.enc`
    env.files.set(orphanPath, 'unreferenced-orphan')

    // Fail-closed check: bare slot = null or unreadable Primary Header must NEVER delete ANY archive file!
    const verifyToken = writerAdmission.issueExclusiveTxToken('test-cleanup-wrong-pwd')
    try {
      await expect(kanata.cleanupPasswordRotation({
        direction: 'target',
        password: NEW_PWD,
        slot: null,
        lease: verifyToken.token,
      })).rejects.toMatchObject({ code: 'KANATA_ROTATION_BINDING_MISSING' })

      const matSnap = await nativeStateMachine.readRotationRecoveryMaterial({
        txnId: (await nativeStateMachine.probeState()).txnId,
        ownerId: (await nativeStateMachine.probeState()).ownerId,
        epoch: (await nativeStateMachine.probeState()).epoch,
      })
      await expect(kanata.cleanupPasswordRotation({
        direction: 'target',
        password: 'WRONG-PASSWORD',
        slot: {
          participantId: 'chat',
          targetDigest: matSnap.chat.targetDigest,
          metadata: {
            hasTargetHeader: matSnap.chat.hasTargetHeader,
            targetIdentityDigest: matSnap.chat.targetIdentityDigest,
            targetArchiveKeys: matSnap.chat.targetArchiveKeys,
          },
        },
        lease: verifyToken.token,
      })).rejects.toMatchObject({ code: 'KANATA_DECRYPT_FAILED' })
    } finally {
      verifyToken.revoke()
    }
    expect(env.files.has(orphanPath)).toBe(true)
    expect([...env.files.keys()].filter(k => k.startsWith(KANATA_ARCHIVE_DIRECTORY))).toHaveLength(9)

    // Inject deletion failure on one old archive key during RECOVER_TARGET_NATIVE_ONLY.
    const failKeySnippet = prevArchivePaths[0].slice(KANATA_ARCHIVE_DIRECTORY.length + 1, KANATA_ARCHIVE_DIRECTORY.length + 17)
    env.failDeleteFile = failKeySnippet

    setActivePinia(createPinia())
    const blockedAuth = useAuthStore()
    blockedAuth.setNativeRotationBridge(nativeStateMachine)
    await blockedAuth.loadAuthData({ checkBiometric: false })
    const blockedAccess = useProtectedAccessStore()
    const coordFail = buildCoordinator(blockedAuth, blockedAccess, nativeStateMachine)

    await expect(coordFail.recover(NEW_PWD)).rejects.toMatchObject({
      code: 'ROTATION_CLEANUP_FAILED',
      finalized: true,
      recovered: false,
    })
    expect(restoreState.blocked).toBe(true)
    expect(writerAdmission.isOpen()).toBe(false)
    expect(nativeStateMachine.getState()).toBe('FINALIZED')

    // Even after full cold start, persisted FINALIZED(cleanupPending) record keeps app blocked & retryable!
    setActivePinia(createPinia())
    const retryAuth = useAuthStore()
    retryAuth.setNativeRotationBridge(nativeStateMachine)
    await retryAuth.loadAuthData({ checkBiometric: false })
    const retryAccess = useProtectedAccessStore()
    const coordRetry = buildCoordinator(retryAuth, retryAccess, nativeStateMachine)
    const probePending = await coordRetry.probe()
    expect(probePending.pending).toBe(true)
    expect(probePending.blocked).toBe(true)
    expect(probePending.state).toBe(ROTATION_TX_STATE.FINALIZED)

    // Wrong password on retry MUST reject cleanly without deleting any valid archives!
    await expect(coordRetry.recover(OLD_PWD)).rejects.toMatchObject({ code: 'AUTH_FAILED' })

    // Clear deletion fault -> retry converges cleanly, removes old + orphan, retains exact 4 target archives!
    env.failDeleteFile = null
    const retried = await coordRetry.recover(NEW_PWD)
    expect(retried.recovered).toBe(true)
    expect(retried.direction).toBe('target')
    expect(retried.cleanupErrors).toEqual([])
    expect(restoreState.blocked).toBe(false)
    expect(writerAdmission.isOpen()).toBe(true)
    expect(env.preferences.has(STORAGE_KEYS.masterPasswordRotationTx)).toBe(false)

    setActivePinia(createPinia())
    const verifyAuth = useAuthStore()
    verifyAuth.setNativeRotationBridge(nativeStateMachine)
    await verifyAuth.loadAuthData({ checkBiometric: false })
    expect(await verifyAuth.unlockWithPassword(OLD_PWD)).toBe(false)
    expect(await verifyAuth.unlockWithPassword(NEW_PWD)).toBe(true)
    expect(await useProtectedAccessStore().ensureModules()).toBe(true)
    const verifyKanata = useKanataStore()
    const finalTargetPaths = verifyKanata.snapshot.messageArchives
      .map(p => `${KANATA_ARCHIVE_DIRECTORY}/${p.key}.enc`)
      .sort()
    expect(finalTargetPaths).toHaveLength(4)
    expect(finalTargetPaths.every(p => !prevArchivePaths.includes(p))).toBe(true)
    expect([...env.files.keys()].filter(k => k.startsWith(KANATA_ARCHIVE_DIRECTORY)).sort()).toEqual(finalTargetPaths)
    expect(env.files.has(orphanPath)).toBe(false)
    const hist = await verifyKanata.readHistory({ worldId, conversationId, limit: 50 })
    expect(hist.messages).toHaveLength(50)
  })

  it('RV01-05c: RECOVER_PREVIOUS_NATIVE_ONLY 对称清理目标归档与残留并完整保留旧世代归档', { timeout: 30000 }, async () => {
    const { auth, access, worldId, conversationId } = await seedFullProtectedWorld({ withArchives: true })
    const prevArchivePaths = [...env.files.keys()].filter(k => k.startsWith(KANATA_ARCHIVE_DIRECTORY)).sort()
    expect(prevArchivePaths).toHaveLength(4)

    const nativeStateMachine = createStrictNativeBridgeMock()
    let snapFiles = null
    let snapPrefs = null
    let snapNative = null
    await expect(buildCoordinator(auth, access, nativeStateMachine).rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: {
        beforeDecision: () => {
          snapFiles = new Map(env.files)
          snapPrefs = new Map(env.preferences)
          snapNative = nativeStateMachine.getSnapshot()
          throw new Error('SIGKILL_AT_NATIVE_PREPARED')
        },
      },
    })).rejects.toThrow('SIGKILL_AT_NATIVE_PREPARED')

    // Snapshot crash state at Native PREPARED -> update bridge snapshot so preparedBridge reflects strict Native-only contract.
    env.files.clear(); for (const [k, v] of snapFiles) env.files.set(k, v)
    env.preferences.clear(); for (const [k, v] of snapPrefs) env.preferences.set(k, v)
    env.preferences.delete(STORAGE_KEYS.masterPasswordRotationTx)
    expect(env.files.has(KANATA_ROTATION_TARGET_PATH)).toBe(true)
    const snapMat = await nativeStateMachine.readRotationRecoveryMaterial({
      txnId: snapNative.txnId,
      ownerId: snapNative.ownerId,
      epoch: snapNative.epoch,
    })
    let preparedNative = snapNative
    let prepCleanupStatus = 'NONE'
    const prepParticipants = ['auth', 'passwords', 'chat', 'kanata-sqlite']
    let prepPending = []
    let prepDone = []
    const preparedBridge = {
      probeState: async () => preparedNative,
      readRotationRecoveryMaterial: async args => {
        if (args?.txnId && args.txnId !== preparedNative.txnId) {
          throw Object.assign(new Error('ROTATION_RECOVERY_TXN_MISMATCH'), { code: 'ROTATION_RECOVERY_TXN_MISMATCH' })
        }
        return {
          ...snapMat,
          state: preparedNative.state,
          cleanupStatus: prepCleanupStatus,
          cleanupPendingParticipants: [...prepPending],
          cleanupCompletedParticipants: [...prepDone],
        }
      },
      recoverRotationAuthoritative: async args => {
        requireMockHead(args, preparedNative)
        const nextSeq = preparedNative.sequence + 1
        const nextDigest = 'fin-prev-dig'
        if (prepPending.length === 0 && prepCleanupStatus === 'NONE') {
          prepDone = ['kanata-sqlite']
          prepPending = prepParticipants.filter(p => !prepDone.includes(p))
          prepCleanupStatus = 'PENDING'
        }
        preparedNative = {
          ...preparedNative,
          blocked: prepCleanupStatus === 'PENDING',
          recoveryAction: prepCleanupStatus === 'PENDING' ? 'BLOCKED_FINALIZED_CLEANUP_PENDING' : 'READY',
          reasonCode: prepCleanupStatus === 'PENDING' ? 'ROTATION_CLEANUP_PENDING' : 'FINALIZED',
          state: 'FINALIZED',
          decisionDirection: 'previous',
          sequence: nextSeq,
          recordDigest: nextDigest,
          cleanupStatus: prepCleanupStatus,
          cleanupPendingParticipants: [...prepPending],
          cleanupCompletedParticipants: [...prepDone],
          headRecord: {
            ...(preparedNative.headRecord || {}),
            state: 'FINALIZED',
            decisionDirection: 'previous',
            sequence: nextSeq,
            recordDigest: nextDigest,
            cleanupStatus: prepCleanupStatus,
            cleanupPendingParticipants: [...prepPending],
            cleanupCompletedParticipants: [...prepDone],
          },
        }
        return {
          ...preparedNative,
          recovered: prepCleanupStatus === 'COMPLETE',
          blocked: prepCleanupStatus === 'PENDING',
          state: 'FINALIZED',
          convergedDirection: 'previous',
          cleanupStatus: prepCleanupStatus,
        }
      },
      cleanupRotationRetired: async args => {
        requireMockHead(args, preparedNative)
        return { ...preparedNative, cleaned: true }
      },
      confirmRotationCleanup: async args => {
        requireMockHead(args, preparedNative)
        for (const p of args.completedParticipants || []) {
          if (!prepDone.includes(p)) prepDone.push(p)
        }
        prepPending = prepParticipants.filter(p => !prepDone.includes(p))
        prepCleanupStatus = prepPending.length === 0 ? 'COMPLETE' : 'PENDING'
        const nextSeq = preparedNative.sequence + 1
        const nextDigest = 'fin-prev-dig-done'
        preparedNative = {
          ...preparedNative,
          blocked: prepCleanupStatus === 'PENDING',
          recoveryAction: prepCleanupStatus === 'COMPLETE' ? 'READY' : 'BLOCKED_FINALIZED_CLEANUP_PENDING',
          reasonCode: prepCleanupStatus === 'COMPLETE' ? 'FINALIZED' : 'ROTATION_CLEANUP_PENDING',
          sequence: nextSeq,
          recordDigest: nextDigest,
          cleanupStatus: prepCleanupStatus,
          cleanupPendingParticipants: [...prepPending],
          cleanupCompletedParticipants: [...prepDone],
          headRecord: {
            ...(preparedNative.headRecord || {}),
            sequence: nextSeq,
            recordDigest: nextDigest,
            cleanupStatus: prepCleanupStatus,
            cleanupPendingParticipants: [...prepPending],
            cleanupCompletedParticipants: [...prepDone],
          },
        }
        return {
          ...preparedNative,
          confirmed: true,
          blocked: prepCleanupStatus === 'PENDING',
          ready: prepCleanupStatus === 'COMPLETE',
          cleanupStatus: prepCleanupStatus,
        }
      },
    }
    const targetPaths = [...env.files.keys()]
      .filter(k => k.startsWith(KANATA_ARCHIVE_DIRECTORY) && !prevArchivePaths.includes(k))
      .sort()
    expect(targetPaths).toHaveLength(4)
    const orphanPath = `${KANATA_ARCHIVE_DIRECTORY}/${'ab'.repeat(32)}.enc`
    env.files.set(orphanPath, 'orphan-previous-test')
    expect([...env.files.keys()].filter(k => k.startsWith(KANATA_ARCHIVE_DIRECTORY))).toHaveLength(9)

    // Inject deletion failure on one target archive first -> refuses fake success & remains blocked across cold start!
    env.failDeleteFile = targetPaths[0].slice(KANATA_ARCHIVE_DIRECTORY.length + 1, KANATA_ARCHIVE_DIRECTORY.length + 17)
    setActivePinia(createPinia())
    const failPrevAuth = useAuthStore()
    failPrevAuth.setNativeRotationBridge(preparedBridge)
    await failPrevAuth.loadAuthData({ checkBiometric: false })
    const coordPrevFail = buildCoordinator(failPrevAuth, useProtectedAccessStore(), preparedBridge)
    expect((await coordPrevFail.probe()).action).toBe('RECOVER_PREVIOUS_NATIVE_ONLY')
    await expect(coordPrevFail.recover(OLD_PWD)).rejects.toMatchObject({ code: 'ROTATION_CLEANUP_FAILED' })
    expect(restoreState.blocked).toBe(true)
    expect(writerAdmission.isOpen()).toBe(false)

    // Retry on fresh cold start after fault clears -> retains EXACT 4 previous archives, retires 4 target + orphan + rotation-target!
    env.failDeleteFile = null
    setActivePinia(createPinia())
    const coldPrevAuth = useAuthStore()
    coldPrevAuth.setNativeRotationBridge(preparedBridge)
    await coldPrevAuth.loadAuthData({ checkBiometric: false })
    const coordPrevOk = buildCoordinator(coldPrevAuth, useProtectedAccessStore(), preparedBridge)
    const rec = await coordPrevOk.recover(OLD_PWD)
    expect(rec.recovered).toBe(true)
    expect(rec.direction).toBe('previous')
    expect(rec.cleanupErrors).toEqual([])
    expect(restoreState.blocked).toBe(false)
    expect(writerAdmission.isOpen()).toBe(true)
    expect(env.files.has(KANATA_ROTATION_TARGET_PATH)).toBe(false)
    expect([...env.files.keys()].filter(k => k.startsWith(KANATA_ARCHIVE_DIRECTORY)).sort()).toEqual(prevArchivePaths)
    expect(env.files.has(orphanPath)).toBe(false)

    // Repeated cold start confirms OLD_PWD still unlocks all 4 previous archive pages & NEW_PWD fails.
    setActivePinia(createPinia())
    const finalAuth = useAuthStore()
    finalAuth.setNativeRotationBridge(preparedBridge)
    await finalAuth.loadAuthData({ checkBiometric: false })
    expect(await finalAuth.unlockWithPassword(NEW_PWD)).toBe(false)
    expect(await finalAuth.unlockWithPassword(OLD_PWD)).toBe(true)
    expect(await useProtectedAccessStore().ensureModules()).toBe(true)
    const kanata = useKanataStore()
    expect(kanata.snapshot.messageArchives).toHaveLength(4)
    expect((await kanata.readHistory({ worldId, conversationId, limit: 50 })).messages).toHaveLength(50)
  })

  it('SC-01: Native Transaction Scope 对缺失/空/不匹配/未知版本/跨层不一致全部 Fail-Closed 且不改动控制面与数据', async () => {
    const {
      MASTER_PASSWORD_ROTATION_PROTOCOL_VERSION,
      ROTATION_TX_STATE,
      computeRotationPreparedDigest,
      normalizeNativeRotationProbe,
    } = await import('../src/services/masterPasswordChange.js')
    const { auth, access } = await seedFullProtectedWorld({ withArchives: false })
    env.isNative = true
    env.biometricAvailable = true
    env.biometricSaved = false
    await auth.refreshBiometricAvailability()
    expect(await auth.enableBiometricUnlock()).toBe(true)
    const filesSnapshot = [...env.files.entries()]

    const validHeader = {
      initialized: true,
      blocked: true,
      recoveryAction: 'BLOCKED_REPLAY_TARGET',
      state: 'DECISION',
      kind: 'kanata-master-password-rotation',
      scope: 'master-password-rotation-v1',
      txnId: 'rot-scope-1',
      ownerId: 'owner-scope-1',
      epoch: 2,
      sequence: 3,
      recordDigest: 'r'.repeat(64),
      preparedDigest: 'p'.repeat(64),
      decisionDirection: 'target',
      abortOnly: false,
    }
    expect(normalizeNativeRotationProbe(validHeader).valid).toBe(true)

    const badNativeScenarios = [
      { label: 'missing-scope', patch: () => { const c = { ...validHeader }; delete c.scope; return c } },
      { label: 'empty-scope', patch: () => ({ ...validHeader, scope: '' }) },
      { label: 'mismatch-scope', patch: () => ({ ...validHeader, scope: 'kanata-portable-v1' }) },
      { label: 'unknown-version-scope', patch: () => ({ ...validHeader, scope: 'master-password-rotation-v2' }) },
      { label: 'head-vs-top-scope-mismatch', patch: () => ({ ...validHeader, headRecord: { ...validHeader, scope: 'master-password-rotation-v2' } }) },
      { label: 'null-top-vs-head-scope-mismatch', patch: () => ({ ...validHeader, scope: null, headRecord: { ...validHeader } }) },
    ]

    for (const sc of badNativeScenarios) {
      const badPayload = sc.patch()
      const norm = normalizeNativeRotationProbe(badPayload)
      expect(norm.valid, sc.label).toBe(false)
      expect(norm.reasonCode, sc.label).toBe('NATIVE_CONTROL_SCOPE_INVALID')

      const badBridge = {
        probeState: async () => badPayload,
        recoverRotationAuthoritative: vi.fn(),
        applyRotationTarget: vi.fn(),
      }
      const probe = await probeMasterPasswordRotation({
        preferences: preferenceStorage,
        nativeBridge: badBridge,
        throwOnCorrupt: false,
      })
      expect(probe.status, sc.label).toBe('CONFLICT_BLOCKED')
      expect(probe.conflict, sc.label).toBe(true)
      expect(probe.unlockMode, sc.label).toBe('BLOCKED')
      expect(probe.reasonCode, sc.label).toBe('NATIVE_CONTROL_SCOPE_INVALID')

      auth.lockApp()
      env.biometricGetCalls = 0
      expect(await auth.unlockWithPassword(OLD_PWD, { nativeBridge: badBridge })).toBe(false)
      expect(await auth.unlockWithPassword(NEW_PWD, { nativeBridge: badBridge })).toBe(false)
      expect(await auth.unlockWithBiometric({ nativeBridge: badBridge })).toBe(false)
      expect(env.biometricGetCalls).toBe(0)

      const coord = buildCoordinator(auth, access, badBridge)
      await expect(coord.recover(OLD_PWD)).rejects.toMatchObject({ conflict: true, code: 'NATIVE_CONTROL_SCOPE_INVALID' })
      expect(badBridge.recoverRotationAuthoritative).not.toHaveBeenCalled()
      expect(badBridge.applyRotationTarget).not.toHaveBeenCalled()
    }

    // Cross-layer scope mismatch (Native valid master-password-rotation-v1 vs JS wrong/missing scope).
    const slots = { auth: { participantId: 'auth', previousSlot: 'a', targetSlot: 'b', targetDigest: 'd1' } }
    const prepDigest = computeRotationPreparedDigest({
      transactionId: 'rot-scope-1',
      ownerId: 'owner-scope-1',
      epoch: 2,
      protocolVersion: MASTER_PASSWORD_ROTATION_PROTOCOL_VERSION,
      participants: ['auth'],
      slots,
    })
    for (const badJsScope of [undefined, '', 'master-password-rotation-v2', 'kanata-portable-v1']) {
      const jsRec = {
        protocolVersion: MASTER_PASSWORD_ROTATION_PROTOCOL_VERSION,
        ...(badJsScope !== undefined ? { scope: badJsScope } : {}),
        transactionId: 'rot-scope-1',
        ownerId: 'owner-scope-1',
        epoch: 2,
        state: ROTATION_TX_STATE.PREPARED,
        decisionDirection: '',
        participants: ['auth'],
        slots,
        preparedDigest: prepDigest,
        updatedAtMs: Date.now(),
      }
      env.preferences.set(STORAGE_KEYS.masterPasswordRotationTx, JSON.stringify(jsRec))
      const crossProbe = await probeMasterPasswordRotation({
        preferences: preferenceStorage,
        nativeBridge: { probeState: async () => validHeader },
        throwOnCorrupt: false,
      })
      expect(crossProbe.conflict).toBe(true)
      expect(crossProbe.unlockMode).toBe('BLOCKED')
      expect(crossProbe.reasonCode).toMatch(/SCOPE/)
    }
    env.preferences.delete(STORAGE_KEYS.masterPasswordRotationTx)

    // Non-rotation kinds ("genesis", "kanata-portable-restore") keep normal handling.
    expect(normalizeNativeRotationProbe({
      initialized: true,
      blocked: false,
      recoveryAction: 'READY',
      state: 'FINALIZED',
      kind: 'genesis',
      scope: '',
      txnId: 'genesis-init',
      ownerId: 'system-init',
      epoch: 0,
      sequence: 0,
      recordDigest: 'g'.repeat(64),
      preparedDigest: '',
      decisionDirection: '',
    }).valid).toBe(true)

    expect(normalizeNativeRotationProbe({
      initialized: true,
      blocked: true,
      recoveryAction: 'BLOCKED_REPLAY_TARGET',
      state: 'DECISION',
      kind: 'kanata-portable-restore',
      scope: 'kanata-portable-v1',
      txnId: 'restore-1',
      ownerId: 'owner-r',
      epoch: 1,
      sequence: 2,
      recordDigest: 'h'.repeat(64),
      preparedDigest: 'j'.repeat(64),
      decisionDirection: 'target',
    }).valid).toBe(true)

    // All on-disk files unchanged across rejected probes.
    expect([...env.files.entries()]).toEqual(filesSnapshot)
  })

  it('BIO-01: 生物认证生命周期与历史合并竞态（正常解锁、Revision变化、期间轮换、Native阻塞、取消、延迟返回、重复触发）', async () => {
    env.isNative = true
    env.biometricAvailable = true
    env.biometricSaved = false

    const auth = useAuthStore()
    await auth.refreshBiometricAvailability()
    await auth.setMasterPassword(OLD_PWD)
    expect(await auth.enableBiometricUnlock()).toBe(true)
    expect(auth.biometricCredentialReady).toBe(true)
    const savedBindingBefore = env.preferences.get(STORAGE_KEYS.masterPasswordBiometricBinding)
    expect(Boolean(savedBindingBefore)).toBe(true)

    // 1) Normal biometric unlock + biometric change authorization.
    auth.lockApp()
    expect(auth.isLocked).toBe(true)
    expect(await auth.unlockWithBiometric()).toBe(true)
    expect(auth.isLocked).toBe(false)
    expect(auth.savedMasterPwd).toBe(OLD_PWD)
    expect(await auth.authorizeBiometricPasswordChange()).toBe(true)
    expect(auth.validateBiometricPasswordChange(NEW_PWD, NEW_PWD)).toBe(null)

    // 2) Blocked Native state PRIOR to unlockWithBiometric -> NEVER invokes OS prompt!
    auth.lockApp()
    env.biometricGetCalls = 0
    const blockedBridge = {
      probeState: async () => ({
        initialized: true,
        blocked: true,
        recoveryAction: 'BLOCKED_CORRUPT_OR_UNKNOWN',
        reasonCode: 'TX_CONTROL_CORRUPT',
      }),
    }
    expect(await auth.unlockWithBiometric({ nativeBridge: blockedBridge })).toBe(false)
    expect(env.biometricGetCalls).toBe(0)
    expect(auth.isLocked).toBe(true)

    // 3) Biometric cancel (Android cancel codes 10 / 13) -> returns false WITHOUT wiping binding!
    env.getSecureCredentialsOverride = async () => {
      throw Object.assign(new Error('Biometric prompt canceled'), { code: '10' })
    }
    expect(await auth.unlockWithBiometric()).toBe(false)
    expect(auth.biometricCredentialReady).toBe(true)
    expect(env.preferences.get(STORAGE_KEYS.masterPasswordBiometricBinding)).toBe(savedBindingBefore)

    env.getSecureCredentialsOverride = async () => {
      throw Object.assign(new Error('Authentication canceled by user'), { code: '13' })
    }
    expect(await auth.unlockWithBiometric()).toBe(false)
    expect(auth.biometricCredentialReady).toBe(true)
    expect(env.preferences.get(STORAGE_KEYS.masterPasswordBiometricBinding)).toBe(savedBindingBefore)

    // 4) sessionRevision changes while prompt is pending + delayed old promise resolves AFTER fresh password unlock!
    let resolveDelayed
    env.getSecureCredentialsOverride = () => new Promise(r => { resolveDelayed = r })
    const oldPromptTask = auth.unlockWithBiometric()
    await vi.waitFor(() => expect(typeof resolveDelayed).toBe('function'))
    // Simulate app lock / session revision bump followed by unlocking with password!
    auth.lockApp()
    await auth.unlockWithPassword(OLD_PWD)
    expect(auth.isLocked).toBe(false)
    expect(auth.savedMasterPwd).toBe(OLD_PWD)
    // Now delayed old prompt finally resolves with wrong/stale value -> MUST return false & NEVER wipe active session!
    resolveDelayed({ username: 'formyself', password: 'STALE-WRONG-PASSWORD' })
    expect(await oldPromptTask).toBe(false)
    expect(auth.isLocked).toBe(false)
    expect(auth.savedMasterPwd).toBe(OLD_PWD)
    expect(auth.biometricCredentialReady).toBe(true)

    // 5) Duplicate concurrent triggers -> OS prompt opened ONCE, second returns false immediately.
    auth.lockApp()
    env.biometricGetCalls = 0
    let resolveDup
    env.getSecureCredentialsOverride = () => new Promise(r => { resolveDup = r })
    const p1 = auth.unlockWithBiometric()
    await vi.waitFor(() => expect(typeof resolveDup).toBe('function'))
    const p2 = auth.unlockWithBiometric()
    expect(await p2).toBe(false)
    expect(env.biometricGetCalls).toBe(1)
    resolveDup({ username: 'formyself', password: OLD_PWD })
    expect(await p1).toBe(true)
    expect(auth.isLocked).toBe(false)

    // 6) Native enters blocked recovery state WHILE OS biometric prompt is awaiting -> refuses unlock!
    auth.lockApp()
    let bridgeBlockedNow = false
    const dynamicBridge = {
      probeState: async () => (bridgeBlockedNow
        ? {
            initialized: true,
            blocked: true,
            recoveryAction: 'BLOCKED_REPLAY_PREVIOUS',
            reasonCode: 'TX_PREPARED_UNDECIDED',
            state: 'PREPARED',
            kind: 'kanata-master-password-rotation',
            scope: 'master-password-rotation-v1',
            txnId: 'rot-mid-bio',
            ownerId: 'o1',
            epoch: 1,
            sequence: 2,
            recordDigest: 'r'.repeat(64),
            preparedDigest: 'p'.repeat(64),
            decisionDirection: '',
          }
        : {
            initialized: true,
            blocked: false,
            recoveryAction: 'READY',
            state: 'FINALIZED',
            kind: 'genesis',
            scope: '',
            txnId: 'genesis-init',
            ownerId: 'system-init',
            epoch: 0,
            sequence: 0,
            recordDigest: 'g'.repeat(64),
            preparedDigest: '',
            decisionDirection: '',
          }),
    }
    let resolveMidBlock
    env.getSecureCredentialsOverride = () => new Promise(r => { resolveMidBlock = r })
    const blockedMidTask = auth.unlockWithBiometric({ nativeBridge: dynamicBridge })
    await vi.waitFor(() => expect(typeof resolveMidBlock).toBe('function'))
    bridgeBlockedNow = true
    resolveMidBlock({ username: 'formyself', password: OLD_PWD })
    expect(await blockedMidTask).toBe(false)
    expect(auth.isLocked).toBe(true)
    expect(auth.savedMasterPwd).toBe('')

    // 7) Master password rotation occurs WHILE biometric prompt is waiting -> delayed OLD_PWD never unlocks or wipes NEW_PWD binding!
    env.getSecureCredentialsOverride = null
    let resolveMidRot
    env.getSecureCredentialsOverride = () => new Promise(r => { resolveMidRot = r })
    const rotRaceTask = auth.unlockWithBiometric()
    await vi.waitFor(() => expect(typeof resolveMidRot).toBe('function'))
    const slot = await auth.preparePasswordRotation({
      transactionId: 'rot-during-bio',
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
    })
    await auth.commitPasswordRotation({ newPassword: NEW_PWD, slot })
    expect(auth.biometricCredentialReady).toBe(true)
    expect(env.biometricPassword).toBe(NEW_PWD)
    // Delayed pre-rotation biometric resolves with OLD_PWD -> MUST return false & NOT wipe NEW_PWD biometric!
    resolveMidRot({ username: 'formyself', password: OLD_PWD })
    expect(await rotRaceTask).toBe(false)
    expect(auth.biometricCredentialReady).toBe(true)
    expect(env.biometricPassword).toBe(NEW_PWD)

    // Subsequent unlock with NEW_PWD biometric succeeds cleanly!
    auth.lockApp()
    env.getSecureCredentialsOverride = null
    expect(await auth.unlockWithBiometric()).toBe(true)
    expect(auth.isLocked).toBe(false)
    expect(auth.savedMasterPwd).toBe(NEW_PWD)
  })
})
