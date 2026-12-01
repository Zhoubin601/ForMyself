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
  failArchiveWriteAtCount: 0,
  archiveWriteCount: 0,
  isNative: false,
  biometricAvailable: false,
  biometricSaved: false,
  failBiometricStore: false,
  biometricPassword: '',
  biometricDeleteCalls: 0,
  alerts: [],
  toasts: [],
}))

vi.mock('@capacitor/core', () => ({
  Capacitor: {
    isNativePlatform: () => env.isNative,
    getPlatform: () => (env.isNative ? 'android' : 'web'),
    isPluginAvailable: () => false,
  },
  registerPlugin: () => ({}),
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
    getSecureCredentials: async () => ({ username: 'formyself', password: env.biometricPassword }),
    getCredentials: async () => ({ username: 'formyself', password: env.biometricPassword }),
  },
}))

vi.mock('../src/services/uiFeedback.js', () => ({
  appAlert: (...args) => env.alerts.push(args),
  appToast: (...args) => env.toasts.push(args),
  appPrompt: vi.fn(),
  appChoose: vi.fn(),
  resolveFeedbackDialog: vi.fn(),
}))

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
    env.isNative = false
    env.biometricAvailable = false
    env.biometricSaved = false
    env.failBiometricStore = false
    env.biometricPassword = ''
    env.alerts.length = 0
    env.toasts.length = 0
    env.failArchiveWriteAtCount = 0
    env.archiveWriteCount = 0
    env.biometricDeleteCalls = 0
    Object.assign(restoreState, { blocked: false, busy: false, message: '', syncError: '' })
    await writerAdmission.reopenAfterVerifiedReady(() => ({ allowed: true, reason: 'TEST_RESET' }))
    await preferenceStorage.flush()
    setActivePinia(createPinia())
  })

  /**
   * Strict state-machine Native Bridge mock enforcing real KanataDurableTxControl transition rules:
   * - finalizeRotationTransaction is STRICTLY REJECTED unless state === 'DECISION'!
   * - commitRotationDecision is STRICTLY REJECTED unless state === 'PREPARED'!
   * - recoverRotationAuthoritative legally converges GATE/PREPARED -> FINALIZED(previous) or DECISION(target) -> FINALIZED(target).
   */
  function createStrictNativeBridgeMock({ failPrepareError = null } = {}) {
    let state = 'FINALIZED'
    let decisionDirection = ''
    let sequence = 2
    let epoch = 1
    let txnId = ''
    let ownerId = ''
    let preparedDigest = ''
    const calls = []
    return {
      calls,
      getState: () => state,
      probeState: async () => ({
        initialized: true,
        blocked: state !== 'FINALIZED',
        state,
        kind: state === 'FINALIZED' ? 'kanata-master-password-rotation' : 'kanata-master-password-rotation',
        decisionDirection,
        txnId,
        ownerId,
        sequence,
        epoch,
        recordDigest: `dig-${sequence}`,
      }),
      beginRotationGateAndDrain: async args => {
        if (state !== 'FINALIZED') throw Object.assign(new Error('TX_CONTROL_BLOCKED'), { code: 'TX_CONTROL_BLOCKED' })
        calls.push('gate')
        state = 'GATE'
        txnId = args.txnId
        ownerId = args.ownerId
        epoch = args.epoch
        sequence += 1
        return { txnId, ownerId, epoch, sequence, recordDigest: `dig-${sequence}` }
      },
      prepareRotationTransaction: async () => {
        if (state !== 'GATE') throw Object.assign(new Error('CAS_STATE_DRIFT'), { code: 'CAS_STATE_DRIFT' })
        calls.push('prepare')
        if (failPrepareError) throw failPrepareError
        state = 'PREPARED'
        sequence += 1
        preparedDigest = `prep-${sequence}`
        return {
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
        state = 'DECISION'
        decisionDirection = args.direction
        sequence += 1
        return { sequence, recordDigest: `dig-${sequence}` }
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
        sequence += 1
        return { sequence, recordDigest: `dig-${sequence}`, finalized: true }
      },
      cleanupRotationRetired: async () => {
        if (state !== 'FINALIZED') {
          throw Object.assign(new Error('ROTATION_CLEANUP_BEFORE_FINALIZED'), { code: 'ROTATION_CLEANUP_BEFORE_FINALIZED' })
        }
        calls.push('cleanup')
        return { cleaned: true }
      },
      recoverRotationAuthoritative: async () => {
        calls.push(`recover:${state}`)
        const dir = state === 'DECISION' && decisionDirection === 'target' ? 'target' : 'previous'
        state = 'FINALIZED'
        decisionDirection = dir
        sequence += 1
        return { recovered: true, blocked: false, state: 'FINALIZED', convergedDirection: dir }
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

  it('T01 & T02: 错误旧密码与新密码确认不一致均拒绝且零写入', async () => {
    const { auth } = await seedFullProtectedWorld({ withArchives: false })
    const beforePrefKeys = [...env.preferences.keys()].sort()
    const beforeVault = env.preferences.get(STORAGE_KEYS.passwordVault)

    const security = useSecuritySettings()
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
    const nativeBridge = {
      probeState: async () => ({ initialized: true, blocked: false, state: 'FINALIZED', sequence: 2, epoch: 1, recordDigest: 'dig-2' }),
      beginRotationGateAndDrain: async args => { nativeCalls.push('gate'); return { ...args, sequence: 3, recordDigest: 'dig-3' } },
      prepareRotationTransaction: async () => {
        nativeCalls.push('prepare')
        return {
          sequence: 4, recordDigest: 'dig-4', preparedDigest: 'prep-4',
          previousGenerationId: 'gen-prev', targetGenerationId: 'gen-rot-1',
          dekFingerprintBefore: 'aa'.repeat(32), dekFingerprintAfter: 'aa'.repeat(32),
          targetEnvelopeSha256Hex: 'bb'.repeat(32), recoveryVerifierDigest: 'cc'.repeat(32),
        }
      },
      commitRotationDecision: async () => { nativeCalls.push('decision'); return { sequence: 5, recordDigest: 'dig-5' } },
      applyRotationTarget: async () => { nativeCalls.push('apply'); return { applied: true } },
      finalizeRotationTransaction: async () => { nativeCalls.push('finalize'); return { sequence: 6, recordDigest: 'dig-6', finalized: true } },
      cleanupRotationRetired: async () => { nativeCalls.push('cleanup'); return { cleaned: true } },
      recoverRotationAuthoritative: async () => { nativeCalls.push('recover'); return { recovered: true } },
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
    expect(nativeCalls).toEqual(['gate', 'prepare', 'decision', 'apply', 'finalize', 'cleanup'])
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

  it('T05/T06/T07/T08/T09/T11: 各参与者及第2页归档写入失败在严格状态机 Native Bridge 下无假性 ROLLBACK_FAILED 并完整保留旧密码', async () => {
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
    let nativePhase = 'READY'
    const flakyBridge = {
      probeState: async () => ({
        initialized: true,
        blocked: nativePhase !== 'READY',
        state: nativePhase === 'READY' ? 'FINALIZED' : nativePhase,
        sequence: 2,
        epoch: 1,
        recordDigest: 'd2',
      }),
      beginRotationGateAndDrain: async args => { nativePhase = 'GATE'; return { ...args, sequence: 3, recordDigest: 'd3' } },
      prepareRotationTransaction: async () => {
        nativePhase = 'PREPARED'
        return {
          sequence: 4, recordDigest: 'd4', preparedDigest: 'p4',
          previousGenerationId: 'g1', targetGenerationId: 'g2',
          dekFingerprintBefore: '11'.repeat(32), dekFingerprintAfter: '11'.repeat(32),
          targetEnvelopeSha256Hex: '22'.repeat(32),
        }
      },
      commitRotationDecision: async () => { nativePhase = 'DECISION'; return { sequence: 5, recordDigest: 'd5' } },
      applyRotationTarget: async () => {
        // Native applied, but Bridge callback dropped before returning to JS!
        throw Object.assign(new Error('BRIDGE_CALLBACK_LOST'), { code: 'BRIDGE_CALLBACK_LOST' })
      },
      recoverRotationAuthoritative: async () => {
        nativePhase = 'READY'
        return { recovered: true, direction: 'target' }
      },
      cleanupRotationRetired: async () => ({ cleaned: true }),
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
})
