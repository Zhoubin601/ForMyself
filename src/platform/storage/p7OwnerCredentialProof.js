// @ts-check
import { KANATA_P7_QA_PACKAGE_ID } from '../runtime/kanataEntryIdentity.js'

/** @typedef {import('./kanataSqliteTypes').P7ProofBinding} Binding */
/** @typedef {import('./kanataSqliteTypes').P7ProofRequest} Request */
/** @typedef {import('./kanataSqliteTypes').P7ProofTicket} Ticket */
/** @typedef {import('./kanataSqliteTypes').P7OwnerCredentialProof} Proof */
/** @typedef {import('./kanataSqliteTypes').P7OwnerCredentialTransport} Transport */
/** @typedef {import('./kanataSqliteTypes').KanataSqliteOwner} Owner */

const protocol = 'kanata-p7-active-credential-v1'
const opaque = /^[a-z0-9_-]{16,128}$/i
const id = /^[a-z0-9][a-z0-9_-]{0,127}$/i
const purposes = new Set(['backup-export', 'restore-prepare', 'rotation-prepare'])
const bindingKeys = /** @type {const} */ ([
  'purpose', 'ownerId', 'sessionRevision', 'authoritativeEpoch', 'generationId', 'sequence', 'recordDigest',
])
const refused = () => Object.assign(new Error('P7_OWNER_CREDENTIAL_REFUSED'), { code: 'P7_OWNER_CREDENTIAL_REFUSED' })
/** @param {unknown} value @returns {Record<string, unknown>} */
function fields(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw refused()
  return /** @type {Record<string, unknown>} */ (value)
}
/** @param {unknown} value @returns {value is number} */
const safe = value => typeof value === 'number' && Number.isSafeInteger(value) && value >= 0
/** @param {unknown} value @param {RegExp} pattern @returns {value is string} */
const match = (value, pattern) => typeof value === 'string' && pattern.test(value)
/** @param {Record<string, unknown>} value @param {string} key */
const own = (value, key) => Object.prototype.hasOwnProperty.call(value, key)
/** @param {unknown} value @param {number} revision @returns {Binding} */
function binding(value, revision) {
  const source = fields(value)
  const { purpose, ownerId, sessionRevision, authoritativeEpoch, generationId, sequence, recordDigest } = source
  if (!bindingKeys.every(key => own(source, key)) || typeof purpose !== 'string' || !purposes.has(purpose)
    || !match(ownerId, id) || !match(generationId, id) || !match(recordDigest, /^[a-f0-9]{64}$/)
    || sessionRevision !== revision || !safe(authoritativeEpoch) || !safe(sequence)) throw refused()
  return Object.freeze({
    purpose: /** @type {Binding['purpose']} */ (purpose), ownerId, sessionRevision, generationId, recordDigest,
    authoritativeEpoch, sequence,
  })
}
/** @param {unknown} value @param {number} revision @returns {Request} */
function request(value, revision) {
  const data = fields(value)
  if (data.protocol !== protocol || !match(data.nonce, opaque)) throw refused()
  return { protocol, nonce: data.nonce, binding: binding(data.binding, revision) }
}
/** @param {unknown} value @param {number} revision @returns {Ticket} */
function ticket(value, revision) {
  const data = fields(value)
  if (!match(data.challengeId, opaque)) throw refused()
  return { ...request(data, revision), challengeId: data.challengeId }
}
/** @param {Request} actual @param {Request} expected */
function compare(actual, expected) {
  if (actual.nonce !== expected.nonce || bindingKeys.some(key => actual.binding[key] !== expected.binding[key])) throw refused()
}
/** @template T @param {() => T|Promise<T>} call @returns {Promise<T>} */
async function deadline(call) {
  /** @type {ReturnType<typeof setTimeout> | undefined} */ let timer
  try {
    return await Promise.race([
      Promise.resolve().then(call),
      /** @type {Promise<never>} */ (new Promise((_, reject) => { timer = setTimeout(() => reject(refused()), 3000) })),
    ])
  } catch { throw refused() }
  finally { if (timer !== undefined) clearTimeout(timer) }
}

/** Only a ready connection's closure can forward its native lease. No raw password is accepted here.
 * @param {{ owner:Owner, guard:()=>void, resolveIdentity:()=>Promise<unknown>, transport:Transport }} input
 * @returns {Proof} */
export function createP7OwnerCredentialProof({ owner, guard, resolveIdentity, transport }) {
  const revision = owner.sessionRevision
  /** @type {Binding | undefined} */ let captured
  /** @type {Ticket | undefined} */ let issued
  let verificationStarted = false
  let busy = false
  /** @template T @param {()=>Promise<T>} task */
  async function exclusive(task) {
    if (busy) throw refused()
    busy = true
    try { return await task() }
    finally { busy = false }
  }
  /** @template T @param {() => T | Promise<T>} work */
  async function invoke(work) {
    guard()
    const identity = fields(await deadline(resolveIdentity))
    if (!['status', 'platform', 'packageId', 'isP7Qa'].every(key => own(identity, key))
      || identity.status !== 'p7-unavailable' || identity.platform !== 'android'
      || identity.packageId !== KANATA_P7_QA_PACKAGE_ID || identity.isP7Qa !== true) throw refused()
    guard()
    const result = await deadline(() => {
      guard()
      return work()
    })
    guard()
    return result
  }
  return Object.freeze(/** @type {Proof} */ ({
    captureCurrentCredentialBinding(purpose) {
      return exclusive(async () => {
        if (!purposes.has(purpose)) throw refused()
        captured = undefined
        issued = undefined
        const result = binding(await invoke(() => transport.captureCurrentCredentialBinding({ ...owner, purpose })), revision)
        if (result.purpose !== purpose) throw refused()
        captured = result
        return result
      })
    },
    beginCurrentCredentialProof(input) {
      return exclusive(async () => {
        const expected = request(input, revision)
        if (!captured || bindingKeys.some(key => expected.binding[key] !== captured?.[key])) throw refused()
        issued = undefined
        const result = fields(await invoke(() => transport.beginCurrentCredentialProof({ ...owner, ...expected })))
        const actual = ticket(result, revision)
        compare(actual, expected)
        if (!match(result.salt, /^[A-Za-z0-9+/]{22}==$/)) throw refused()
        issued = actual
        verificationStarted = false
        return Object.freeze({ ...actual, salt: result.salt })
      })
    },
    verifyCurrentCredentialProof(input) {
      return exclusive(async () => {
        const expected = ticket(input, revision)
        const kek = fields(input).kek
        if (!issued || verificationStarted || issued.challengeId !== expected.challengeId || !match(kek, /^[a-f0-9]{64}$/)) throw refused()
        compare(issued, expected)
        verificationStarted = true
        const result = fields(await invoke(() => transport.verifyCurrentCredentialProof({ ...owner, ...expected, kek })))
        const actual = ticket(result, revision)
        compare(actual, expected)
        if (actual.challengeId !== expected.challengeId || result.verified !== true) throw refused()
        issued = undefined
        return Object.freeze({ ...actual, verified: /** @type {const} */ (true) })
      })
    },
    cancelCurrentCredentialProof(input) {
      return exclusive(async () => {
        const expected = ticket(input, revision)
        if (!issued || issued.challengeId !== expected.challengeId) throw refused()
        compare(issued, expected)
        issued = undefined
        await invoke(() => transport.cancelCurrentCredentialProof({ ...owner, ...expected }))
      })
    },
  }))
}
