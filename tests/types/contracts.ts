import { createModuleRegistry } from '../../src/application/moduleRegistry.js'
import { createBackupRegistry } from '../../src/application/backupRegistry.js'
import { createModuleLifecycle } from '../../src/application/moduleLifecycle.js'
import { createPreferenceRepository } from '../../src/platform/storage/preferenceRepository.js'
import { createRestoreCoordinator } from '../../src/application/restoreCoordinator.js'
import { createWriterAdmissionCoordinator } from '../../src/platform/storage/writerAdmission.js'
import type {
  FullBackupDTO,
  RestoreRecord,
  RestoreCoordinatorOptions,
  WriterAdmissionState,
  MasterPasswordRotationState,
  MasterPasswordRotationRecord,
  CrossLayerUnlockMode,
  CrossLayerRotationProbe,
  RotationCleanupStatus,
  ChatRotationIdentityBinding,
} from '../../src/application/contracts'
import type {CompressedRestorePayload,RestoreCipherEnvelope} from '../../src/application/contracts'
// @ts-expect-error data wrapping must not silently change the cryptographic envelope version
const badCipherEnvelope: RestoreCipherEnvelope={version:2,salt:'synthetic',iv:'synthetic',ciphertext:'synthetic'}
void badCipherEnvelope
// @ts-expect-error gzip payload versions are explicit; unsupported versions cannot become valid restore DTOs
const badCompressedVersion: CompressedRestorePayload['version']=1
void badCompressedVersion
// @ts-expect-error decompressed byte counts never coerce strings
const badPlainBytes: CompressedRestorePayload['plainBytes']='256'
void badPlainBytes

createModuleRegistry([{ id: 'valid', title: 'Valid', loadView: async () => ({}) }])
// @ts-expect-error a module without a view loader cannot be registered
createModuleRegistry([{ id: 'missing-view', title: 'Invalid' }])
// @ts-expect-error unknown access levels cannot silently bypass protection
createModuleRegistry([{ id: 'invalid-access', title: 'Invalid', access: 'public-secret', loadView: async () => ({}) }])
// @ts-expect-error a participant must define restore and flush
createBackupRegistry([{ id: 'missing-restore', ready: () => true, export: () => ({ data: [] }) }])
// @ts-expect-error export ownership flags are explicit booleans, never truthy strings
createBackupRegistry([{id:'unsafe-detach',ready:()=>true,export:()=>({data:[]}),restore:()=>{},flush:()=>{},detachedExport:'true'}])
// @ts-expect-error lifecycle flush must be a callable hook
createModuleLifecycle([{ id: 'bad-flush', flush: true }])
// @ts-expect-error storage drivers must return string or null, never an untyped record object
createPreferenceRepository(['key'], { get: async () => ({ value: {} }), set: async () => {} })
const pending: RestoreRecord<{ records: string[] }> = { version: 1, previous: { records: [] }, target: { records: ['synthetic'] } }
void pending
// @ts-expect-error incomplete recovery records must not typecheck
const incomplete: RestoreRecord<object> = { version: 1, target: {} }
void incomplete
// @ts-expect-error restore coordinator requires its durable journal and real apply adapter
createRestoreCoordinator({ state: { blocked: false, busy: false, message: '', syncError: '' } })
declare const restoreOptions:RestoreCoordinatorOptions<FullBackupDTO>
// @ts-expect-error rollback source policy is an explicit boolean, not a loosely parsed wire flag
createRestoreCoordinator({...restoreOptions,journalRollback:'true'})
// @ts-expect-error backup versions are validated integers, not strings
const wrongVersion: FullBackupDTO['version'] = '12'
void wrongVersion
// @ts-expect-error the full backup cannot silently omit required business arrays
const incompleteData: FullBackupDTO['data'] = { savings: [] }
void incompleteData

// @ts-expect-error module identifiers cannot be numeric
createModuleRegistry([{ id: 42, title: 'Invalid', loadView: async () => ({}) }])
// @ts-expect-error business record arrays cannot contain primitives
const primitiveRecords: FullBackupDTO['data']['weight'] = [42]
void primitiveRecords

const writerCoord = createWriterAdmissionCoordinator()
const validWriterState: WriterAdmissionState = writerCoord.getState()
void validWriterState
// @ts-expect-error writer admission states are strictly OPEN | CLOSING | CLOSED
const badWriterState: WriterAdmissionState = 'PAUSED'
void badWriterState
// @ts-expect-error reopening requires an authoritative verification callback, never a bare boolean
void writerCoord.reopenAfterVerifiedReady(true)
// @ts-expect-error drain hook must be callable
writerCoord.registerDrainHook('bad', 'not-a-fn')

const validRotationState: MasterPasswordRotationState = 'DECISION'
void validRotationState
// @ts-expect-error unknown master password rotation state must not typecheck
const badRotationState: MasterPasswordRotationState = 'PARTIAL_COMMIT'
void badRotationState
// @ts-expect-error rotation protocolVersion is frozen to 1
const badRotationRecord: MasterPasswordRotationRecord = { protocolVersion: 2, scope: 'master-password-rotation-v1', transactionId: 't1', ownerId: 'o1', epoch: 1, state: 'GATE', decisionDirection: '', participants: [], slots: {}, preparedDigest: '', updatedAtMs: 0 }
void badRotationRecord
// @ts-expect-error rotation scope is strictly bound to master-password-rotation-v1
const badRotationScope: MasterPasswordRotationRecord = { protocolVersion: 1, scope: 'master-password-rotation-v2', transactionId: 't1', ownerId: 'o1', epoch: 1, state: 'GATE', decisionDirection: '', participants: [], slots: {}, preparedDigest: '', updatedAtMs: 0 }
void badRotationScope
const validUnlockMode: CrossLayerUnlockMode = 'TARGET'
void validUnlockMode
// @ts-expect-error unknown cross-layer unlock mode must not bypass TARGET/BLOCKED enforcement
const badUnlockMode: CrossLayerUnlockMode = 'FALLBACK_OLD'
void badUnlockMode
// @ts-expect-error unknown cross-layer reconciliation action must not typecheck
const badReconcileAction: CrossLayerRotationProbe['action'] = 'SKIP_AND_REOPEN'
void badReconcileAction
const validCleanupStatus: RotationCleanupStatus = 'PENDING'
void validCleanupStatus
// @ts-expect-error unknown rotation cleanup status must not typecheck
const badCleanupStatus: RotationCleanupStatus = 'SKIPPED'
void badCleanupStatus
const validChatBinding: ChatRotationIdentityBinding = {
  hasPreviousHeader: true,
  previousDigest: 'a'.repeat(64),
  previousIdentityDigest: 'b'.repeat(64),
  previousArchiveKeys: ['c'.repeat(64)],
  hasTargetHeader: false,
  targetDigest: '',
  targetIdentityDigest: '',
  targetArchiveKeys: [],
}
void validChatBinding
// @ts-expect-error ChatRotationIdentityBinding must not omit target/previous header flags or keys
const badChatBinding: ChatRotationIdentityBinding = {
  hasPreviousHeader: true,
  previousDigest: 'a'.repeat(64),
}
void badChatBinding
