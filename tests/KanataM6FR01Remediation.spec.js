import { createHash, webcrypto } from 'node:crypto'
import fs from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'

const env = vi.hoisted(() => ({
  rootDir: '',
  filesDir: '',
  prefsPath: '',
  nativeStatePath: '',
  // Fault injection controls backed against real disk I/O
  failPrefSet: null,
  failPrefRemove: null,
  failPrefFsync: null,
  failFileWrite: null,
  failFileFsync: null,
  failFileDelete: null,
  failDeleteAfterCount: 0,
  deleteCallCount: 0,
  failRename: null,
  alerts: [],
  toasts: [],
}))

function resolveDiskPath(relPath) {
  const safe = String(relPath || '').replace(/^\/+/, '')
  const segments = safe.split('/').filter(Boolean)
  const resolved = path.resolve(env.filesDir, ...segments)
  const baseWithSep = env.filesDir.endsWith(path.sep) ? env.filesDir : `${env.filesDir}${path.sep}`
  if (resolved !== env.filesDir && !resolved.startsWith(baseWithSep)) {
    throw Object.assign(new Error(`PATH_ESCAPE:${relPath}`), { code: 'EACCES' })
  }
  return resolved
}

async function readPrefsDisk() {
  try {
    const raw = await fs.readFile(env.prefsPath, 'utf8')
    return JSON.parse(raw)
  } catch (err) {
    if (err?.code === 'ENOENT') return {}
    throw err
  }
}

async function writePrefsDiskAtomic(prefsObj, touchedKey) {
  if (env.failPrefFsync && env.failPrefFsync(touchedKey)) {
    throw Object.assign(new Error(`INJECTED_PREF_FSYNC_FAIL:${touchedKey}`), { code: 'EIO' })
  }
  const tmpPath = `${env.prefsPath}.tmp-${Date.now()}-${Math.random().toString(16).slice(2)}`
  const fh = await fs.open(tmpPath, 'w')
  try {
    await fh.writeFile(JSON.stringify(prefsObj, null, 2), 'utf8')
    await fh.sync()
  } finally {
    await fh.close()
  }
  await fs.rename(tmpPath, env.prefsPath)
}

vi.mock('@capacitor/core', () => ({
  Capacitor: {
    isNativePlatform: () => false,
    getPlatform: () => 'web',
    isPluginAvailable: () => false,
  },
  registerPlugin: () => ({}),
}))

vi.mock('@capacitor/preferences', () => ({
  Preferences: {
    get: async ({ key }) => {
      const prefs = await readPrefsDisk()
      return { value: Object.prototype.hasOwnProperty.call(prefs, key) ? prefs[key] : null }
    },
    set: async ({ key, value }) => {
      if (env.failPrefSet && env.failPrefSet(key, value)) {
        throw Object.assign(new Error(`INJECTED_PREF_WRITE_FAIL:${key}`), { code: 'ENOSPC' })
      }
      const prefs = await readPrefsDisk()
      prefs[key] = String(value)
      await writePrefsDiskAtomic(prefs, key)
    },
    remove: async ({ key }) => {
      if (env.failPrefRemove && env.failPrefRemove(key)) {
        throw Object.assign(new Error(`INJECTED_PREF_REMOVE_FAIL:${key}`), { code: 'EIO' })
      }
      const prefs = await readPrefsDisk()
      delete prefs[key]
      await writePrefsDiskAtomic(prefs, key)
    },
  },
}))

vi.mock('@capacitor/filesystem', () => ({
  Directory: { Data: 'DATA' },
  Encoding: { UTF8: 'utf8' },
  Filesystem: {
    mkdir: async ({ path: relPath, recursive = false }) => {
      const target = resolveDiskPath(relPath)
      await fs.mkdir(target, { recursive: Boolean(recursive) })
    },
    stat: async ({ path: relPath }) => {
      const target = resolveDiskPath(relPath)
      const st = await fs.stat(target)
      return {
        type: st.isDirectory() ? 'directory' : 'file',
        size: st.size,
      }
    },
    readdir: async ({ path: relPath }) => {
      const target = resolveDiskPath(relPath)
      const entries = await fs.readdir(target, { withFileTypes: true })
      const files = await Promise.all(entries.map(async entry => {
        const full = path.join(target, entry.name)
        const st = await fs.stat(full)
        return {
          name: entry.name,
          type: entry.isDirectory() ? 'directory' : 'file',
          size: st.size,
        }
      }))
      return { files }
    },
    readFile: async ({ path: relPath }) => {
      const target = resolveDiskPath(relPath)
      const data = await fs.readFile(target, 'utf8')
      return { data }
    },
    writeFile: async ({ path: relPath, data, recursive = false }) => {
      if (env.failFileWrite && env.failFileWrite(relPath)) {
        throw Object.assign(new Error(`INJECTED_DISK_WRITE_FAIL:${relPath}`), { code: 'ENOSPC' })
      }
      const target = resolveDiskPath(relPath)
      if (recursive) {
        await fs.mkdir(path.dirname(target), { recursive: true })
      }
      const fh = await fs.open(target, 'w')
      try {
        await fh.writeFile(String(data), 'utf8')
        if (env.failFileFsync && env.failFileFsync(relPath)) {
          throw Object.assign(new Error(`INJECTED_DISK_FSYNC_FAIL:${relPath}`), { code: 'EIO' })
        }
        await fh.sync()
      } finally {
        await fh.close()
      }
    },
    deleteFile: async ({ path: relPath }) => {
      env.deleteCallCount += 1
      if (env.failDeleteAfterCount > 0 && env.deleteCallCount === env.failDeleteAfterCount) {
        throw Object.assign(new Error(`INJECTED_NTH_DELETE_FAIL:${relPath}`), { code: 'EIO' })
      }
      if (env.failFileDelete && env.failFileDelete(relPath)) {
        throw Object.assign(new Error(`INJECTED_DISK_DELETE_FAIL:${relPath}`), { code: 'EACCES' })
      }
      const target = resolveDiskPath(relPath)
      await fs.unlink(target)
    },
    rename: async ({ from, to }) => {
      if (env.failRename && env.failRename(from, to)) {
        throw Object.assign(new Error(`INJECTED_DISK_RENAME_FAIL:${from}->${to}`), { code: 'EIO' })
      }
      const src = resolveDiskPath(from)
      const dst = resolveDiskPath(to)
      await fs.mkdir(path.dirname(dst), { recursive: true })
      await fs.rename(src, dst)
    },
  },
}))

vi.mock('@capgo/capacitor-native-biometric', () => ({
  AccessControl: { BIOMETRY_CURRENT_SET: 2, NONE: 0 },
  NativeBiometric: {
    isAvailable: async () => ({ isAvailable: false, strongBiometryIsAvailable: false }),
    isCredentialsSaved: async () => ({ isSaved: false }),
    setCredentials: async () => {},
    deleteCredentials: async () => {},
    getSecureCredentials: async () => ({ username: '', password: '' }),
    getCredentials: async () => ({ username: '', password: '' }),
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
import {
  createMasterPasswordRotationCoordinator,
  probeMasterPasswordRotation,
} from '../src/application/masterPasswordRotationCoordinator.js'
import { STORAGE_KEYS } from '../src/platform/storage/keys.js'
import { ROTATION_TX_STATE } from '../src/services/masterPasswordChange.js'
import { restoreState } from '../src/platform/storage/restoreState.js'
import { writerAdmission } from '../src/platform/storage/writerAdmission.js'
import { preferenceStorage } from '../src/platform/storage/preferences.js'
import {
  KANATA_DATA_PATH,
  KANATA_BACKUP_PATH,
  KANATA_ROTATION_TARGET_PATH,
  encryptKanataData,
} from '../src/features/chat/storage/kanataRepository.js'
import { KANATA_ARCHIVE_DIRECTORY } from '../src/features/chat/storage/messageArchiveRepository.js'
import { createEmptyKanataData } from '../src/features/chat/domain/kanataCore.js'
import { instantiateWorldPreset } from '../src/features/chat/domain/presetCore.js'
import preset from '../src/features/chat/presets/abydos.v1.json' with { type: 'json' }

const OLD_PWD = 'Kanata-FR01-OldMaster-2026!'
const NEW_PWD = 'Kanata-FR01-NewMaster-2027#'
const sha256Hex = txt => createHash('sha256').update(txt, 'utf8').digest('hex')

function buildDataset(messageCount = 260, seedSuffix = 'main') {
  const base = instantiateWorldPreset(createEmptyKanataData(`user-${seedSuffix}`), preset, {
    initializationKey: `m6-fr01-${seedSuffix}`,
    now: 1700000000000,
    timeZone: 'Asia/Shanghai',
    idFactory: (kind, key) => `${kind}-${seedSuffix}-${[...key].reduce((v, c) => ((v * 31 + c.charCodeAt(0)) >>> 0), 1).toString(16)}`,
  })
  const worldId = base.worlds[0].id
  const conversationId = base.conversations[0].id
  const senderId = base.identities[0].id
  for (let i = 0; i < messageCount; i += 1) {
    base.messages.push({
      id: `msg-${seedSuffix}-${String(i).padStart(4, '0')}`,
      worldId,
      conversationId,
      role: 'user',
      senderType: 'user',
      senderId,
      senderNameSnapshot: `User-${seedSuffix}`,
      content: `Persistent payload #${i} (${seedSuffix})`,
      createdAt: 1700000010000 + i * 1000,
      revision: 1,
      status: 'complete',
      turnId: `turn-${seedSuffix}-${i}`,
      batchId: `batch-${seedSuffix}-${i}`,
    })
  }
  return base
}

async function listArchiveKeysOnDisk() {
  const dir = resolveDiskPath(KANATA_ARCHIVE_DIRECTORY)
  try {
    const names = await fs.readdir(dir)
    return names.filter(n => n.endsWith('.enc')).map(n => n.slice(0, -4)).sort()
  } catch (err) {
    if (err?.code === 'ENOENT') return []
    throw err
  }
}

/**
 * Real disk-persisted Native Rotation Control Bridge.
 * Every control record transition is serialized canonically, flushed with fh.sync(),
 * atomically renamed, and read back on disk so process-kill simulations and fault
 * injections exercise authentic control persistence semantics.
 */
function createDiskBackedNativeBridge(faultHooks = {}) {
  const readDiskState = async () => {
    try {
      const raw = await fs.readFile(env.nativeStatePath, 'utf8')
      return JSON.parse(raw)
    } catch (err) {
      if (err?.code === 'ENOENT') {
        const init = {
          state: 'FINALIZED',
          kind: 'genesis',
          scope: 'kanata-portable-v1',
          decisionDirection: '',
          sequence: 1,
          epoch: 1,
          txnId: 'genesis-init',
          ownerId: 'system-init',
          preparedDigest: '',
          abortOnly: false,
          cleanupStatus: 'NONE',
          participants: [],
          cleanupPendingParticipants: [],
          cleanupCompletedParticipants: [],
          payloadOwnerId: '',
          payloadEpoch: 0,
          gatePayload: null,
          statePayload: null,
        }
        await writeDiskState(init, 'genesis')
        return init
      }
      throw err
    }
  }

  const writeDiskState = async (st, label) => {
    if (faultHooks.beforeControlWrite && faultHooks.beforeControlWrite(label, st)) {
      throw Object.assign(new Error(`INJECTED_NATIVE_CONTROL_WRITE_FAIL:${label}`), { code: 'EIO' })
    }
    const serialized = JSON.stringify(st, null, 2)
    const tmpPath = `${env.nativeStatePath}.tmp-${Date.now()}-${Math.random().toString(16).slice(2)}`
    const fh = await fs.open(tmpPath, 'w')
    let renamed = false
    try {
      await fh.writeFile(serialized, 'utf8')
      if (faultHooks.beforeControlFsync && faultHooks.beforeControlFsync(label, st)) {
        throw Object.assign(new Error(`INJECTED_NATIVE_CONTROL_FSYNC_FAIL:${label}`), { code: 'EIO' })
      }
      await fh.sync()
    } finally {
      await fh.close()
    }
    try {
      // Pre-swap readback verification simulates durable journal / control readback integrity check before atomic swap
      const tmpReadback = await fs.readFile(tmpPath, 'utf8')
      if (tmpReadback !== serialized || (faultHooks.afterControlReadback && faultHooks.afterControlReadback(label, st))) {
        throw Object.assign(new Error(`NATIVE_CONTROL_READBACK_VERIFY_FAILED:${label}`), {
          code: 'NATIVE_CONTROL_READBACK_VERIFY_FAILED',
        })
      }
      await fs.rename(tmpPath, env.nativeStatePath)
      renamed = true
      const verifyRaw = await fs.readFile(env.nativeStatePath, 'utf8')
      if (verifyRaw !== serialized) {
        throw Object.assign(new Error(`NATIVE_CONTROL_READBACK_MISMATCH:${label}`), {
          code: 'NATIVE_CONTROL_READBACK_MISMATCH',
        })
      }
    } finally {
      if (!renamed) {
        await fs.rm(tmpPath, { force: true }).catch(() => {})
      }
    }
  }

  const probeFromState = st => {
    const blocked = st.state !== 'FINALIZED' || st.cleanupStatus === 'PENDING'
    const recoveryAction = st.state === 'FINALIZED'
      ? (st.cleanupStatus === 'PENDING' ? 'BLOCKED_FINALIZED_CLEANUP_PENDING' : 'READY')
      : `BLOCKED_${st.state}`
    const reasonCode = st.state === 'FINALIZED'
      ? (st.cleanupStatus === 'PENDING' ? 'ROTATION_CLEANUP_PENDING' : 'FINALIZED')
      : st.state
    const digest = `ndig-${st.sequence}`
    return {
      initialized: true,
      blocked,
      recoveryAction,
      reasonCode,
      state: st.state,
      kind: st.kind,
      scope: st.scope,
      abortOnly: st.abortOnly,
      decisionDirection: st.decisionDirection,
      txnId: st.txnId,
      ownerId: st.ownerId,
      sequence: st.sequence,
      epoch: st.epoch,
      preparedDigest: st.preparedDigest,
      recordDigest: digest,
      cleanupStatus: st.cleanupStatus,
      cleanupPendingParticipants: [...st.cleanupPendingParticipants],
      cleanupCompletedParticipants: [...st.cleanupCompletedParticipants],
      payloadOwnerId: st.payloadOwnerId,
      payloadEpoch: st.payloadEpoch,
      headRecord: {
        state: st.state,
        kind: st.kind,
        scope: st.scope,
        abortOnly: st.abortOnly,
        decisionDirection: st.decisionDirection,
        txnId: st.txnId,
        ownerId: st.ownerId,
        sequence: st.sequence,
        epoch: st.epoch,
        preparedDigest: st.preparedDigest,
        recordDigest: digest,
        cleanupStatus: st.cleanupStatus,
        cleanupPendingParticipants: [...st.cleanupPendingParticipants],
        cleanupCompletedParticipants: [...st.cleanupCompletedParticipants],
        payloadOwnerId: st.payloadOwnerId,
        payloadEpoch: st.payloadEpoch,
      },
    }
  }

  const responseHead = st => ({
    txnId: st.txnId, ownerId: st.ownerId, epoch: st.epoch,
    sequence: st.sequence, recordDigest: 'ndig-' + st.sequence,
  })
  const requireBoundHead = (args, st) => {
    const expected = responseHead(st)
    let code = ''
    if (args.txnId !== expected.txnId) code = 'CAS_TXN_MISMATCH'
    else if (args.expectedOwnerId !== expected.ownerId || args.expectedEpoch !== expected.epoch) code = 'CAS_OWNER_OR_EPOCH_MISMATCH'
    else if (args.expectedSeq !== expected.sequence) code = 'CAS_SEQUENCE_MISMATCH'
    else if (args.expectedDigest !== expected.recordDigest) code = 'CAS_DIGEST_MISMATCH'
    if (code) throw Object.assign(new Error(code), { code })
  }

  return {
    mutateRawStateOnDisk: async mutator => {
      const cur = await readDiskState()
      const next = await mutator(structuredClone(cur))
      const tmp = `${env.nativeStatePath}.tamper`
      await fs.writeFile(tmp, JSON.stringify(next, null, 2), 'utf8')
      await fs.rename(tmp, env.nativeStatePath)
    },
    probeState: async () => {
      if (faultHooks.onProbe) faultHooks.onProbe()
      const st = await readDiskState()
      return probeFromState(st)
    },
    beginRotationGateAndDrain: async args => {
      const st = await readDiskState()
      if (st.state !== 'FINALIZED' || st.cleanupStatus === 'PENDING') {
        throw Object.assign(new Error('TX_CONTROL_BLOCKED'), { code: 'TX_CONTROL_BLOCKED' })
      }
      const parts = Array.isArray(args.participants) && args.participants.length > 0
        ? [...new Set(args.participants)]
        : ['auth', 'passwords', 'chat', 'kanata-sqlite']
      const gatePayload = args.chatPreGatePayloadJson ? JSON.parse(args.chatPreGatePayloadJson) : null
      if (parts.includes('chat') && !gatePayload?.chat) {
        throw Object.assign(new Error('ROTATION_CHAT_BINDING_REQUIRED'), { code: 'ROTATION_CHAT_BINDING_REQUIRED' })
      }
      const next = {
        ...st,
        state: 'GATE',
        kind: 'kanata-master-password-rotation',
        scope: 'master-password-rotation-v1',
        decisionDirection: '',
        abortOnly: false,
        preparedDigest: '',
        cleanupStatus: 'NONE',
        participants: parts,
        cleanupPendingParticipants: [],
        cleanupCompletedParticipants: [],
        txnId: args.txnId,
        ownerId: args.ownerId,
        epoch: args.epoch,
        sequence: st.sequence + 1,
        payloadOwnerId: args.ownerId,
        payloadEpoch: args.epoch,
        gatePayload,
        statePayload: null,
      }
      await writeDiskState(next, 'gate')
      return { txnId: next.txnId, ownerId: next.ownerId, epoch: next.epoch, sequence: next.sequence, recordDigest: `ndig-${next.sequence}` }
    },
    prepareRotationTransaction: async args => {
      const st = await readDiskState()
      if (st.state !== 'GATE') throw Object.assign(new Error('CAS_STATE_DRIFT'), { code: 'CAS_STATE_DRIFT' })
      const parsed = args.participantPayloadJson ? JSON.parse(args.participantPayloadJson) : null
      if (st.participants.includes('chat') && !parsed?.chat) {
        throw Object.assign(new Error('ROTATION_CHAT_BINDING_REQUIRED'), { code: 'ROTATION_CHAT_BINDING_REQUIRED' })
      }
      const seq = st.sequence + 1
      const preparedDigest = `prep-${seq}`
      const next = {
        ...st,
        state: 'PREPARED',
        sequence: seq,
        preparedDigest,
        payloadOwnerId: st.ownerId,
        payloadEpoch: st.epoch,
        statePayload: parsed,
      }
      await writeDiskState(next, 'prepare')
      return {
        sequence: seq,
        recordDigest: `ndig-${seq}`,
        preparedDigest,
        previousGenerationId: 'gen-prev',
        targetGenerationId: 'gen-target',
        dekFingerprintBefore: 'aa'.repeat(32),
        dekFingerprintAfter: 'aa'.repeat(32),
        targetEnvelopeSha256Hex: 'bb'.repeat(32),
        recoveryVerifierDigest: 'cc'.repeat(32),
      }
    },
    commitRotationDecision: async args => {
      const st = await readDiskState()
      if (st.state !== 'PREPARED') throw Object.assign(new Error('CAS_STATE_DRIFT'), { code: 'CAS_STATE_DRIFT' })
      const next = {
        ...st,
        state: 'DECISION',
        decisionDirection: args.direction,
        sequence: st.sequence + 1,
      }
      await writeDiskState(next, `decision:${args.direction}`)
      return { sequence: next.sequence, recordDigest: `ndig-${next.sequence}`, decisionDirection: next.decisionDirection }
    },
    applyRotationTarget: async () => {
      const st = await readDiskState()
      if (st.state !== 'DECISION' || st.decisionDirection !== 'target') {
        throw Object.assign(new Error('RECOVERY_CAPABILITY_STATE_INVALID'), { code: 'RECOVERY_CAPABILITY_STATE_INVALID' })
      }
      return { applied: true }
    },
    finalizeRotationTransaction: async () => {
      const st = await readDiskState()
      if (st.state !== 'DECISION') {
        throw Object.assign(new Error('RECOVERY_CAPABILITY_STATE_INVALID'), { code: 'RECOVERY_CAPABILITY_STATE_INVALID' })
      }
      const next = {
        ...st,
        state: 'FINALIZED',
        cleanupStatus: 'PENDING',
        cleanupPendingParticipants: [...st.participants],
        cleanupCompletedParticipants: [],
        sequence: st.sequence + 1,
      }
      await writeDiskState(next, 'finalize')
      return {
        ...responseHead(next),
        sequence: next.sequence,
        recordDigest: `ndig-${next.sequence}`,
        finalized: true,
        blocked: true,
        decisionDirection: next.decisionDirection,
        cleanupStatus: next.cleanupStatus,
        cleanupPendingParticipants: [...next.cleanupPendingParticipants],
        cleanupCompletedParticipants: [],
      }
    },
    cleanupRotationRetired: async args => {
      const st = await readDiskState()
      requireBoundHead(args, st)
      if (st.state !== 'FINALIZED') {
        throw Object.assign(new Error('ROTATION_CLEANUP_BEFORE_FINALIZED'), { code: 'ROTATION_CLEANUP_BEFORE_FINALIZED' })
      }
      const completed = [...st.cleanupCompletedParticipants]
      if (st.participants.includes('kanata-sqlite') && !completed.includes('kanata-sqlite')) {
        completed.push('kanata-sqlite')
      }
      const pending = st.participants.filter(p => !completed.includes(p))
      const next = {
        ...st,
        cleanupCompletedParticipants: completed,
        cleanupPendingParticipants: pending,
        cleanupStatus: pending.length === 0 ? 'COMPLETE' : 'PENDING',
        sequence: st.sequence + 1,
      }
      await writeDiskState(next, 'cleanup-sqlite')
      return {
        ...responseHead(next),
        cleaned: true,
        blocked: next.cleanupStatus === 'PENDING',
        cleanupStatus: next.cleanupStatus,
        cleanupPendingParticipants: [...next.cleanupPendingParticipants],
        cleanupCompletedParticipants: [...next.cleanupCompletedParticipants],
      }
    },
    confirmRotationCleanup: async args => {
      const st = await readDiskState()
      if (st.state !== 'FINALIZED') {
        throw Object.assign(new Error('CAS_STATE_DRIFT'), { code: 'CAS_STATE_DRIFT' })
      }
      requireBoundHead(args, st)
      const incoming = Array.isArray(args.completedParticipants) ? args.completedParticipants : []
      if (incoming.length === 0 || incoming.some(p => p === 'kanata-sqlite' || !st.participants.includes(p))) {
        throw Object.assign(new Error('CAS_CLEANUP_PARTICIPANT_INVALID'), { code: 'CAS_CLEANUP_PARTICIPANT_INVALID' })
      }
      const completed = [...new Set([...st.cleanupCompletedParticipants, ...incoming])]
      const pending = st.participants.filter(p => !completed.includes(p))
      const next = {
        ...st,
        cleanupCompletedParticipants: completed,
        cleanupPendingParticipants: pending,
        cleanupStatus: pending.length === 0 ? 'COMPLETE' : 'PENDING',
        sequence: st.sequence + 1,
      }
      await writeDiskState(next, `confirmCleanup:${incoming.join(',')}`)
      return {
        ...responseHead(next),
        confirmed: true,
        blocked: next.cleanupStatus === 'PENDING',
        ready: next.cleanupStatus === 'COMPLETE',
        cleanupStatus: next.cleanupStatus,
        cleanupPendingParticipants: [...pending],
        cleanupCompletedParticipants: [...completed],
        sequence: next.sequence,
        recordDigest: `ndig-${next.sequence}`,
      }
    },
    readRotationRecoveryMaterial: async args => {
      if (faultHooks.onReadMaterial) return faultHooks.onReadMaterial(await readDiskState(), args)
      const st = await readDiskState()
      if (!args?.txnId || args.txnId !== st.txnId) {
        throw Object.assign(new Error('ROTATION_RECOVERY_TXN_MISMATCH'), { code: 'ROTATION_RECOVERY_TXN_MISMATCH' })
      }
      if (!args?.ownerId || args.ownerId !== st.ownerId) {
        throw Object.assign(new Error('ROTATION_RECOVERY_OWNER_MISMATCH'), { code: 'ROTATION_RECOVERY_OWNER_MISMATCH' })
      }
      if (!(Number(args?.epoch) > 0) || Number(args.epoch) !== st.epoch) {
        throw Object.assign(new Error('ROTATION_RECOVERY_EPOCH_MISMATCH'), { code: 'ROTATION_RECOVERY_EPOCH_MISMATCH' })
      }
      const payload = (st.state === 'GATE' || st.abortOnly) ? st.gatePayload : st.statePayload
      if (!payload) {
        throw Object.assign(new Error('ROTATION_RECOVERY_MATERIAL_MISSING'), { code: 'ROTATION_RECOVERY_MATERIAL_MISSING' })
      }
      return {
        version: 1,
        kind: st.kind,
        scope: st.scope,
        txnId: st.txnId,
        ownerId: st.ownerId,
        epoch: st.epoch,
        payloadOwnerId: st.payloadOwnerId,
        payloadEpoch: st.payloadEpoch,
        state: st.state,
        direction: st.decisionDirection,
        abortOnly: st.abortOnly,
        cleanupStatus: st.cleanupStatus,
        participants: [...st.participants],
        cleanupPendingParticipants: [...st.cleanupPendingParticipants],
        cleanupCompletedParticipants: [...st.cleanupCompletedParticipants],
        chat: payload.chat || null,
        auth: payload.auth || null,
        passwords: payload.passwords || null,
      }
    },
    recoverRotationAuthoritative: async args => {
      const st = await readDiskState()
      requireBoundHead(args, st)
      const dir = st.state === 'DECISION' && st.decisionDirection === 'target'
        ? 'target'
        : (st.state === 'FINALIZED' ? st.decisionDirection : 'previous')
      const reqOwner = args?.ownerId || st.ownerId
      const needTakeover = Boolean(reqOwner && reqOwner !== st.ownerId)
      const next = {
        ...st,
        state: 'FINALIZED',
        decisionDirection: dir,
        ownerId: needTakeover ? reqOwner : st.ownerId,
        epoch: needTakeover ? st.epoch + 1 : st.epoch,
        abortOnly: st.state === 'GATE' ? true : st.abortOnly,
        cleanupStatus: st.cleanupStatus === 'COMPLETE' ? 'COMPLETE' : 'PENDING',
        cleanupPendingParticipants: st.cleanupStatus === 'COMPLETE'
          ? []
          : (st.cleanupPendingParticipants.length > 0 ? [...st.cleanupPendingParticipants] : [...st.participants]),
        sequence: st.sequence + 1,
      }
      if (next.participants.includes('kanata-sqlite') && !next.cleanupCompletedParticipants.includes('kanata-sqlite')) {
        next.cleanupCompletedParticipants = [...next.cleanupCompletedParticipants, 'kanata-sqlite']
        next.cleanupPendingParticipants = next.participants.filter(p => !next.cleanupCompletedParticipants.includes(p))
        next.cleanupStatus = next.cleanupPendingParticipants.length === 0 ? 'COMPLETE' : 'PENDING'
      }
      await writeDiskState(next, `recover:${st.state}`)
      return {
        ...responseHead(next),
        recovered: next.cleanupStatus === 'COMPLETE',
        blocked: next.cleanupStatus === 'PENDING',
        state: 'FINALIZED',
        convergedDirection: dir,
        cleanupStatus: next.cleanupStatus,
        cleanupPendingParticipants: [...next.cleanupPendingParticipants],
        cleanupCompletedParticipants: [...next.cleanupCompletedParticipants],
      }
    },
  }
}

async function readCurrentMaterial(bridge) {
  const st = await bridge.probeState()
  return bridge.readRotationRecoveryMaterial({
    txnId: st.txnId,
    ownerId: st.ownerId,
    epoch: st.epoch,
  })
}

async function simulateProcessColdStart(nativeBridge = null) {
  restoreState.blocked = true
  restoreState.busy = false
  restoreState.message = ''
  restoreState.syncError = ''
  if (writerAdmission.isOpen()) {
    writerAdmission.markClosed('boot_probe')
  }
  await preferenceStorage.flush()
  setActivePinia(createPinia())
  const auth = useAuthStore()
  const access = useProtectedAccessStore()
  const bootProbe = await probeMasterPasswordRotation({ nativeBridge, throwOnCorrupt: false })
  if (bootProbe.status === 'CLEAN' && !bootProbe.blocked && !bootProbe.pending && !bootProbe.conflict && !bootProbe.rollbackFailed) {
    restoreState.blocked = false
    await writerAdmission.reopenAfterVerifiedReady(() => ({ allowed: true, reason: 'COLD_START_BOOT_CLEAN' }))
  } else if (writerAdmission.isOpen()) {
    writerAdmission.markClosed(bootProbe.reasonCode || 'COLD_START_BLOCKED')
  }
  await auth.loadAuthData({ checkBiometric: false }).catch(() => {})
  return { auth, access, bootProbe }
}

async function seedWorldOnDisk({ messageCount = 260 } = {}) {
  const auth = useAuthStore()
  await auth.setMasterPassword(OLD_PWD)
  const access = useProtectedAccessStore()
  expect(await access.ensureModules()).toBe(true)

  const vault = usePasswordVaultStore()
  vault.addRecord({ id: 'fr01-vault-1', appName: 'SynthVault', account: 'user-a', password: 'synthetic-password-v1', category: '工作' })
  vault.addRecord({ id: 'fr01-vault-2', appName: 'SynthCloud', account: 'user-b', password: 'synthetic-password-v2', category: '隐私' })
  await vault.flush()

  const kanata = useKanataStore()
  const seeded = buildDataset(messageCount, 'orig')
  await kanata.restoreSnapshot(seeded)
  const worldId = seeded.worlds[0].id
  const conversationId = seeded.conversations[0].id
  const archived = await kanata.archiveHistory({ worldId, conversationId, keepRecent: 60 })
  expect(archived.pages).toBe(4)
  await kanata.flush()

  return { auth, access, vault, kanata, worldId, conversationId, archived }
}

function buildCoord(auth, access, nativeBridge) {
  return createMasterPasswordRotationCoordinator({
    authStore: auth,
    getProtectedParticipants: () => access.rotationParticipants(),
    nativeBridge,
  })
}

async function verifyIntactWorld({ password, expectedArchiveKeys, expectedVaultCount = 2, worldId, conversationId, nativeBridge }) {
  const auth = useAuthStore()
  expect(await auth.unlockWithPassword(password, { nativeBridge })).toBe(true)
  const access = useProtectedAccessStore()
  expect(await access.ensureModules()).toBe(true)

  const vault = usePasswordVaultStore()
  expect(vault.records).toHaveLength(expectedVaultCount)

  const kanata = useKanataStore()
  expect(kanata.snapshot?.messages).toHaveLength(60)
  expect(kanata.snapshot?.messageArchives).toHaveLength(4)
  const activeKeys = kanata.snapshot.messageArchives.map(p => p.key).sort()
  expect(activeKeys).toEqual([...expectedArchiveKeys].sort())

  const historyIds = new Set()
  let cursor = null
  for (let i = 0; i < 6; i += 1) {
    const page = await kanata.readHistory({ worldId, conversationId, cursor, limit: 50 })
    for (const msg of page.messages) historyIds.add(msg.id)
    if (!page.hasMore || !page.cursor) break
    cursor = page.cursor
  }
  expect(historyIds.size).toBe(260)
}

async function captureDiskTreeSnapshot() {
  const walk = async (dir, prefix = '') => {
    const out = []
    const entries = await fs.readdir(dir, { withFileTypes: true })
    for (const entry of entries) {
      const full = path.join(dir, entry.name)
      const rel = prefix ? `${prefix}/${entry.name}` : entry.name
      if (entry.isDirectory()) {
        out.push(...(await walk(full, rel)))
      } else {
        out.push([rel, await fs.readFile(full, 'utf8')])
      }
    }
    return out
  }
  const files = await walk(env.filesDir)
  const prefs = await fs.readFile(env.prefsPath, 'utf8').catch(() => null)
  const native = await fs.readFile(env.nativeStatePath, 'utf8').catch(() => null)
  return { files, prefs, native }
}

async function restoreDiskTreeSnapshot(snap) {
  await fs.rm(env.filesDir, { recursive: true, force: true })
  await fs.mkdir(resolveDiskPath(KANATA_ARCHIVE_DIRECTORY), { recursive: true })
  for (const [rel, content] of snap.files) {
    const full = resolveDiskPath(rel)
    await fs.mkdir(path.dirname(full), { recursive: true })
    await fs.writeFile(full, content, 'utf8')
  }
  if (snap.prefs !== null) await fs.writeFile(env.prefsPath, snap.prefs, 'utf8')
  else await fs.rm(env.prefsPath, { force: true })
  if (snap.native !== null) await fs.writeFile(env.nativeStatePath, snap.native, 'utf8')
  else await fs.rm(env.nativeStatePath, { force: true })
}

describe('M6-FR-01 Native-only Recovery Chat 身份绑定与跨层清理持久化（真实磁盘 I/O + 故障注入）', () => {
  beforeEach(async () => {
    vi.stubGlobal('crypto', webcrypto)
    env.rootDir = await fs.mkdtemp(path.join(os.tmpdir(), 'kanata-m6-fr01-'))
    env.filesDir = path.join(env.rootDir, 'cap-data')
    env.prefsPath = path.join(env.rootDir, 'preferences.json')
    env.nativeStatePath = path.join(env.rootDir, 'native-control-state.json')
    await fs.mkdir(resolveDiskPath(KANATA_ARCHIVE_DIRECTORY), { recursive: true })
    env.failPrefSet = null
    env.failPrefRemove = null
    env.failPrefFsync = null
    env.failFileWrite = null
    env.failFileFsync = null
    env.failFileDelete = null
    env.failDeleteAfterCount = 0
    env.deleteCallCount = 0
    env.failRename = null
    env.alerts.length = 0
    env.toasts.length = 0
    Object.assign(restoreState, { blocked: false, busy: false, message: '', syncError: '' })
    await writerAdmission.reopenAfterVerifiedReady(() => ({ allowed: true, reason: 'TEST_INIT' }))
    await preferenceStorage.flush()
    setActivePinia(createPinia())
  })

  afterEach(async () => {
    env.failPrefSet = null
    env.failPrefRemove = null
    env.failPrefFsync = null
    env.failFileWrite = null
    env.failFileFsync = null
    env.failFileDelete = null
    env.failDeleteAfterCount = 0
    env.failRename = null
    await preferenceStorage.flush().catch(() => {})
    if (env.rootDir) {
      await fs.rm(env.rootDir, { recursive: true, force: true, maxRetries: 6, retryDelay: 50 }).catch(() => {})
    }
  })

  it('FR-01: JS slot 丢失时 Target Native-only Recovery 严格校验完整身份并完成磁盘级恢复', { timeout: 30000 }, async () => {
    const bridge = createDiskBackedNativeBridge()
    const { auth, access, kanata, worldId, conversationId } = await seedWorldOnDisk()
    const oldArchiveKeys = kanata.snapshot.messageArchives.map(p => p.key).sort()

    await expect(buildCoord(auth, access, bridge).rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: {
        afterFinalized: async () => {
          throw new Error('SIMULATE_CRASH_AT_FINALIZED')
        },
      },
    })).rejects.toThrow('SIMULATE_CRASH_AT_FINALIZED')

    const capturedTargetKeys = [...(await readCurrentMaterial(bridge)).chat.targetArchiveKeys].sort()

    // Completely delete JS rotation control record from disk (JS slot + cleanupPending both gone)
    const prefsAfter = await readPrefsDisk()
    delete prefsAfter[STORAGE_KEYS.masterPasswordRotationTx]
    await writePrefsDiskAtomic(prefsAfter, 'delete-js-slot')

    const { auth: bootAuth, access: bootAccess } = await simulateProcessColdStart(bridge)
    const probed = await probeMasterPasswordRotation({ nativeBridge: bridge })
    expect(probed.status).toBe('PENDING_RECOVERY')
    expect(probed.blocked).toBe(true)
    expect(probed.action).toBe('RECOVER_TARGET_NATIVE_ONLY')
    expect(probed.cleanupStatus).toBe('PENDING')

    const rec = await buildCoord(bootAuth, bootAccess, bridge).recover(NEW_PWD)
    expect(rec.recovered).toBe(true)
    expect(rec.direction).toBe('target')

    // Old archive files and staging target header must be gone from disk; target files preserved
    const onDiskKeys = await listArchiveKeysOnDisk()
    expect(onDiskKeys).toEqual(capturedTargetKeys)
    expect(onDiskKeys.some(k => oldArchiveKeys.includes(k))).toBe(false)
    await expect(fs.stat(resolveDiskPath(KANATA_ROTATION_TARGET_PATH))).rejects.toMatchObject({ code: 'ENOENT' })

    const postProbe = await probeMasterPasswordRotation({ nativeBridge: bridge })
    expect(postProbe.status).toBe('CLEAN')
    expect(postProbe.blocked).toBe(false)
    expect(writerAdmission.getState()).toBe('OPEN')

    await simulateProcessColdStart(bridge)
    await verifyIntactWorld({
      password: NEW_PWD,
      expectedArchiveKeys: capturedTargetKeys,
      worldId,
      conversationId,
      nativeBridge: bridge,
    })
  })

  it('FR-02: JS slot 丢失时 Previous Native-only Recovery 对称验证身份并零误删旧归档', { timeout: 30000 }, async () => {
    const bridge = createDiskBackedNativeBridge()
    const { auth, access, kanata, worldId, conversationId } = await seedWorldOnDisk()
    const oldArchiveKeys = kanata.snapshot.messageArchives.map(p => p.key).sort()

    let preparedSnap = null
    await expect(buildCoord(auth, access, bridge).rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: {
        afterPrepared: async () => {
          preparedSnap = await captureDiskTreeSnapshot()
          throw new Error('SIMULATE_SIGKILL_AT_PREPARED')
        },
      },
    })).rejects.toThrow('SIMULATE_SIGKILL_AT_PREPARED')

    await restoreDiskTreeSnapshot(preparedSnap)
    const capturedTargetKeys = [...(await readCurrentMaterial(bridge)).chat.targetArchiveKeys].sort()

    const prefsAfter = await readPrefsDisk()
    delete prefsAfter[STORAGE_KEYS.masterPasswordRotationTx]
    await writePrefsDiskAtomic(prefsAfter, 'delete-js-slot-prev')

    const { auth: bootAuth, access: bootAccess } = await simulateProcessColdStart(bridge)
    const probed = await probeMasterPasswordRotation({ nativeBridge: bridge })
    expect(probed.action).toBe('RECOVER_PREVIOUS_NATIVE_ONLY')
    expect(probed.unlockMode).toBe('PREVIOUS')

    expect(await bootAuth.unlockWithPassword(NEW_PWD, { unlockApp: false, nativeBridge: bridge })).toBe(false)
    const rec = await buildCoord(bootAuth, bootAccess, bridge).recover(OLD_PWD)
    expect(rec.recovered).toBe(true)
    expect(rec.direction).toBe('previous')

    const onDiskKeys = await listArchiveKeysOnDisk()
    expect(onDiskKeys).toEqual(oldArchiveKeys)
    expect(onDiskKeys.some(k => capturedTargetKeys.includes(k))).toBe(false)
    await expect(fs.stat(resolveDiskPath(KANATA_ROTATION_TARGET_PATH))).rejects.toMatchObject({ code: 'ENOENT' })

    const postProbe = await probeMasterPasswordRotation({ nativeBridge: bridge })
    expect(postProbe.status).toBe('CLEAN')

    await simulateProcessColdStart(bridge)
    await verifyIntactWorld({
      password: OLD_PWD,
      expectedArchiveKeys: oldArchiveKeys,
      worldId,
      conversationId,
      nativeBridge: bridge,
    })
  })

  it('FR-03: Target Header 被替换为同密码(NEW_PWD)但不同身份的有效 Header -> Fail-Closed 且零误删', { timeout: 30000 }, async () => {
    const bridge = createDiskBackedNativeBridge()
    const { auth, access, kanata } = await seedWorldOnDisk()
    const oldArchiveKeys = kanata.snapshot.messageArchives.map(p => p.key).sort()

    await expect(buildCoord(auth, access, bridge).rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: {
        afterFinalized: () => { throw new Error('CRASH_FOR_HEADER_SWAP') },
      },
    })).rejects.toThrow('CRASH_FOR_HEADER_SWAP')

    // Delete JS record so Native-only path runs
    const prefs = await readPrefsDisk()
    delete prefs[STORAGE_KEYS.masterPasswordRotationTx]
    await writePrefsDiskAtomic(prefs, 'drop-js-rec')

    // Overwrite KANATA_ROTATION_TARGET_PATH with a valid Kanata dataset encrypted with exact same NEW_PWD,
    // referencing the real active dataset's world? No: completely DIFFERENT identity!
    const rogueData = buildDataset(12, 'rogue-target-identity')
    const rogueCipher = encryptKanataData(rogueData, NEW_PWD)
    const targetFile = resolveDiskPath(KANATA_ROTATION_TARGET_PATH)
    await fs.writeFile(targetFile, rogueCipher, 'utf8')
    const keysBeforeRecover = await listArchiveKeysOnDisk()

    const { auth: bootAuth, access: bootAccess } = await simulateProcessColdStart(bridge)
    await expect(buildCoord(bootAuth, bootAccess, bridge).recover(NEW_PWD))
      .rejects.toMatchObject({
        code: expect.stringMatching(/KANATA_ROTATION_TARGET_DIGEST_MISMATCH|KANATA_ROTATION_TARGET_IDENTITY_MISMATCH/),
      })

    // Zero archives deleted, Native still blocked
    expect(await listArchiveKeysOnDisk()).toEqual(keysBeforeRecover)
    expect(keysBeforeRecover.filter(k => oldArchiveKeys.includes(k))).toEqual(oldArchiveKeys)
    const postProbe = await probeMasterPasswordRotation({ nativeBridge: bridge, throwOnCorrupt: false })
    expect(postProbe.blocked).toBe(true)
    expect(postProbe.cleanupStatus).toBe('PENDING')
    expect(writerAdmission.getState()).toBe('CLOSED')
  })

  it('FR-04: Previous Header 被替换为同密码(OLD_PWD)但错误身份的有效 Header -> Fail-Closed 且零误删', { timeout: 30000 }, async () => {
    const bridge = createDiskBackedNativeBridge()
    const { auth, access } = await seedWorldOnDisk()

    let preparedSnap = null
    await expect(buildCoord(auth, access, bridge).rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: {
        afterPrepared: async () => {
          preparedSnap = await captureDiskTreeSnapshot()
          throw new Error('SIGKILL_FOR_PREV_SWAP')
        },
      },
    })).rejects.toThrow('SIGKILL_FOR_PREV_SWAP')

    await restoreDiskTreeSnapshot(preparedSnap)
    const prefs = await readPrefsDisk()
    delete prefs[STORAGE_KEYS.masterPasswordRotationTx]
    await writePrefsDiskAtomic(prefs, 'drop-js-prev')

    const roguePrevCipher = encryptKanataData(buildDataset(8, 'rogue-prev-identity'), OLD_PWD)
    await fs.writeFile(resolveDiskPath(KANATA_DATA_PATH), roguePrevCipher, 'utf8')
    await fs.writeFile(resolveDiskPath(KANATA_BACKUP_PATH), roguePrevCipher, 'utf8')
    const keysBeforeRecover = await listArchiveKeysOnDisk()

    const { auth: bootAuth, access: bootAccess } = await simulateProcessColdStart(bridge)
    await expect(buildCoord(bootAuth, bootAccess, bridge).recover(OLD_PWD))
      .rejects.toMatchObject({
        code: expect.stringMatching(/KANATA_PREVIOUS_DIGEST_MISMATCH|KANATA_PREVIOUS_IDENTITY_MISMATCH/),
      })

    expect(await listArchiveKeysOnDisk()).toEqual(keysBeforeRecover)
    const postProbe = await probeMasterPasswordRotation({ nativeBridge: bridge, throwOnCorrupt: false })
    expect(postProbe.blocked).toBe(true)
    expect(writerAdmission.getState()).toBe('CLOSED')
  })

  it('FR-05: Native 身份摘要缺失、损坏、owner/epoch 不匹配与 placeholder 均 Fail-Closed', { timeout: 30000 }, async () => {
    const { auth, access, kanata } = await seedWorldOnDisk()

    // Direct store invocation with null or legacy placeholder slot must fail closed immediately
    await expect(kanata.cleanupPasswordRotation({
      direction: 'target',
      slot: null,
      newPassword: OLD_PWD,
    })).rejects.toMatchObject({ code: 'KANATA_ROTATION_BINDING_MISSING' })

    await expect(kanata.cleanupPasswordRotation({
      direction: 'target',
      slot: { metadata: { nativeRecoveryPlaceholder: true } },
      newPassword: OLD_PWD,
    })).rejects.toMatchObject({ code: 'KANATA_ROTATION_BINDING_MISSING' })

    // Missing digest despite hasTargetHeader = true must never skip verification
    await expect(kanata.cleanupPasswordRotation({
      direction: 'target',
      slot: { targetDigest: '', metadata: { hasTargetHeader: true, targetIdentityDigest: 'aa', targetArchiveKeys: [] } },
      newPassword: OLD_PWD,
    })).rejects.toMatchObject({ code: 'KANATA_TARGET_DIGEST_REQUIRED' })

    // Native bridge material corruption / missing chat binding / owner mismatch -> Fail-Closed
    let injectCorruptMaterial = null
    const bridge = createDiskBackedNativeBridge({
      onReadMaterial: (st, args) => {
        if (injectCorruptMaterial) return injectCorruptMaterial(st, args)
        return undefined
      },
    })
    await expect(buildCoord(auth, access, bridge).rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: {
        afterFinalized: () => { throw new Error('CRASH_FOR_MAT_CORRUPT') },
      },
    })).rejects.toThrow('CRASH_FOR_MAT_CORRUPT')

    const prefs = await readPrefsDisk()
    delete prefs[STORAGE_KEYS.masterPasswordRotationTx]
    await writePrefsDiskAtomic(prefs, 'drop-js-mat')

    const rawState = JSON.parse(await fs.readFile(env.nativeStatePath, 'utf8'))

    // (a0) Missing auth binding in recovery material -> AUTH_FAILED
    injectCorruptMaterial = st => ({ ...st, txnId: rawState.txnId, ownerId: rawState.ownerId, epoch: rawState.epoch, auth: null, chat: st.statePayload.chat })
    let boot = await simulateProcessColdStart(bridge)
    await expect(buildCoord(boot.auth, boot.access, bridge).recover(NEW_PWD))
      .rejects.toMatchObject({ code: 'AUTH_FAILED' })

    // (a) Missing chat binding in recovery material
    injectCorruptMaterial = st => ({
      ...st,
      txnId: rawState.txnId,
      ownerId: rawState.ownerId,
      epoch: rawState.epoch,
      chat: null,
      auth: st.statePayload.auth,
      passwords: st.statePayload.passwords,
    })
    boot = await simulateProcessColdStart(bridge)
    await expect(buildCoord(boot.auth, boot.access, bridge).recover(NEW_PWD))
      .rejects.toMatchObject({ code: 'ROTATION_CHAT_BINDING_REQUIRED' })

    // (b) payloadOwnerId / ownerId mismatch in recovery material -> Fail-Closed at BOTH auth gate & coordinator slot gate
    injectCorruptMaterial = st => ({
      ...st,
      txnId: rawState.txnId,
      ownerId: 'tampered-owner',
      epoch: rawState.epoch,
      chat: st.statePayload.chat,
      auth: st.statePayload.auth,
      passwords: st.statePayload.passwords,
    })
    boot = await simulateProcessColdStart(bridge)
    await expect(buildCoord(boot.auth, boot.access, bridge).recover(NEW_PWD))
      .rejects.toMatchObject({ code: 'AUTH_FAILED' })

    let readCallCount = 0
    injectCorruptMaterial = st => {
      readCallCount += 1
      return {
        ...st,
        txnId: rawState.txnId,
        ownerId: readCallCount === 1 ? rawState.ownerId : 'tampered-owner',
        epoch: rawState.epoch,
        chat: st.statePayload.chat,
        auth: st.statePayload.auth,
        passwords: st.statePayload.passwords,
      }
    }
    boot = await simulateProcessColdStart(bridge)
    await expect(buildCoord(boot.auth, boot.access, bridge).recover(NEW_PWD))
      .rejects.toMatchObject({ code: 'ROTATION_RECOVERY_IDENTITY_MISMATCH' })

    // (c) Chat targetDigest omitted inside recovery material
    injectCorruptMaterial = st => ({
      ...st,
      txnId: rawState.txnId,
      ownerId: rawState.ownerId,
      epoch: rawState.epoch,
      chat: { ...st.statePayload.chat, targetDigest: '' },
      auth: st.statePayload.auth,
      passwords: st.statePayload.passwords,
    })
    boot = await simulateProcessColdStart(bridge)
    await expect(buildCoord(boot.auth, boot.access, bridge).recover(NEW_PWD))
      .rejects.toMatchObject({ code: 'KANATA_TARGET_DIGEST_REQUIRED' })

    expect(writerAdmission.getState()).toBe('CLOSED')
  })

  it('FR-06: Archive Keys 被篡改或注入未授权引用 -> Fail-Closed 且零误删', { timeout: 30000 }, async () => {
    const bridge = createDiskBackedNativeBridge()
    const { auth, access, kanata } = await seedWorldOnDisk()
    const rogueKey = sha256Hex('rogue-archive-page')

    // Case A (direct store check before rotation blocks writers): Header referencing an unauthorized archive keyset -> Fail-Closed
    await expect(kanata.cleanupPasswordRotation({
      direction: 'previous',
      slot: {
        previousDigest: sha256Hex(await fs.readFile(resolveDiskPath(KANATA_DATA_PATH), 'utf8')),
        metadata: {
          hasPreviousHeader: true,
          previousIdentityDigest: 'wrong-id',
          previousArchiveKeys: [rogueKey],
        },
      },
      currentPassword: OLD_PWD,
    })).rejects.toMatchObject({
      code: expect.stringMatching(/KANATA_PREVIOUS_IDENTITY_MISMATCH|KANATA_ARCHIVE_KEYSET_MISMATCH/),
    })

    // Case B: Unauthorized archive key injected into targetArchiveKeys in Native material
    await expect(buildCoord(auth, access, bridge).rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: {
        afterFinalized: () => { throw new Error('CRASH_FOR_KEY_TAMPER') },
      },
    })).rejects.toThrow('CRASH_FOR_KEY_TAMPER')

    const prefs = await readPrefsDisk()
    delete prefs[STORAGE_KEYS.masterPasswordRotationTx]
    await writePrefsDiskAtomic(prefs, 'drop-js-key-tamper')

    await bridge.mutateRawStateOnDisk(st => {
      st.statePayload.chat.targetArchiveKeys = [...st.statePayload.chat.targetArchiveKeys.slice(0, -1), rogueKey]
      return st
    })

    const keysBefore = await listArchiveKeysOnDisk()
    const boot = await simulateProcessColdStart(bridge)
    await expect(buildCoord(boot.auth, boot.access, bridge).recover(NEW_PWD))
      .rejects.toMatchObject({ code: 'KANATA_ARCHIVE_KEYSET_MISMATCH' })
    expect(await listArchiveKeysOnDisk()).toEqual(keysBefore)
    expect(writerAdmission.getState()).toBe('CLOSED')
  })

  it('FR-07 & FR-08: JS Chat 清理失败 & JS cleanupPending 写入失败 -> Native 保留阻塞状态且冷启动不可误判 CLEAN', { timeout: 30000 }, async () => {
    const bridge = createDiskBackedNativeBridge()
    const { auth, access } = await seedWorldOnDisk()

    // Inject BOTH: JS cleanupPending control-record write failure AND disk archive delete failure
    env.failPrefSet = key => {
      if (key !== STORAGE_KEYS.masterPasswordRotationTx) return false
      return env.__forceCleanupPrefFail === true
    }
    env.failFileDelete = p => p.includes(`${KANATA_ARCHIVE_DIRECTORY}/`)

    await expect(buildCoord(auth, access, bridge).rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: {
        afterDecision: () => {
          env.__forceCleanupPrefFail = true
        },
      },
    })).rejects.toThrow()

    env.__forceCleanupPrefFail = false

    // Even if JS control record update failed during/after finalize, Native retains CLEANUP_PENDING + blocked
    const nativeAfter = await bridge.probeState()
    expect(nativeAfter.state).toBe('FINALIZED')
    expect(nativeAfter.cleanupStatus).toBe('PENDING')
    expect(nativeAfter.blocked).toBe(true)

    // Cold-start MUST inspect Native authority and report PENDING_RECOVERY (NEVER CLEAN!)
    const boot = await simulateProcessColdStart(bridge)
    const probed = await probeMasterPasswordRotation({ nativeBridge: bridge })
    expect(probed.status).toBe('PENDING_RECOVERY')
    expect(probed.blocked).toBe(true)
    expect(probed.cleanupStatus).toBe('PENDING')

    // Ordinary writer must remain blocked during cleanup pending
    env.failFileDelete = null
    await boot.auth.refreshRotationState({ nativeBridge: bridge })
    expect(restoreState.blocked).toBe(true)
    expect(writerAdmission.getState()).toBe('CLOSED')

    // Retry cleanup after fault clears -> converges cleanly
    const rec = await buildCoord(boot.auth, boot.access, bridge).recover(NEW_PWD)
    expect(rec.recovered).toBe(true)
    expect((await probeMasterPasswordRotation({ nativeBridge: bridge })).status).toBe('CLEAN')
  })

  it('FR-09 & FR-10: Cleanup Pending 后强杀进程 + 同时丢失 JS slot 与 cleanupPending -> 仍由 Native 权威驱动恢复', { timeout: 30000 }, async () => {
    const bridge = createDiskBackedNativeBridge()
    const { auth, access, worldId, conversationId } = await seedWorldOnDisk()

    await expect(buildCoord(auth, access, bridge).rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: {
        afterFinalized: () => {
          throw new Error('PROCESS_SIGKILL_CLEANUP_PENDING')
        },
      },
    })).rejects.toThrow('PROCESS_SIGKILL_CLEANUP_PENDING')

    const expectedTargetKeys = [...(await readCurrentMaterial(bridge)).chat.targetArchiveKeys].sort()

    // Cold start 1: JS record still present -> PENDING_RECOVERY
    let boot = await simulateProcessColdStart(bridge)
    let probed = await probeMasterPasswordRotation({ nativeBridge: bridge })
    expect(probed.status).toBe('PENDING_RECOVERY')
    expect(probed.cleanupStatus).toBe('PENDING')

    // Cold start 2: ALSO wipe JS rotation record completely (`JS = absent` while Native = FINALIZED + CLEANUP_PENDING)
    const prefs = await readPrefsDisk()
    delete prefs[STORAGE_KEYS.masterPasswordRotationTx]
    await writePrefsDiskAtomic(prefs, 'wipe-js-control')

    boot = await simulateProcessColdStart(bridge)
    probed = await probeMasterPasswordRotation({ nativeBridge: bridge })
    expect(probed.status).toBe('PENDING_RECOVERY')
    expect(probed.action).toBe('RECOVER_TARGET_NATIVE_ONLY')
    expect(probed.blocked).toBe(true)

    const rec = await buildCoord(boot.auth, boot.access, bridge).recover(NEW_PWD)
    expect(rec.recovered).toBe(true)
    expect((await probeMasterPasswordRotation({ nativeBridge: bridge })).status).toBe('CLEAN')

    await simulateProcessColdStart(bridge)
    await verifyIntactWorld({
      password: NEW_PWD,
      expectedArchiveKeys: expectedTargetKeys,
      worldId,
      conversationId,
      nativeBridge: bridge,
    })
  })

  it('FR-11: Chat 清理完成但 Vault 清理失败 -> 已确认 Chat 且不得解除最终阻塞', { timeout: 30000 }, async () => {
    const bridge = createDiskBackedNativeBridge()
    const { auth, access } = await seedWorldOnDisk()

    // Delete of retired Vault target keys fails AFTER Chat archive cleanup succeeds
    env.failPrefRemove = key => key === STORAGE_KEYS.passwordVaultTarget

    await expect(buildCoord(auth, access, bridge).rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
    })).rejects.toMatchObject({ code: 'ROTATION_CLEANUP_FAILED' })

    const nativeState = await bridge.probeState()
    expect(nativeState.state).toBe('FINALIZED')
    expect(nativeState.cleanupStatus).toBe('PENDING')
    expect(nativeState.blocked).toBe(true)
    expect(nativeState.cleanupCompletedParticipants).toContain('chat')
    expect(nativeState.cleanupPendingParticipants).toContain('passwords')
    expect(writerAdmission.getState()).toBe('CLOSED')
    expect(restoreState.blocked).toBe(true)

    // Cold start still blocked until passwords cleanup succeeds
    env.failPrefRemove = null
    const boot = await simulateProcessColdStart(bridge)
    expect((await probeMasterPasswordRotation({ nativeBridge: bridge })).status).toBe('PENDING_RECOVERY')
    const rec = await buildCoord(boot.auth, boot.access, bridge).recover(NEW_PWD)
    expect(rec.recovered).toBe(true)
    expect((await probeMasterPasswordRotation({ nativeBridge: bridge })).status).toBe('CLEAN')
  })

  it('FR-12: 全部清理完成但最终确认(write/fsync/readback)前失败退出 -> 冷启动幂等收敛并放行', { timeout: 30000 }, async () => {
    let failStage = null
    const bridge = createDiskBackedNativeBridge({
      beforeControlWrite: label => failStage === 'write' && label.startsWith('confirmCleanup:'),
      beforeControlFsync: label => failStage === 'fsync' && label.startsWith('confirmCleanup:'),
      afterControlReadback: label => failStage === 'readback' && label.startsWith('confirmCleanup:'),
    })
    const { auth, access, worldId, conversationId } = await seedWorldOnDisk()
    let expectedTargetKeys = []

    // Inject Native control write/fsync/readback faults sequentially on confirmCleanup
    for (const mode of ['write', 'fsync', 'readback']) {
      if (mode === 'write') {
        failStage = 'write'
        await expect(buildCoord(auth, access, bridge).rotate({
          currentPassword: OLD_PWD,
          newPassword: NEW_PWD,
        })).rejects.toThrow()
        expectedTargetKeys = [...(await readCurrentMaterial(bridge)).chat.targetArchiveKeys].sort()
      } else {
        failStage = mode
        const b = await simulateProcessColdStart(bridge)
        await expect(buildCoord(b.auth, b.access, bridge).recover(NEW_PWD)).rejects.toThrow()
      }

      const midProbe = await bridge.probeState()
      expect(midProbe.state).toBe('FINALIZED')
      expect(midProbe.cleanupStatus).toBe('PENDING')
      expect(midProbe.blocked).toBe(true)
    }

    // Clear fault, delete stale JS record too -> cold-start idempotently confirms cleanup despite already-retired files
    failStage = null
    const prefs = await readPrefsDisk()
    delete prefs[STORAGE_KEYS.masterPasswordRotationTx]
    await writePrefsDiskAtomic(prefs, 'clear-after-confirm-fail')

    const bootFinal = await simulateProcessColdStart(bridge)
    const rec = await buildCoord(bootFinal.auth, bootFinal.access, bridge).recover(NEW_PWD)
    expect(rec.recovered).toBe(true)
    expect((await probeMasterPasswordRotation({ nativeBridge: bridge })).status).toBe('CLEAN')
    expect(writerAdmission.getState()).toBe('OPEN')

    await verifyIntactWorld({
      password: NEW_PWD,
      expectedArchiveKeys: expectedTargetKeys,
      worldId,
      conversationId,
      nativeBridge: bridge,
    })
  })

  it('FR-13 & FR-14: 部分清理删掉半数旧归档后写/删盘故障 -> 修复后 Target & Previous 双向幂等恢复且多次冷启动均识别 CLEAN', { timeout: 30000 }, async () => {
    // 1) Target direction: delete 2 of 4 old archive pages, fail on 3rd delete -> cold-start & retry completes cleanly
    const bridgeTarget = createDiskBackedNativeBridge()
    const seeded1 = await seedWorldOnDisk()

    env.failDeleteAfterCount = 3
    await expect(buildCoord(seeded1.auth, seeded1.access, bridgeTarget).rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
    })).rejects.toThrow()

    const targetKeys = [...(await readCurrentMaterial(bridgeTarget)).chat.targetArchiveKeys].sort()
    env.failDeleteAfterCount = 0
    expect((await listArchiveKeysOnDisk()).length).toBeGreaterThanOrEqual(5)

    const boot1 = await simulateProcessColdStart(bridgeTarget)
    const rec1 = await buildCoord(boot1.auth, boot1.access, bridgeTarget).recover(NEW_PWD)
    expect(rec1.recovered).toBe(true)
    expect(await listArchiveKeysOnDisk()).toEqual(targetKeys)

    // Repeat cold starts (FR-14): 3 consecutive fresh boots all report CLEAN and open writerAdmission
    for (let i = 0; i < 3; i += 1) {
      const b = await simulateProcessColdStart(bridgeTarget)
      const p = await probeMasterPasswordRotation({ nativeBridge: bridgeTarget })
      expect(p.status).toBe('CLEAN')
      expect(p.blocked).toBe(false)
      expect(writerAdmission.getState()).toBe('OPEN')
      expect(await b.auth.unlockWithPassword(OLD_PWD, { unlockApp: false, nativeBridge: bridgeTarget })).toBe(false)
      expect(await b.auth.unlockWithPassword(NEW_PWD, { nativeBridge: bridgeTarget })).toBe(true)
    }

    // 2) Previous direction: fail file fsync when staging target, AND fail archive delete on abort cleanup ->
    // drop JS slot -> Previous Native-only recovery finishes cleanup & restores CLEAN on OLD_PWD!
    const prevTestRoot = env.rootDir
    env.rootDir = await fs.mkdtemp(path.join(os.tmpdir(), 'kanata-m6-fr01-prev-'))
    if (prevTestRoot) {
      await fs.rm(prevTestRoot, { recursive: true, force: true })
    }
    env.filesDir = path.join(env.rootDir, 'cap-data')
    env.prefsPath = path.join(env.rootDir, 'preferences.json')
    env.nativeStatePath = path.join(env.rootDir, 'native-control-state.json')
    await fs.mkdir(resolveDiskPath(KANATA_ARCHIVE_DIRECTORY), { recursive: true })
    const bridgePrev = createDiskBackedNativeBridge()
    await simulateProcessColdStart(bridgePrev)
    const seeded2 = await seedWorldOnDisk()
    const origKeys = seeded2.kanata.snapshot.messageArchives.map(p => p.key).sort()

    // Inject real fsync failure when writing KANATA_ROTATION_TARGET_PATH header AND disk delete failure during abort cleanup
    env.deleteCallCount = 0
    env.failFileFsync = relPath => relPath === KANATA_ROTATION_TARGET_PATH
    env.failDeleteAfterCount = 2
    await expect(buildCoord(seeded2.auth, seeded2.access, bridgePrev).rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
    })).rejects.toThrow()
    env.failFileFsync = null
    env.failDeleteAfterCount = 0

    // Drop JS slot -> Previous Native-only recovery deletes partial staged target pages & restores CLEAN on OLD_PWD
    const prefs2 = await readPrefsDisk()
    delete prefs2[STORAGE_KEYS.masterPasswordRotationTx]
    await writePrefsDiskAtomic(prefs2, 'drop-prev-slot')

    const bPrev = await simulateProcessColdStart(bridgePrev)
    expect((await probeMasterPasswordRotation({ nativeBridge: bridgePrev })).action).toBe('RECOVER_PREVIOUS_NATIVE_ONLY')
    const recPrev = await buildCoord(bPrev.auth, bPrev.access, bridgePrev).recover(OLD_PWD)
    expect(recPrev.recovered).toBe(true)
    expect(recPrev.direction).toBe('previous')
    expect(await listArchiveKeysOnDisk()).toEqual(origKeys)

    // Repeat cold-start CLEAN verification
    for (let i = 0; i < 2; i += 1) {
      const cold = await simulateProcessColdStart(bridgePrev)
      expect((await probeMasterPasswordRotation({ nativeBridge: bridgePrev })).status).toBe('CLEAN')
      expect(await cold.auth.unlockWithPassword(OLD_PWD, { nativeBridge: bridgePrev })).toBe(true)
    }
  })

  it('FR-15 (Finding 1 & Finding 3/4): STATE_GATE 崩溃（含保留/丢失 JS 记录）恢复零 epoch 漂移，且缺参或无 chat preGate 绑定 Fail-Closed', { timeout: 30000 }, async () => {
    const bridge = createDiskBackedNativeBridge()
    const { auth, access, worldId, conversationId } = await seedWorldOnDisk()
    const origArchiveKeys = (await listArchiveKeysOnDisk()).sort()

    // Check Finding 3: GATE with chat participant MUST fail closed when chatPreGatePayloadJson is missing
    const initProbe = await bridge.probeState()
    await expect(bridge.beginRotationGateAndDrain({
      txnId: 'bad-gate-no-chat',
      ownerId: 'bad-owner',
      epoch: initProbe.epoch + 1,
      expectedSeq: initProbe.sequence,
      expectedDigest: initProbe.recordDigest,
      participants: ['auth', 'passwords', 'chat', 'kanata-sqlite'],
    })).rejects.toMatchObject({ code: 'ROTATION_CHAT_BINDING_REQUIRED' })

    // Snapshot in STATE_GATE (`afterGate`), verify in-session abort converges cleanly, then restore GATE snapshot for cold-start recovery
    let gateSnap = null
    await expect(buildCoord(auth, access, bridge).rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: {
        afterGate: async () => {
          gateSnap = await captureDiskTreeSnapshot()
          throw new Error('SIMULATE_SIGKILL_AT_GATE')
        },
      },
    })).rejects.toThrow('SIMULATE_SIGKILL_AT_GATE')
    expect((await probeMasterPasswordRotation({ nativeBridge: bridge })).status).toBe('CLEAN')
    expect(writerAdmission.getState()).toBe('OPEN')

    await restoreDiskTreeSnapshot(gateSnap)
    const gateProbe = await bridge.probeState()
    expect(gateProbe.state).toBe('GATE')

    // Check Finding 4: readRotationRecoveryMaterial MUST reject empty/missing txnId, ownerId, epoch
    await expect(bridge.readRotationRecoveryMaterial({})).rejects.toMatchObject({ code: 'ROTATION_RECOVERY_TXN_MISMATCH' })
    await expect(bridge.readRotationRecoveryMaterial({ txnId: gateProbe.txnId, ownerId: '', epoch: gateProbe.epoch }))
      .rejects.toMatchObject({ code: 'ROTATION_RECOVERY_OWNER_MISMATCH' })
    await expect(bridge.readRotationRecoveryMaterial({ txnId: gateProbe.txnId, ownerId: gateProbe.ownerId, epoch: 0 }))
      .rejects.toMatchObject({ code: 'ROTATION_RECOVERY_EPOCH_MISMATCH' })

    // Cold-start with JS GATE record preserved: must NOT drift epoch or hit CROSS_LAYER_EPOCH_MISMATCH
    const boot1 = await simulateProcessColdStart(bridge)
    const preRec1 = await probeMasterPasswordRotation({ nativeBridge: bridge })
    expect(preRec1.status).toBe('PENDING_RECOVERY')
    expect(preRec1.action).toBe('RECOVER_PREVIOUS')
    const rec1 = await buildCoord(boot1.auth, boot1.access, bridge).recover(OLD_PWD)
    expect(rec1.recovered).toBe(true)
    expect(rec1.direction).toBe('previous')
    expect((await bridge.probeState()).epoch).toBe(gateProbe.epoch)
    expect((await probeMasterPasswordRotation({ nativeBridge: bridge })).status).toBe('CLEAN')
    expect(writerAdmission.getState()).toBe('OPEN')

    await verifyIntactWorld({
      password: OLD_PWD,
      expectedArchiveKeys: origArchiveKeys,
      worldId,
      conversationId,
      nativeBridge: bridge,
    })

    // Also test STATE_GATE crash WITH JS control record lost (RECOVER_PREVIOUS_NATIVE_ONLY)
    let gateSnap2 = null
    await expect(buildCoord(boot1.auth, boot1.access, bridge).rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: {
        afterGate: async () => {
          gateSnap2 = await captureDiskTreeSnapshot()
          throw new Error('SIMULATE_SIGKILL_AT_GATE_2')
        },
      },
    })).rejects.toThrow('SIMULATE_SIGKILL_AT_GATE_2')

    await restoreDiskTreeSnapshot(gateSnap2)
    const prefs2 = await readPrefsDisk()
    delete prefs2[STORAGE_KEYS.masterPasswordRotationTx]
    await writePrefsDiskAtomic(prefs2, 'drop-js-gate-record')

    const boot2 = await simulateProcessColdStart(bridge)
    const probed2 = await probeMasterPasswordRotation({ nativeBridge: bridge })
    expect(probed2.action).toBe('RECOVER_PREVIOUS_NATIVE_ONLY')
    const rec2 = await buildCoord(boot2.auth, boot2.access, bridge).recover(OLD_PWD)
    expect(rec2.recovered).toBe(true)
    expect(rec2.direction).toBe('previous')
    expect(writerAdmission.getState()).toBe('OPEN')
    await verifyIntactWorld({
      password: OLD_PWD,
      expectedArchiveKeys: origArchiveKeys,
      worldId,
      conversationId,
      nativeBridge: bridge,
    })
  })

  it('FR-16 (Finding 2): JS 保留无 cleanupPending 的 FINALIZED 记录时错密 recover 必须 AUTH_FAILED 且零破坏删除目标槽位', { timeout: 30000 }, async () => {
    const bridge = createDiskBackedNativeBridge()
    const { auth, access, worldId, conversationId } = await seedWorldOnDisk()

    // Pause right after JS persists FINALIZED (without cleanupPending: true) before cleanup begins
    await expect(buildCoord(auth, access, bridge).rotate({
      currentPassword: OLD_PWD,
      newPassword: NEW_PWD,
      faultInjector: {
        beforeCleanup: async () => {
          throw new Error('SIMULATE_CRASH_BEFORE_CLEANUP')
        },
      },
    })).rejects.toThrow('SIMULATE_CRASH_BEFORE_CLEANUP')

    const jsBefore = JSON.parse((await readPrefsDisk())[STORAGE_KEYS.masterPasswordRotationTx])
    expect(jsBefore.state).toBe(ROTATION_TX_STATE.FINALIZED)
    expect(Boolean(jsBefore.cleanupPending)).toBe(false)
    const prefsBefore = await readPrefsDisk()
    expect(Boolean(prefsBefore[STORAGE_KEYS.masterPasswordVerifierTarget])).toBe(true)
    expect(Boolean(prefsBefore[STORAGE_KEYS.passwordVaultTarget])).toBe(true)
    const filesBefore = await listArchiveKeysOnDisk()
    const targetKeys = [...(await readCurrentMaterial(bridge)).chat.targetArchiveKeys].sort()

    // Cold-start with WRONG password MUST fail closed (AUTH_FAILED) and keep every target slot untouched!
    const boot1 = await simulateProcessColdStart(bridge)
    await expect(buildCoord(boot1.auth, boot1.access, bridge).recover('WRONG-PASSWORD-FR16'))
      .rejects.toMatchObject({ code: 'AUTH_FAILED' })

    const prefsAfterWrong = await readPrefsDisk()
    expect(prefsAfterWrong[STORAGE_KEYS.masterPasswordVerifierTarget]).toBe(prefsBefore[STORAGE_KEYS.masterPasswordVerifierTarget])
    expect(prefsAfterWrong[STORAGE_KEYS.passwordVaultTarget]).toBe(prefsBefore[STORAGE_KEYS.passwordVaultTarget])
    expect(await listArchiveKeysOnDisk()).toEqual(filesBefore)
    expect(writerAdmission.getState()).toBe('CLOSED')
    expect((await bridge.probeState()).cleanupStatus).toBe('PENDING')

    // Valid NEW_PWD converges cleanup and opens writers cleanly
    const rec = await buildCoord(boot1.auth, boot1.access, bridge).recover(NEW_PWD)
    expect(rec.recovered).toBe(true)
    expect(rec.direction).toBe('target')
    expect(writerAdmission.getState()).toBe('OPEN')
    await verifyIntactWorld({
      password: NEW_PWD,
      expectedArchiveKeys: targetKeys,
      worldId,
      conversationId,
      nativeBridge: bridge,
    })
  })
})
