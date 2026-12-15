// @ts-check
// Read-only P7 recovery planning. The caller must obtain a fresh native, authenticated HEAD;
// this function verifies consistency, not signatures, and grants no mutation or writer admission.

const roster = Object.freeze(['auth', 'passwords', 'kanata-sqlite'])
const token = /^[A-Za-z0-9_-]{1,128}$/
const digest = /^[a-f0-9]{64}$/
/** @param {unknown} data @returns {data is Record<string, any>} */
const object = data => data !== null && typeof data === 'object' && !Array.isArray(data)
/** @param {unknown} data @param {RegExp} pattern */
const matches = (data, pattern) => typeof data === 'string' && pattern.test(data)
/** @param {unknown} data */
const counter = data => typeof data === 'number' && Number.isSafeInteger(data) && data >= 0

/**
 * Produce a CAS-bound plan for a durable decision only. Before a decision, the caller must
 * use a separate abort-only path. Never infer a direction from whichever password works.
 *
 * @param {unknown} head Native authenticated control snapshot, not a JS journal or a UI probe.
 * @param {unknown} expected Previously pinned installation, owner, epoch, transaction and PREPARED digest.
 */
export function planP7DecidedRotationRecovery(head, expected) {
  if (!object(head) || !object(expected)
      || head.initialized !== true || head.blocked !== true
      || head.kind !== 'kanata-master-password-rotation' || head.scope !== 'master-password-rotation-v1'
      || head.abortOnly !== false || !counter(head.sequence) || !counter(head.epoch)
      || !matches(head.activeGenerationId, token) || !matches(head.recordDigest, digest)
      || !matches(head.preparedDigest, digest) || head.preparedDigest !== expected.preparedDigest
      || !matches(head.installationId, token) || head.installationId !== expected.installationId
      || !matches(head.ownerId, token) || head.ownerId !== expected.ownerId
      || !matches(head.txnId, token) || head.txnId !== expected.txnId || head.epoch !== expected.epoch
      || !object(head.headRecord) || !Array.isArray(head.headRecord.participants)
      || head.headRecord.participants.length !== roster.length
      || !roster.every(id => head.headRecord.participants.includes(id))) return null

  const summary = head.headRecord
  for (const key of ['installationId', 'ownerId', 'txnId', 'epoch', 'sequence', 'state', 'kind', 'scope',
    'abortOnly', 'activeGenerationId', 'decisionDirection', 'recordDigest', 'preparedDigest', 'cleanupStatus']) {
    if (summary[key] !== head[key]) return null
  }
  const direction = head.decisionDirection
  const generation = direction === 'target' ? summary.targetGeneration : summary.previousGeneration
  if (!object(generation) || generation.absent !== false || generation.generationId !== head.activeGenerationId) return null
  const pending = head.cleanupPendingParticipants
  const completed = head.cleanupCompletedParticipants
  if (!Array.isArray(pending) || !Array.isArray(completed)
      || !Array.isArray(summary.cleanupPendingParticipants) || !Array.isArray(summary.cleanupCompletedParticipants)
      || pending.length !== summary.cleanupPendingParticipants.length
      || completed.length !== summary.cleanupCompletedParticipants.length
      || pending.some((id, i) => id !== summary.cleanupPendingParticipants[i])
      || completed.some((id, i) => id !== summary.cleanupCompletedParticipants[i])) return null

  let phase
  if (head.state === 'DECISION'
      && ((direction === 'target' && head.recoveryAction === 'BLOCKED_REPLAY_TARGET')
        || (direction === 'previous' && head.recoveryAction === 'BLOCKED_REPLAY_PREVIOUS'))
      && head.cleanupStatus === 'NONE' && pending.length === 0 && completed.length === 0) {
    phase = 'replay'
  } else if (head.state === 'FINALIZED' && (direction === 'previous' || direction === 'target')
      && head.recoveryAction === 'BLOCKED_FINALIZED_CLEANUP_PENDING'
      && head.cleanupStatus === 'PENDING' && pending.length > 0
      && pending.length + completed.length === roster.length
      && roster.every(id => pending.includes(id) !== completed.includes(id))) {
    phase = 'cleanup'
  } else return null

  return Object.freeze({
    phase, direction, installationId: head.installationId, txnId: head.txnId, ownerId: head.ownerId,
    epoch: head.epoch, activeGenerationId: head.activeGenerationId, expectedSeq: head.sequence,
    expectedDigest: head.recordDigest, preparedDigest: head.preparedDigest,
    pendingCleanup: Object.freeze(roster.filter(id => pending.includes(id))),
  })
}
