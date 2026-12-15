import { describe, expect, it } from 'vitest'
import { planP7DecidedRotationRecovery } from '../src/application/kanataP7RotationRecoveryPlan.js'

const pin = { installationId: 'install-1', txnId: 'txn-1', ownerId: 'owner-1', epoch: 2, preparedDigest: 'a'.repeat(64) }
const head = {
  ...pin, initialized: true, blocked: true, kind: 'kanata-master-password-rotation',
  scope: 'master-password-rotation-v1', abortOnly: false, sequence: 5, recordDigest: 'b'.repeat(64),
  activeGenerationId: 'gen-2', state: 'DECISION', decisionDirection: 'target',
  recoveryAction: 'BLOCKED_REPLAY_TARGET', cleanupStatus: 'NONE',
  cleanupPendingParticipants: [], cleanupCompletedParticipants: [],
  headRecord: { participants: ['auth', 'passwords', 'kanata-sqlite'] },
}
const cleanup = {
  ...head, state: 'FINALIZED', recoveryAction: 'BLOCKED_FINALIZED_CLEANUP_PENDING', cleanupStatus: 'PENDING',
  cleanupPendingParticipants: ['kanata-sqlite', 'passwords'], cleanupCompletedParticipants: ['auth'],
}
const snapshot = (fields, overrides = {}) => ({
  ...fields,
  headRecord: {
    ...fields, ...fields.headRecord,
    previousGeneration: { generationId: fields.activeGenerationId, absent: false },
    targetGeneration: { generationId: fields.activeGenerationId, absent: false },
    ...overrides,
  },
})
describe('P7 decided rotation recovery planning (never mutates)', () => {
  it.each(['target', 'previous'])('replays the native %s decision using its pinned CAS request', direction => {
    const result = planP7DecidedRotationRecovery(snapshot({
      ...head, decisionDirection: direction, recoveryAction: 'BLOCKED_REPLAY_' + direction.toUpperCase(),
    }), pin)
    expect(result).toMatchObject({
      ...pin, direction, phase: 'replay', expectedSeq: 5, expectedDigest: head.recordDigest, pendingCleanup: [],
    })
    expect(Object.isFrozen(result)).toBe(true)
  })
  it('after finalization requests only unfinished cleanup, never another replay', () => {
    const result = planP7DecidedRotationRecovery(snapshot(cleanup), pin)
    expect(result).toMatchObject({ phase: 'cleanup', pendingCleanup: ['passwords', 'kanata-sqlite'] })
    expect(Object.isFrozen(result.pendingCleanup)).toBe(true)
  })
  it.each([
    { blocked: false }, { state: 'PREPARED' }, { abortOnly: true }, { activeGenerationId: '../bad' },
    { recordDigest: 'bad' }, { sequence: '5' }, { recoveryAction: 'BLOCKED_REPLAY_PREVIOUS' },
    { installationId: 'another' }, { txnId: 'another' }, { ownerId: 'another' }, { epoch: '2' },
    { preparedDigest: 'c'.repeat(64) }, { headRecord: { participants: ['auth', 'passwords', 'chat'] } },
    { headRecord: { participants: ['auth', 'passwords', 'passwords'] } },
  ])('refuses mismatched native state %j', patch => {
    expect(planP7DecidedRotationRecovery(snapshot({ ...head, ...patch }), pin)).toBeNull()
  })
  it.each([
    { sequence: 7 }, { targetGeneration: { generationId: 'other', absent: false } },
    { targetGeneration: { generationId: head.activeGenerationId, absent: true } },
  ])('refuses a snapshot with conflicting native summary %j', patch => {
    expect(planP7DecidedRotationRecovery(snapshot(head, patch), pin)).toBeNull()
  })
  it.each([
    { cleanupPendingParticipants: [] }, { cleanupCompletedParticipants: ['passwords'] },
    { cleanupPendingParticipants: ['passwords', 'passwords'] },
    { cleanupPendingParticipants: ['legacy-chat', 'passwords'] }, { cleanupStatus: 'COMPLETE' },
  ])('refuses inconsistent cleanup accounting %j', patch => {
    expect(planP7DecidedRotationRecovery(snapshot({ ...cleanup, ...patch }), pin)).toBeNull()
  })
})
