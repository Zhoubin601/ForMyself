import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { ref } from 'vue'
import { Capacitor } from '@capacitor/core'

const mockPrefs = vi.hoisted(() => ({
  get: vi.fn(async () => ({ value: null })),
  set: vi.fn(async () => {}),
  remove: vi.fn(async () => {}),
}))

vi.mock('@capacitor/preferences', () => ({
  Preferences: mockPrefs,
}))

import {
  WRITER_ADMISSION_STATE,
  createWriterAdmissionCoordinator,
  writerAdmission,
} from '../src/platform/storage/writerAdmission.js'
import { createPreferenceStorage } from '../src/platform/storage/preferences.js'
import { createStorePersistence } from '../src/platform/storage/storePersistence.js'
import { createSecureCredentials, secureCredentials } from '../src/platform/security/secureCredentials.js'
import { restoreState } from '../src/platform/storage/restoreState.js'
import { STORAGE_KEYS } from '../src/platform/storage/keys.js'
import { useSettingsStore } from '../src/stores/settings.js'
import { useAuthStore } from '../src/stores/auth.js'
import { usePasswordVaultStore } from '../src/stores/passwordVault.js'
import { createKanataRepository } from '../src/features/chat/storage/kanataRepository.js'
import { createEmptyKanataData } from '../src/features/chat/domain/kanataCore.js'
import { createTodoRepository } from '../src/features/todo/todoRepository.js'
import { createRestoreCoordinator } from '../src/application/restoreCoordinator.js'
import { sealRestoreRecord } from '../src/platform/storage/restoreJournal.js'
import { createSyntheticPortableRestoreCoordinator } from '../src/application/kanataSyntheticRestoreWiring.js'
import {
  KANATA_SQLITE_APPLICATION_ID,
  KANATA_SQLITE_GENERATION_KIND,
  KANATA_SQLITE_SCHEMA_005_FINGERPRINT,
  KANATA_SQLITE_SCHEMA_VERSION,
  KANATA_SQLITE_VERIFIER_COUNT,
} from '../src/application/kanataPortableRestoreCoordinator.js'

function createDeferred() {
  let resolve
  let reject
  const promise = new Promise((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

const HEX_A = 'a'.repeat(64)
const HEX_B = 'b'.repeat(64)
const HEX_C = 'c'.repeat(64)
const HEX_D = 'd'.repeat(64)
const HEX_E = 'e'.repeat(64)

function createMockNativeBridge({
  initialState = 'FINALIZED',
  initialActiveGen = 'gen-prev',
  onBeginGate = null,
  onProbeState = null,
  failVerifyAndApply = false,
  mismatchRouteOnFinalized = false,
} = {}) {
  const calls = []
  let txState = initialState
  let seq = 1
  let epoch = 1
  let txnId = 'txn-init'
  let ownerId = 'init'
  let decisionDirection = ''
  let recordDigest = HEX_A
  let preparedDigest = ''
  let activeGenerationId = initialActiveGen
  let targetGen = null
  const prevGen = {
    generationId: initialActiveGen,
    absent: false,
    relativeDir: `generations/${initialActiveGen}`,
    dbSha256Hex: HEX_A,
    envelopeSha256Hex: HEX_B,
    schemaFingerprint: KANATA_SQLITE_SCHEMA_005_FINGERPRINT,
    datasetIdentity: 'prev-dataset',
    totalBusinessRows: 10,
    tableCount: 50,
  }

  return {
    calls,
    setState(next) {
      if (next.state !== undefined) txState = next.state
      if (next.activeGenerationId !== undefined) activeGenerationId = next.activeGenerationId
      if (next.seq !== undefined) seq = next.seq
      if (next.recordDigest !== undefined) recordDigest = next.recordDigest
    },
    getState: () => ({ txState, seq, activeGenerationId, recordDigest }),
    async probeState() {
      calls.push('probeState')
      if (onProbeState) {
        const custom = await onProbeState({ txState, seq, activeGenerationId, recordDigest })
        if (custom !== undefined) return custom
      }
      return {
        initialized: true,
        blocked: txState !== 'FINALIZED',
        recoveryAction: txState === 'FINALIZED' ? 'READY' : `RECOVER_${txState}`,
        state: txState,
        decisionDirection,
        txnId,
        ownerId,
        epoch,
        sequence: seq,
        recordDigest,
        preparedDigest,
        activeGenerationId: mismatchRouteOnFinalized && txState === 'FINALIZED' ? 'gen-wrong-route' : activeGenerationId,
        legacyInventory: { clean: true, status: 'CLEAN' },
        headRecord: { previousGeneration: prevGen, targetGeneration: targetGen },
        unconfirmed: [],
      }
    },
    async stageBackup() {
      calls.push('stageBackup')
      targetGen = {
        generationId: 'gen-target-1',
        absent: false,
        relativeDir: 'generations/gen-target-1',
        dbSha256Hex: HEX_C,
        envelopeSha256Hex: HEX_D,
        schemaFingerprint: KANATA_SQLITE_SCHEMA_005_FINGERPRINT,
        datasetIdentity: 'target-dataset',
        totalBusinessRows: 25,
        tableCount: 50,
      }
      return {
        stagingHandle: 'stg-1',
        descriptor: {
          kind: KANATA_SQLITE_GENERATION_KIND,
          generationId: 'gen-target-1',
          taskId: 'task-1',
          absent: false,
          dbPath: 'generations/gen-target-1/kanata.db',
          dbSha256Hex: HEX_C,
          envelopePath: 'generations/gen-target-1/envelope.json',
          envelopeSha256Hex: HEX_D,
          stagingHandle: 'stg-1',
          schemaVersion: KANATA_SQLITE_SCHEMA_VERSION,
          applicationId: KANATA_SQLITE_APPLICATION_ID,
          schemaFingerprint: KANATA_SQLITE_SCHEMA_005_FINGERPRINT,
          datasetIdentity: 'target-dataset',
          totalBusinessRows: 25,
          tableCount: KANATA_SQLITE_VERIFIER_COUNT,
          transcriptHex: HEX_E,
          verified: true,
        },
        summary: { worldCount: 1, messageCount: 25 },
        metrics: { totalRestoreMs: 10 },
      }
    },
    async beginGateAndDrain(req) {
      calls.push('beginGateAndDrain')
      if (onBeginGate) {
        await onBeginGate(req)
      }
      seq += 1
      txState = 'GATE'
      txnId = req.txnId
      ownerId = req.ownerId
      epoch = req.epoch
      recordDigest = HEX_B
      return { txnId, ownerId, epoch, sequence: seq, recordDigest }
    },
    async prepareTransaction() {
      calls.push('prepareTransaction')
      seq += 1
      txState = 'PREPARED'
      recordDigest = HEX_C
      preparedDigest = HEX_D
      return { sequence: seq, recordDigest, preparedDigest }
    },
    async authenticateAndIssueCapability({ operation }) {
      calls.push(`authCap:${operation}`)
      return { tokenId: 'cap-1', operation, macHex: HEX_E }
    },
    async commitDecision() {
      calls.push('commitDecision')
      seq += 1
      txState = 'DECISION'
      decisionDirection = 'target'
      activeGenerationId = 'gen-target-1'
      recordDigest = HEX_D
      return { sequence: seq, recordDigest, activeGenerationId }
    },
    async verifyAndApplyGeneration() {
      calls.push('verifyAndApplyGeneration')
      if (failVerifyAndApply) {
        throw Object.assign(new Error('POST_DECISION_APPLY_FAIL'), { code: 'IO_FAILED' })
      }
      return { activeGenerationId: 'gen-target-1', integrityOk: true }
    },
    async finalizeTransaction() {
      calls.push('finalizeTransaction')
      seq += 1
      txState = 'FINALIZED'
      recordDigest = HEX_E
      return { sequence: seq, recordDigest, activeGenerationId, finalized: true, cleanupError: '' }
    },
    async cancelOrDestroyStaging() {
      calls.push('cancelOrDestroyStaging')
      return { cancelled: true, removed: true }
    },
    async recoverAuthoritative() {
      calls.push('recoverAuthoritative')
      seq += 1
      txState = 'FINALIZED'
      decisionDirection = 'previous'
      activeGenerationId = initialActiveGen
      recordDigest = HEX_E
      return { recovered: true, blocked: false, activeGenerationId, convergedDirection: 'previous' }
    },
  }
}

describe('Kanata M6-03 R03-02 JS Durable Writer Admission Barrier (JS-01 ~ JS-18)', () => {
  beforeEach(async () => {
    setActivePinia(createPinia())
    mockPrefs.get.mockReset().mockResolvedValue({ value: null })
    mockPrefs.set.mockReset().mockResolvedValue(undefined)
    mockPrefs.remove.mockReset().mockResolvedValue(undefined)
    restoreState.blocked = false
    restoreState.busy = false
    restoreState.message = ''
    restoreState.syncError = ''
    if (!writerAdmission.isOpen()) {
      await writerAdmission.reopenAfterVerifiedReady(() => ({ allowed: true }))
    }
  })

  afterEach(async () => {
    vi.restoreAllMocks()
    vi.useRealTimers()
    restoreState.blocked = false
    restoreState.busy = false
    restoreState.message = ''
    restoreState.syncError = ''
    if (!writerAdmission.isOpen()) {
      await writerAdmission.reopenAfterVerifiedReady(() => ({ allowed: true }))
    }
  })

  it('JS-01: ordinary write succeeds under OPEN and releases lease cleanly', async () => {
    const admission = createWriterAdmissionCoordinator()
    const backing = new Map()
    const storage = createPreferenceStorage({
      get: async ({ key }) => ({ value: backing.has(key) ? backing.get(key) : null }),
      set: async ({ key, value }) => {
        expect(admission.getActiveLeaseCount()).toBe(1)
        backing.set(key, value)
      },
      remove: async ({ key }) => { backing.delete(key) },
    }, { admission })

    expect(admission.getState()).toBe(WRITER_ADMISSION_STATE.OPEN)
    await storage.set({ key: 'k1', value: 'v1' })
    expect(backing.get('k1')).toBe('v1')
    expect(admission.getActiveLeaseCount()).toBe(0)
  })

  it('JS-02: new ordinary writes and forged recovering flags are rejected once CLOSING starts', async () => {
    const admission = createWriterAdmissionCoordinator()
    const writeGate = createDeferred()
    const storage = createPreferenceStorage({
      get: async () => ({ value: null }),
      set: async () => writeGate.promise,
      remove: async () => {},
    }, { admission })

    const inFlight = storage.set({ key: 'k-accepted', value: '1' })
    const closing = admission.closeAndDrain({ reason: 'test-js02' })
    expect(admission.getState()).toBe(WRITER_ADMISSION_STATE.CLOSING)

    // New ordinary write rejected immediately
    await expect(storage.set({ key: 'k-new', value: '2' })).rejects.toMatchObject({ code: 'WRITER_ADMISSION_CLOSED' })
    // Forged recovering flag or fake token MUST be rejected
    await expect(storage.set({ key: 'k-forge', value: '3' }, { recovering: true })).rejects.toMatchObject({ code: 'WRITER_ADMISSION_CLOSED' })
    await expect(storage.set({ key: 'k-forge2', value: '4' }, { __drainEpoch: admission.getBarrierEpoch() })).rejects.toMatchObject({ code: 'WRITER_ADMISSION_CLOSED' })

    writeGate.resolve()
    await inFlight
    const res = await closing
    expect(res.state).toBe(WRITER_ADMISSION_STATE.CLOSED)
    expect(admission.getActiveLeaseCount()).toBe(0)
  })

  it('JS-03: closeAndDrain waits deterministically for already-accepted async write to finish', async () => {
    const admission = createWriterAdmissionCoordinator()
    const deferred = createDeferred()
    let drained = false

    const inFlight = admission.withWriteLease({ scope: 'async', label: 'op1' }, async () => {
      await deferred.promise
      return 'committed'
    })
    const closePromise = admission.closeAndDrain().then(res => {
      drained = true
      return res
    })

    await Promise.resolve()
    await Promise.resolve()
    expect(drained).toBe(false)
    expect(admission.getState()).toBe(WRITER_ADMISSION_STATE.CLOSING)
    expect(admission.getActiveLeaseCount()).toBe(1)

    deferred.resolve()
    expect(await inFlight).toBe('committed')
    const closed = await closePromise
    expect(drained).toBe(true)
    expect(closed.state).toBe(WRITER_ADMISSION_STATE.CLOSED)
    expect(admission.getActiveLeaseCount()).toBe(0)
  })

  it('JS-04: Settings debounce pending preference settles during drain even when restoreState.blocked is true', async () => {
    vi.useFakeTimers()
    const writes = []
    const backing = new Map()
    mockPrefs.get.mockImplementation(async ({ key }) => ({
      value: backing.has(key) ? backing.get(key) : null,
    }))
    mockPrefs.set.mockImplementation(async ({ key, value }) => {
      writes.push({ key, value })
      backing.set(key, value)
    })

    const settings = useSettingsStore()
    settings.isDataLoaded = true
    await settings.updateThemeSettings({ preset: 'warm' })

    // Debounce timer has NOT fired yet
    expect(writes.length).toBe(0)

    // RestoreCoordinator sets blocked=true BEFORE prepare/drain
    restoreState.blocked = true
    // Ordinary public flush MUST remain blocked (no-op)
    await settings.flushPendingSettingsWrites()
    expect(writes.length).toBe(0)

    // Internal closeAndDrain uses private unforgeable drainToken -> settles pending debounced write!
    const res = await writerAdmission.closeAndDrain({ reason: 'js04-settings-debounce' })
    expect(res.state).toBe(WRITER_ADMISSION_STATE.CLOSED)
    expect(writes.some(w => w.key === STORAGE_KEYS.themeSettings)).toBe(true)
  })

  it('JS-05: StorePersistence pending chain is fully drained before CLOSED', async () => {
    const admission = createWriterAdmissionCoordinator()
    const loaded = ref(true)
    const firstDeferred = createDeferred()
    const written = []
    let callIdx = 0
    const driver = {
      get: async () => ({ value: null }),
      set: async ({ key, value }) => {
        callIdx += 1
        if (callIdx === 1) await firstDeferred.promise
        written.push({ key, value })
      },
    }
    const persistence = createStorePersistence(loaded, driver, { admission, id: 'test:js05' })
    const p1 = persistence.write({ key: 'k1', value: 'v1' })
    const p2 = persistence.write({ key: 'k2', value: 'v2' })

    let closed = false
    const drainPromise = admission.closeAndDrain().then(r => {
      closed = true
      return r
    })
    await Promise.resolve()
    expect(closed).toBe(false)
    expect(admission.getState()).toBe(WRITER_ADMISSION_STATE.CLOSING)

    firstDeferred.resolve()
    await Promise.all([p1, p2, drainPromise])
    expect(closed).toBe(true)
    expect(written).toEqual([
      { key: 'k1', value: 'v1' },
      { key: 'k2', value: 'v2' },
    ])
    expect(persistence.expose.saveStatus.value).toBe('saved')
    expect(admission.getActiveLeaseCount()).toBe(0)
    persistence.dispose()
  })

  it('JS-06: API Key write and readback verification stay fully protected by both JS and Native leases', async () => {
    const admission = createWriterAdmissionCoordinator()
    const setDeferred = createDeferred()
    const readbackDeferred = createDeferred()
    const events = []
    let nativeLeaseActive = false

    const creds = createSecureCredentials({
      isNative: () => true,
      admission,
      nativeWriter: {
        acquireCredentialWriteLease: async ({ scope }) => {
          events.push(`native-acquire:${scope}`)
          nativeLeaseActive = true
          return { leaseId: 'nl-1', scope, ownerId: 'ui', activeGenerationId: 'gen-1', epoch: 1 }
        },
        releaseCredentialWriteLease: async ({ leaseId }) => {
          events.push(`native-release:${leaseId}`)
          nativeLeaseActive = false
          return { released: true }
        },
      },
      biometric: {
        setCredentials: async () => {
          events.push('setCredentials:start')
          expect(nativeLeaseActive).toBe(true)
          expect(admission.getActiveLeaseCount()).toBe(1)
          await setDeferred.promise
          events.push('setCredentials:end')
        },
        getCredentials: async () => {
          events.push('getCredentials:start')
          // Native lease AND JS lease MUST STILL BE HELD during readback!
          expect(nativeLeaseActive).toBe(true)
          expect(admission.getActiveLeaseCount()).toBe(1)
          await readbackDeferred.promise
          events.push('getCredentials:end')
          return { username: 'formyself', password: 'sk-synthetic-test-key' }
        },
      },
    })

    const savePromise = creds.storeApiKey('sk-synthetic-test-key')
    await Promise.resolve()
    const drainPromise = admission.closeAndDrain()
    expect(admission.getState()).toBe(WRITER_ADMISSION_STATE.CLOSING)

    setDeferred.resolve()
    await Promise.resolve()
    await Promise.resolve()
    // Still inside readback -> drain MUST NOT have completed yet!
    expect(nativeLeaseActive).toBe(true)
    expect(admission.getActiveLeaseCount()).toBe(1)

    readbackDeferred.resolve()
    await savePromise
    await drainPromise
    expect(nativeLeaseActive).toBe(false)
    expect(admission.getActiveLeaseCount()).toBe(0)
    expect(events).toEqual([
      'native-acquire:api_key',
      'setCredentials:start',
      'setCredentials:end',
      'getCredentials:start',
      'getCredentials:end',
      'native-release:nl-1',
    ])
  })

  it('JS-07: Master Password write is protected across setCredentials and releases lease on completion', async () => {
    const admission = createWriterAdmissionCoordinator()
    const events = []
    const creds = createSecureCredentials({
      isNative: () => true,
      admission,
      nativeWriter: {
        acquireCredentialWriteLease: async ({ scope }) => {
          events.push(`acquire:${scope}`)
          return { leaseId: 'nl-mp-1', scope }
        },
        releaseCredentialWriteLease: async ({ leaseId }) => {
          events.push(`release:${leaseId}`)
          return { released: true }
        },
      },
      biometric: {
        setCredentials: async () => {
          events.push('setMaster')
          expect(admission.getActiveLeaseCount()).toBe(1)
        },
      },
    })

    await creds.storeMasterPassword('Synthetic-Master-123!')
    expect(admission.getActiveLeaseCount()).toBe(0)
    expect(events).toEqual(['acquire:master_password', 'setMaster', 'release:nl-mp-1'])

    // Once CLOSED, storeMasterPassword is rejected before touching biometric!
    await admission.closeAndDrain()
    await expect(creds.storeMasterPassword('Synthetic-Master-456!')).rejects.toMatchObject({ code: 'WRITER_ADMISSION_CLOSED' })
  })

  it('JS-08: Auth Verifier rollback compensation does not bypass CLOSED barrier', async () => {
    const auth = useAuthStore()
    // 1) When writerAdmission is CLOSED, setMasterPassword/saveVerifier is blocked before any write or rollback!
    writerAdmission.markClosed('gate_active')

    await expect(auth.setMasterPassword('Synthetic-Pwd-1!')).rejects.toMatchObject({ code: 'WRITER_ADMISSION_CLOSED' })
    expect(mockPrefs.set).not.toHaveBeenCalled()
    expect(mockPrefs.remove).not.toHaveBeenCalled()

    // 2) If admission closes mid-saveVerifier right before readback fails, compensation ALSO cannot bypass CLOSED!
    await writerAdmission.reopenAfterVerifiedReady(() => ({ allowed: true }))

    const backing = new Map()
    const writeStarted = createDeferred()
    const writeDeferred = createDeferred()
    mockPrefs.get.mockImplementation(async () => ({ value: 'null' })) // force readback mismatch
    mockPrefs.set.mockImplementation(async opts => {
      writeStarted.resolve()
      await writeDeferred.promise
      backing.set(opts.key, opts.value)
    })
    mockPrefs.remove.mockImplementation(async opts => {
      backing.delete(opts.key)
    })

    const op = auth.setMasterPassword('Synthetic-Pwd-2!')
    await writeStarted.promise
    // Force admission CLOSED while write is in flight -> rollback compensation must fail (rollbackFailed=true)
    writerAdmission.markClosed('forced_gate')
    writeDeferred.resolve()
    await expect(op).rejects.toMatchObject({ rollbackFailed: true })
    expect(backing.size).toBe(1) // compensation remove was blocked by CLOSED!
  })

  it('JS-09: Native write failure releases both JS and Native leases', async () => {
    const admission = createWriterAdmissionCoordinator()
    let releasedId = null
    const creds = createSecureCredentials({
      isNative: () => true,
      admission,
      nativeWriter: {
        acquireCredentialWriteLease: async () => ({ leaseId: 'nl-fail-1' }),
        releaseCredentialWriteLease: async ({ leaseId }) => {
          releasedId = leaseId
          return { released: true }
        },
      },
      biometric: {
        setCredentials: async () => { throw new Error('NATIVE_DISK_FULL') },
      },
    })

    await expect(creds.storeApiKey('sk-fail')).rejects.toThrow('NATIVE_DISK_FULL')
    expect(releasedId).toBe('nl-fail-1')
    expect(admission.getActiveLeaseCount()).toBe(0)
  })

  it('JS-10: API Key readback failure rejects and releases both JS and Native leases', async () => {
    const admission = createWriterAdmissionCoordinator()
    let releasedId = null
    const creds = createSecureCredentials({
      isNative: () => true,
      admission,
      nativeWriter: {
        acquireCredentialWriteLease: async () => ({ leaseId: 'nl-rb-1' }),
        releaseCredentialWriteLease: async ({ leaseId }) => {
          releasedId = leaseId
          return { released: true }
        },
      },
      biometric: {
        setCredentials: async () => {},
        getCredentials: async () => ({ username: 'formyself', password: 'stale-wrong-value' }),
      },
    })

    await expect(creds.storeApiKey('sk-expected')).rejects.toThrow('API_KEY_WRITE_VERIFICATION_FAILED')
    expect(releasedId).toBe('nl-rb-1')
    expect(admission.getActiveLeaseCount()).toBe(0)
  })

  it('JS-11: Flush failure aborts before establishing Native GATE and keeps admission CLOSED', async () => {
    const admission = createWriterAdmissionCoordinator()
    const bridge = createMockNativeBridge()
    const state = { blocked: false, busy: false, message: '', syncError: '' }
    const coord = createSyntheticPortableRestoreCoordinator({
      state,
      getOwnerIdentity: () => ({ ownerId: 'ui', sessionRevision: 1, epoch: 1 }),
      writerAdmission: admission,
      drainApplicationStores: async () => {
        throw Object.assign(new Error('STORE_FLUSH_IO_ERROR'), { code: 'IO_FAILED' })
      },
      capacitor: { getPlatform: () => 'android', isPluginAvailable: n => n === 'KanataM6RestoreBridge' },
      bridge,
    })

    const staged = await coord.stageAndVerify({
      source: { uri: 'content://saf/1' },
      backupPassword: 'bpw',
      localMasterPassword: 'mpw',
    })

    await expect(coord.commitStagedRestore(staged.descriptor, 'mpw')).rejects.toThrow('STORE_FLUSH_IO_ERROR')
    // Native GATE MUST NOT have been called!
    expect(bridge.calls).not.toContain('beginGateAndDrain')
    expect(admission.getState()).toBe(WRITER_ADMISSION_STATE.CLOSED)
  })

  it('JS-12: After GATE is persisted, all new ordinary JS writes are continuously rejected', async () => {
    const admission = createWriterAdmissionCoordinator()
    let gateObservedClosed = false
    const bridge = createMockNativeBridge({
      onBeginGate: async () => {
        expect(admission.getState()).toBe(WRITER_ADMISSION_STATE.CLOSED)
        gateObservedClosed = true
        // Attempt an ordinary write right as GATE is persisting -> MUST reject!
        const storage = createPreferenceStorage({
          get: async () => ({ value: null }),
          set: async () => { throw new Error('SHOULD_NOT_WRITE') },
        }, { admission })
        await expect(storage.set({ key: 'during_gate', value: 'bad' }))
          .rejects.toMatchObject({ code: 'WRITER_ADMISSION_CLOSED' })
      },
    })
    const state = { blocked: false, busy: false, message: '', syncError: '' }
    const coord = createSyntheticPortableRestoreCoordinator({
      state,
      getOwnerIdentity: () => ({ ownerId: 'ui', sessionRevision: 1, epoch: 1 }),
      writerAdmission: admission,
      capacitor: { getPlatform: () => 'android', isPluginAvailable: n => n === 'KanataM6RestoreBridge' },
      bridge,
    })

    const staged = await coord.stageAndVerify({
      source: { uri: 'content://saf/1' },
      backupPassword: 'bpw',
      localMasterPassword: 'mpw',
    })
    const res = await coord.commitStagedRestore(staged.descriptor, 'mpw')
    expect(gateObservedClosed).toBe(true)
    expect(res.committed).toBe(true)
    expect(admission.getState()).toBe(WRITER_ADMISSION_STATE.OPEN)
  })

  it('JS-13: Pre-GATE failure reopens ONLY after authoritative Native readback confirms unchanged READY', async () => {
    // Case A: Pure pre-GATE CAS rejection with unchanged READY on disk -> reopens!
    const admissionA = createWriterAdmissionCoordinator()
    const bridgeA = createMockNativeBridge({
      onBeginGate: async () => {
        throw Object.assign(new Error('CAS_SEQUENCE_MISMATCH'), { code: 'CAS_SEQUENCE_MISMATCH' })
      },
    })
    const stateA = { blocked: false, busy: false, message: '', syncError: '' }
    const coordA = createSyntheticPortableRestoreCoordinator({
      state: stateA,
      getOwnerIdentity: () => ({ ownerId: 'ui', sessionRevision: 1, epoch: 1 }),
      writerAdmission: admissionA,
      capacitor: { getPlatform: () => 'android', isPluginAvailable: n => n === 'KanataM6RestoreBridge' },
      bridge: bridgeA,
    })
    const stagedA = await coordA.stageAndVerify({
      source: { uri: 'content://saf/a' },
      backupPassword: 'bpw',
      localMasterPassword: 'mpw',
    })
    await expect(coordA.commitStagedRestore(stagedA.descriptor, 'mpw')).rejects.toThrow('CAS_SEQUENCE_MISMATCH')
    expect(admissionA.getState()).toBe(WRITER_ADMISSION_STATE.OPEN)

    // Case B: Ambiguous failure where GATE persisted on disk and authoritative state cannot verify READY -> MUST STAY CLOSED!
    const admissionB = createWriterAdmissionCoordinator()
    let gateFailed = false
    const bridgeB = createMockNativeBridge({
      onBeginGate: async () => {
        gateFailed = true
        bridgeB.setState({ state: 'GATE', seq: 2, recordDigest: HEX_B })
        throw Object.assign(new Error('IO_FAILED_AFTER_RENAME'), { code: 'IO_FAILED' })
      },
      onProbeState: async () => {
        if (gateFailed) {
          throw Object.assign(new Error('PROBE_IO_UNKNOWN'), { code: 'TX_CONTROL_BLOCKED' })
        }
        return undefined
      },
    })
    const stateB = { blocked: false, busy: false, message: '', syncError: '' }
    const coordB = createSyntheticPortableRestoreCoordinator({
      state: stateB,
      getOwnerIdentity: () => ({ ownerId: 'ui', sessionRevision: 1, epoch: 1 }),
      writerAdmission: admissionB,
      capacitor: { getPlatform: () => 'android', isPluginAvailable: n => n === 'KanataM6RestoreBridge' },
      bridge: bridgeB,
    })
    const stagedB = await coordB.stageAndVerify({
      source: { uri: 'content://saf/b' },
      backupPassword: 'bpw',
      localMasterPassword: 'mpw',
    })
    await expect(coordB.commitStagedRestore(stagedB.descriptor, 'mpw')).rejects.toThrow('IO_FAILED_AFTER_RENAME')
    expect(admissionB.getState()).toBe(WRITER_ADMISSION_STATE.CLOSED)
    expect(stateB.blocked).toBe(true)
  })

  it('JS-14: FINALIZED verifies authoritative activeGenerationId route before reopening', async () => {
    const admission = createWriterAdmissionCoordinator()
    const bridge = createMockNativeBridge({ mismatchRouteOnFinalized: true })
    const state = { blocked: false, busy: false, message: '', syncError: '' }
    const coord = createSyntheticPortableRestoreCoordinator({
      state,
      getOwnerIdentity: () => ({ ownerId: 'ui', sessionRevision: 1, epoch: 1 }),
      writerAdmission: admission,
      capacitor: { getPlatform: () => 'android', isPluginAvailable: n => n === 'KanataM6RestoreBridge' },
      bridge,
    })

    const staged = await coord.stageAndVerify({
      source: { uri: 'content://saf/1' },
      backupPassword: 'bpw',
      localMasterPassword: 'mpw',
    })
    await expect(coord.commitStagedRestore(staged.descriptor, 'mpw')).rejects.toThrow('FINALIZED_ROUTE_VERIFICATION_FAILED')
    expect(admission.getState()).toBe(WRITER_ADMISSION_STATE.CLOSED)
  })

  it('JS-15: Post-DECISION exception keeps JS Writer Admission strictly CLOSED', async () => {
    const admission = createWriterAdmissionCoordinator()
    const bridge = createMockNativeBridge({ failVerifyAndApply: true })
    const state = { blocked: false, busy: false, message: '', syncError: '' }
    const coord = createSyntheticPortableRestoreCoordinator({
      state,
      getOwnerIdentity: () => ({ ownerId: 'ui', sessionRevision: 1, epoch: 1 }),
      writerAdmission: admission,
      capacitor: { getPlatform: () => 'android', isPluginAvailable: n => n === 'KanataM6RestoreBridge' },
      bridge,
    })

    const staged = await coord.stageAndVerify({
      source: { uri: 'content://saf/1' },
      backupPassword: 'bpw',
      localMasterPassword: 'mpw',
    })
    await expect(coord.commitStagedRestore(staged.descriptor, 'mpw')).rejects.toMatchObject({
      postDecision: true,
    })
    expect(bridge.getState().txState).toBe('DECISION')
    expect(admission.getState()).toBe(WRITER_ADMISSION_STATE.CLOSED)
    expect(state.blocked).toBe(true)
  })

  it('JS-16: Drain timeout stays Fail-Closed (CLOSED) and rejects with WRITER_DRAIN_TIMEOUT', async () => {
    vi.useFakeTimers()
    const admission = createWriterAdmissionCoordinator({ defaultDrainTimeoutMs: 50 })
    const stuckLease = admission.acquireLease({ scope: 'stuck', label: 'hang' })

    const drainPromise = admission.closeAndDrain({ timeoutMs: 50 })
    const assertion = expect(drainPromise).rejects.toMatchObject({ code: 'WRITER_DRAIN_TIMEOUT' })
    await vi.advanceTimersByTimeAsync(60)
    await assertion

    expect(admission.getState()).toBe(WRITER_ADMISSION_STATE.CLOSED)
    expect(admission.getActiveLeaseCount()).toBe(1)
    stuckLease.release()
    expect(admission.getActiveLeaseCount()).toBe(0)
    // Still CLOSED until explicitly verified!
    expect(admission.getState()).toBe(WRITER_ADMISSION_STATE.CLOSED)
  })

  it('JS-17: Concurrent and repeated closeAndDrain calls are idempotent', async () => {
    const admission = createWriterAdmissionCoordinator()
    const deferred = createDeferred()
    const lease = admission.acquireLease({ scope: 'op', label: 'idem' })

    const p1 = admission.closeAndDrain({ reason: 'first' })
    const p2 = admission.closeAndDrain({ reason: 'second' })
    expect(p1).toBe(p2)

    deferred.resolve()
    lease.release()
    const [r1, r2] = await Promise.all([p1, p2])
    expect(r1.state).toBe(WRITER_ADMISSION_STATE.CLOSED)
    expect(r2.state).toBe(WRITER_ADMISSION_STATE.CLOSED)

    // Repeated call once already CLOSED resolves immediately and monotonically bumps barrierEpoch
    // to invalidate any concurrent reopenAfterVerifiedReady() observing a prior epoch (Round 1 BLOCKER-4).
    const epochBefore = admission.getBarrierEpoch()
    const r3 = await admission.closeAndDrain({ reason: 'third' })
    expect(r3.state).toBe(WRITER_ADMISSION_STATE.CLOSED)
    expect(admission.getBarrierEpoch()).toBe(epochBefore + 1)
  })

  it('JS-18: In-flight batch restoreBackupSnapshot settles completely as a batch during CLOSING', async () => {
    vi.spyOn(Capacitor, 'isNativePlatform').mockReturnValue(true)
    const apiGate = createDeferred()
    const prefGate = createDeferred()
    const writtenKeys = []

    vi.spyOn(secureCredentials, 'storeApiKey').mockImplementation(async (_val, token) => {
      const lease = writerAdmission.acquireLease({ scope: 'cred', label: 'batch_api', token })
      try {
        await apiGate.promise
        writtenKeys.push('API_KEY')
      } finally {
        lease.release()
      }
    })
    mockPrefs.set.mockImplementation(async ({ key }) => {
      await prefGate.promise
      writtenKeys.push(`set:${key}`)
    })
    mockPrefs.remove.mockImplementation(async ({ key }) => {
      writtenKeys.push(`remove:${key}`)
    })

    const settings = useSettingsStore()
    const batchPromise = settings.restoreBackupSnapshot({
      ai: { url: 'https://api.example.com', key: 'sk-batch', model: 'm1' },
      warmHomeEnabled: true,
    })

    // Start closeAndDrain while restoreBackupSnapshot is mid-flight!
    let drainDone = false
    const drainPromise = writerAdmission.closeAndDrain({ reason: 'js18-batch' }).then(r => {
      drainDone = true
      return r
    })
    await Promise.resolve()
    expect(writerAdmission.getState()).toBe(WRITER_ADMISSION_STATE.CLOSING)
    expect(drainDone).toBe(false)

    // Release API key step, still waiting on preference batch writes
    apiGate.resolve()
    await Promise.resolve()
    await Promise.resolve()
    expect(drainDone).toBe(false)

    // Release preference writes -> entire batch settles -> drain completes!
    prefGate.resolve()
    await batchPromise
    const drained = await drainPromise
    expect(drainDone).toBe(true)
    expect(drained.state).toBe(WRITER_ADMISSION_STATE.CLOSED)
    expect(writtenKeys).toContain('API_KEY')
    expect(writtenKeys).toContain(`set:${STORAGE_KEYS.aiProviderSettings}`)
    expect(writtenKeys).toContain(`remove:${STORAGE_KEYS.legacyAiSettings}`)
    expect(writerAdmission.getActiveLeaseCount()).toBe(0)
  })

  it('REG-01 (Round 1 BLOCKER-1): Vault rejects new writes during CLOSING and drains already-accepted pending writes via drainToken', async () => {
    const auth = useAuthStore()
    auth.savedMasterPwd = 'MasterPwd#1'
    auth.isLocked = false
    const vault = usePasswordVaultStore()
    await vault.loadRecords('MasterPwd#1')
    expect(vault.isDataLoaded).toBe(true)

    const holdFirst = createDeferred()
    const firstWriteEntered = createDeferred()
    let heldVaultWrite = false
    const written = []
    mockPrefs.set.mockImplementation(async ({ key, value }) => {
      if (key === STORAGE_KEYS.passwordVault && !heldVaultWrite) {
        heldVaultWrite = true
        firstWriteEntered.resolve()
        await holdFirst.promise
      }
      written.push({ key, value })
    })

    // Start a legitimate vault mutation while OPEN
    vault.addRecord({ title: 'SiteA', username: 'u1', password: 'p1', category: '其他' })
    await firstWriteEntered.promise

    const drainPromise = writerAdmission.closeAndDrain({ reason: 'vault-closing' })
    await Promise.resolve()
    expect(writerAdmission.getState()).toBe(WRITER_ADMISSION_STATE.CLOSING)

    // A new Vault mutation during CLOSING must NOT trigger a new write or smuggle into pendingSaves!
    vault.addRecord({ title: 'Smuggled', username: 'u2', password: 'p2', category: '其他' })
    await Promise.resolve()

    holdFirst.resolve()
    const drained = await drainPromise
    expect(drained.state).toBe(WRITER_ADMISSION_STATE.CLOSED)
    expect(written.some(w => w.key === STORAGE_KEYS.passwordVault)).toBe(true)
    // Only the pre-CLOSING save persisted; no second save occurred for the CLOSING mutation!
    expect(written.filter(w => w.key === STORAGE_KEYS.passwordVault)).toHaveLength(1)
  })

  it('REG-02 (Round 1 BLOCKER-3): Native WRITER_DRAIN_TIMEOUT keeps JS Writer Admission Fail-Closed (no split-brain)', async () => {
    const admission = createWriterAdmissionCoordinator()
    const bridge = createMockNativeBridge({
      onBeginGate: async () => {
        throw Object.assign(new Error('Native writer drain timed out'), { code: 'WRITER_DRAIN_TIMEOUT' })
      },
    })
    const state = { blocked: false, busy: false, message: '', syncError: '' }
    const coord = createSyntheticPortableRestoreCoordinator({
      state,
      getOwnerIdentity: () => ({ ownerId: 'ui', sessionRevision: 1, epoch: 1 }),
      writerAdmission: admission,
      capacitor: { getPlatform: () => 'android', isPluginAvailable: n => n === 'KanataM6RestoreBridge' },
      bridge,
    })
    const staged = await coord.stageAndVerify({
      source: { uri: 'content://saf/timeout' },
      backupPassword: 'bpw',
      localMasterPassword: 'mpw',
    })
    await expect(coord.commitStagedRestore(staged.descriptor, 'mpw')).rejects.toMatchObject({
      code: 'WRITER_DRAIN_TIMEOUT',
    })
    expect(admission.getState()).toBe(WRITER_ADMISSION_STATE.CLOSED)
    expect(state.blocked).toBe(true)
  })

  it('REG-03 (Round 1 BLOCKER-4): Concurrent closeAndDrain while CLOSED aborts in-flight reopenAfterVerifiedReady', async () => {
    const admission = createWriterAdmissionCoordinator()
    admission.markClosed('initial-close')
    expect(admission.getState()).toBe(WRITER_ADMISSION_STATE.CLOSED)

    const verifyGate = createDeferred()
    const reopenPromise = admission.reopenAfterVerifiedReady(async () => {
      await verifyGate.promise
      return { allowed: true, reason: 'READY' }
    })

    // While reopen is awaiting disk verification, a concurrent closeAndDrain() arrives on CLOSED -> bumps epoch!
    await admission.closeAndDrain({ reason: 'new-restore-close' })
    verifyGate.resolve()

    const outcome = await reopenPromise
    expect(outcome.reopened).toBe(false)
    expect(outcome.reason).toBe('EPOCH_CHANGED_DURING_VERIFY')
    expect(admission.getState()).toBe(WRITER_ADMISSION_STATE.CLOSED)
  })

  it('REG-04 (Round 1 BLOCKER-5 + Todo): KanataRepository and TodoRepository obey writerAdmission leases and reject when CLOSED', async () => {
    const files = new Map()
    const fsDriver = {
      mkdir: vi.fn(async () => {}),
      stat: vi.fn(async ({ path }) => {
        if (!files.has(path)) throw Object.assign(new Error('ENOENT'), { code: 'ENOENT' })
        return { size: files.get(path).length }
      }),
      readFile: vi.fn(async ({ path }) => {
        if (!files.has(path)) throw Object.assign(new Error('ENOENT'), { code: 'ENOENT' })
        return { data: files.get(path) }
      }),
      writeFile: vi.fn(async ({ path, data }) => { files.set(path, data) }),
      rename: vi.fn(async ({ from, to }) => {
        files.set(to, files.get(from))
        files.delete(from)
      }),
      deleteFile: vi.fn(async ({ path }) => { files.delete(path) }),
    }
    const repo = createKanataRepository({ filesystem: fsDriver })
    const readRes = await repo.read('MasterPwd#1')
    expect(readRes.status).toBe('missing')

    writerAdmission.markClosed('test-kanata-closed')
    await expect(repo.write(createEmptyKanataData('u1'), 'MasterPwd#1'))
      .rejects.toMatchObject({ code: 'WRITER_ADMISSION_CLOSED' })
    expect(fsDriver.writeFile).not.toHaveBeenCalled()

    // TodoRepository also rejects when CLOSED
    const todoStorage = createPreferenceStorage({
      get: async () => ({ value: null }),
      set: async () => { throw new Error('SHOULD_NOT_WRITE') },
    })
    const todoRepo = createTodoRepository(todoStorage, null, { id: 'test-todo-closed' })
    await expect(todoRepo.apply({ type: 'add', task: { id: 't1', title: 'T1', startDate: '2026-11-29' } }))
      .rejects.toMatchObject({ code: 'WRITER_ADMISSION_CLOSED' })
  })

  it('REG-05 (Round 2 BLOCKER-1): Legacy non-synthetic cold-start RestoreCoordinator.recover() completes without deadlocking', async () => {
    const appliedSnapshots = []
    const sealed = await sealRestoreRecord({ version: 1, previous: { data: 'prev' }, target: { data: 'target' } }, 'MasterPwd#1')
    let pendingJournal = { encrypted: sealed, committed: true, digest: 'legacy-digest-1' }
    const fakeJournal = {
      inspect: async () => pendingJournal,
      prepare: async () => ({ digest: 'legacy-digest-1' }),
      commit: async () => {},
      clear: async () => { pendingJournal = null },
    }
    const legacyState = { blocked: true, busy: false, message: '未完成恢复', syncError: '' }
    // On ordinary APK/Web legacy boot, writerAdmission is OPEN while restoreState.blocked gates ordinary UI writes.
    expect(writerAdmission.getState()).toBe(WRITER_ADMISSION_STATE.OPEN)
    const coord = createRestoreCoordinator({
      journal: fakeJournal,
      state: legacyState,
      validate: x => x,
      prepare: async () => {},
      capture: async () => ({ data: 'prev' }),
      apply: async snap => {
        await createPreferenceStorage({
          get: async () => ({ value: null }),
          set: async ({ value }) => { appliedSnapshots.push(value) },
        }).set({ key: 'legacy_recovered', value: snap.data })
      },
      synchronize: async () => {},
    })
    await coord.recover('MasterPwd#1')
    expect(pendingJournal).toBeNull()
    expect(legacyState.blocked).toBe(false)
    expect(appliedSnapshots).toEqual(['target'])
  })
})
