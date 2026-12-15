// @ts-check
import { planP7DecidedRotationRecovery } from './kanataP7RotationRecoveryPlan.js'

/** @typedef {{ participantId: 'auth' | 'passwords', targetDigest: string }} Slot */
/** @typedef {{ newPassword: string, slot: Slot, lease: object, p7Target: {transactionId: string, targetDigest: string} }} Mutation */
/** @typedef {{ commitPasswordRotation(input: Mutation): Promise<unknown>, verifyActivePasswordRotationTarget(input: Pick<Mutation, 'newPassword' | 'slot'>): Promise<unknown> }} Participant */
/** @typedef {{ installationId: string, txnId: string, ownerId: string, epoch: number, preparedDigest: string, activeGenerationId: string, sequence: number, recordDigest: string }} Pin */
const fields = /** @type {const} */ (['installationId', 'txnId', 'ownerId', 'epoch', 'preparedDigest',
  'activeGenerationId', 'sequence', 'recordDigest'])
const digest = /^[a-f0-9]{64}$/
/** @param {unknown} data @returns {data is Record<string, any>} */
const record = data => data !== null && typeof data === 'object' && !Array.isArray(data)
const refused = () => new Error('P7_DECIDED_PARTICIPANT_REPLAY_REFUSED')

/**
 * Applies only Auth and Vault for a committed target decision. Not wired to a bridge or UI.
 * The recovery owner must supply a dedicated native-authenticated snapshot reader and a
 * revoked-on-change exclusive writer lease with native enforcement on EVERY mutation.
 * The repeated checks below supplement that enforcement; they do not replace it.
 * Does not choose a decision, issue a lease, finalize SQLite, clean up or reopen writes.
 * @param {{
 *   pin: Pin, lease: object, newPassword: string,
 *   auth: Participant, vault: Participant,
 *   requireCurrentLease: (lease:object, pin:Readonly<Pin>) => void,
 *   readAuthorizedSnapshot: (lease:object, pin:Readonly<Pin>) => Promise<{head:unknown, digests:unknown}>,
 * }} options
 */
export async function replayP7DecidedTargetParticipants({
  pin, lease, newPassword, auth, vault, requireCurrentLease, readAuthorizedSnapshot,
}) {
  if (!record(lease) || !record(pin) || typeof newPassword !== 'string' || !newPassword
      || typeof requireCurrentLease !== 'function' || typeof readAuthorizedSnapshot !== 'function'
      || typeof auth?.commitPasswordRotation !== 'function' || typeof auth?.verifyActivePasswordRotationTarget !== 'function'
      || typeof vault?.commitPasswordRotation !== 'function' || typeof vault?.verifyActivePasswordRotationTarget !== 'function') {
    throw refused()
  }
  const expected = Object.freeze({
    installationId: pin.installationId, txnId: pin.txnId, ownerId: pin.ownerId, epoch: pin.epoch,
    preparedDigest: pin.preparedDigest, activeGenerationId: pin.activeGenerationId,
    sequence: pin.sequence, recordDigest: pin.recordDigest,
  })

  async function readCurrent() {
    requireCurrentLease(lease, expected)
    const snapshot = await readAuthorizedSnapshot(lease, expected)
    requireCurrentLease(lease, expected)
    const plan = planP7DecidedRotationRecovery(snapshot?.head, expected)
    const proof = snapshot?.digests
    if (!plan || plan.phase !== 'replay' || plan.direction !== 'target'
        || plan.expectedSeq !== expected.sequence || plan.expectedDigest !== expected.recordDigest
        || plan.activeGenerationId !== expected.activeGenerationId || !record(proof)
        || fields.some(key => proof[key] !== expected[key])
        || typeof proof.authTargetDigest !== 'string' || !digest.test(proof.authTargetDigest)
        || typeof proof.vaultTargetDigest !== 'string' || !digest.test(proof.vaultTargetDigest)) throw refused()
    return Object.freeze({ auth: proof.authTargetDigest, passwords: proof.vaultTargetDigest })
  }

  const pinnedDigests = await readCurrent()
  async function assertCurrent() {
    const current = await readCurrent()
    if (current.auth !== pinnedDigests.auth || current.passwords !== pinnedDigests.passwords) throw refused()
    requireCurrentLease(lease, expected)
  }

  for (const [participantId, store] of /** @type {const} */ ([['auth', auth], ['passwords', vault]])) {
    const targetDigest = pinnedDigests[participantId]
    const slot = Object.freeze({ participantId, targetDigest })
    await assertCurrent()
    await store.commitPasswordRotation({
      newPassword, slot, lease, p7Target: Object.freeze({ transactionId: expected.txnId, targetDigest }),
    })
    await assertCurrent()
    await store.verifyActivePasswordRotationTarget({ newPassword, slot })
  }
  await assertCurrent()
  return Object.freeze({ appliedParticipants: Object.freeze(['auth', 'passwords']), txnId: expected.txnId })
}
