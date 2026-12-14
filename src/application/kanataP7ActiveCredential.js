// @ts-check
import { resolveKanataChatEntryIdentity } from '../platform/runtime/kanataEntryIdentity.js'
import { isExactKanataP7Identity } from './kanataP7ProtectedChatRuntime.js'
import { deriveKanataSqliteKek } from '../platform/security/kanataSqliteKek.js'

export const P7_ACTIVE_CREDENTIAL_PROTOCOL = 'kanata-p7-active-credential-v1'

/** @typedef {{purpose:'backup-export'|'restore-prepare'|'rotation-prepare',ownerId:string,sessionRevision:number,authoritativeEpoch:number,generationId:string,sequence:number,recordDigest:string}} Binding */
/** @typedef {{ beginCurrentCredentialProof(input:object):Promise<unknown>, verifyCurrentCredentialProof(input:object):Promise<unknown>, cancelCurrentCredentialProof(input:object):Promise<unknown> }} Bridge */

const id = /^[a-z0-9][a-z0-9_-]{0,127}$/i
const opaque = /^[a-z0-9_-]{16,128}$/i
const fields = ['purpose','ownerId','sessionRevision','authoritativeEpoch','generationId','sequence','recordDigest']

/** @param {string} reason */
const reject = reason => Object.assign(new Error('P7_ACTIVE_CREDENTIAL_REJECTED'), { code: 'P7_ACTIVE_CREDENTIAL_REJECTED', reason })
/** @param {unknown} value @returns {value is Record<string, any>} */
const record = value => value !== null && typeof value === 'object' && !Array.isArray(value)
/** @param {unknown} value */
function bindingValid(value) {
  return record(value) && fields.every(field => Object.prototype.hasOwnProperty.call(value, field))
    && ['backup-export','restore-prepare','rotation-prepare'].includes(value.purpose)
    && typeof value.ownerId === 'string' && id.test(value.ownerId)
    && typeof value.generationId === 'string' && id.test(value.generationId)
    && typeof value.recordDigest === 'string' && /^[a-f0-9]{64}$/.test(value.recordDigest)
    && [value.sessionRevision,value.authoritativeEpoch,value.sequence].every(n => Number.isSafeInteger(n) && n >= 0)
}
/** @param {unknown} candidate @param {Binding} expected */
const match = (candidate, expected) => record(candidate) && bindingValid(candidate)
  && fields.every(key => candidate[key] === /** @type {Record<string, unknown>} */ (expected)[key])
/** @param {()=>void} assertCurrent */
function guard(assertCurrent) {
  try { assertCurrent() } catch { throw reject('P7_CREDENTIAL_OWNER_CHANGED') }
}
/** @template T @param {()=>T|Promise<T>} fn @param {string} reason */
async function probe(fn, reason) {
  /** @type {ReturnType<typeof setTimeout>|undefined} */ let timer
  try {
    return await Promise.race([
      Promise.resolve().then(fn),
      new Promise((_, fail) => { timer = setTimeout(() => fail(reject(reason)), 3000) }),
    ])
  } catch { throw reject(reason) }
  finally { if (timer !== undefined) clearTimeout(timer) }
}

/**
 * Unwired, read-only contract for an exact P7 authority. Native must pick the envelope from
 * its authenticated READY/FINALIZED head, enforce short-lived one-use challenges, and verify
 * the derived KEK. Evidence cannot authorize later writes: recheck and consume under native CAS.
 * Interrupted recovery must select its previous/target envelope in a different contract.
 * @param {{bridge:Bridge,binding:Binding,password:string,assertCurrent:()=>void,
 *  resolveIdentity?:()=>Promise<unknown>,createNonce?:()=>string,deriveKek?:typeof deriveKanataSqliteKek}} options
 */
export async function verifyP7ActiveCredential({
  bridge, binding, password, assertCurrent, resolveIdentity = resolveKanataChatEntryIdentity,
  createNonce = () => globalThis.crypto.randomUUID(), deriveKek = deriveKanataSqliteKek,
}) {
  if (!bindingValid(binding) || typeof assertCurrent !== 'function' || typeof password !== 'string' || !password) {
    throw reject('P7_CREDENTIAL_INPUT_INVALID')
  }
  const { purpose, ownerId, sessionRevision, authoritativeEpoch, generationId, sequence, recordDigest } = binding
  const expected = Object.freeze({ purpose, ownerId, sessionRevision, authoritativeEpoch, generationId, sequence, recordDigest })
  guard(assertCurrent)
  if (!isExactKanataP7Identity(await probe(resolveIdentity, 'P7_CREDENTIAL_IDENTITY_UNVERIFIED'))) {
    throw reject('P7_CREDENTIAL_IDENTITY_UNVERIFIED')
  }
  guard(assertCurrent)
  if (!bridge || typeof bridge.beginCurrentCredentialProof !== 'function'
    || typeof bridge.verifyCurrentCredentialProof !== 'function' || typeof bridge.cancelCurrentCredentialProof !== 'function') {
    throw reject('P7_CREDENTIAL_BRIDGE_UNAVAILABLE')
  }
  const nonce = await probe(createNonce, 'P7_CREDENTIAL_NONCE_INVALID')
  if (typeof nonce !== 'string' || !opaque.test(nonce)) throw reject('P7_CREDENTIAL_NONCE_INVALID')
  const request = () => ({ protocol: P7_ACTIVE_CREDENTIAL_PROTOCOL, nonce, binding: { ...expected } })
  guard(assertCurrent)
  const offer = await probe(() => bridge.beginCurrentCredentialProof(request()), 'P7_CREDENTIAL_CHALLENGE_FAILED')
  const bound = (/** @type {unknown} */ value) => record(value)
    && value.protocol === P7_ACTIVE_CREDENTIAL_PROTOCOL && value.nonce === nonce && match(value.binding, expected)
  if (!record(offer) || !bound(offer) || typeof offer.challengeId !== 'string' || !opaque.test(offer.challengeId)) {
    throw reject('P7_CREDENTIAL_CHALLENGE_INVALID')
  }
  const challengeId = offer.challengeId
  let key
  let completed = false
  try {
    guard(assertCurrent)
    if (typeof offer.salt !== 'string' || !/^[A-Za-z0-9+/]{22}==$/.test(offer.salt)) throw reject('P7_CREDENTIAL_CHALLENGE_INVALID')
    const salt = offer.salt
    try { if (btoa(atob(salt)) !== salt || atob(salt).length !== 16) throw new Error() }
    catch { throw reject('P7_CREDENTIAL_CHALLENGE_INVALID') }
    let secret = password
    password = ''
    try {
      const pending = deriveKek(secret, salt)
      secret = ''
      key = await pending
    } catch { throw reject('P7_CREDENTIAL_DERIVATION_FAILED') }
    finally { secret = '' }
    guard(assertCurrent)
    if (!(key instanceof Uint8Array) || key.byteLength !== 32) throw reject('P7_CREDENTIAL_DERIVATION_INVALID')
    const kek = Array.from(key, byte => byte.toString(16).padStart(2, '0')).join('')
    key.fill(0)
    const proof = await probe(() => {
      guard(assertCurrent)
      return bridge.verifyCurrentCredentialProof({ ...request(), challengeId, kek })
    }, 'P7_CREDENTIAL_PROOF_FAILED')
    guard(assertCurrent)
    if (!record(proof) || !bound(proof) || proof.challengeId !== challengeId || proof.verified !== true) {
      throw reject('P7_CREDENTIAL_PROOF_INVALID')
    }
    completed = true
    return Object.freeze({ verified: true, binding: expected })
  } finally {
    password = ''
    if (key instanceof Uint8Array) key.fill(0)
    if (!completed) {
      try { void Promise.resolve(bridge.cancelCurrentCredentialProof({ ...request(), challengeId })).catch(() => {}) }
      catch { /* Native expires the ticket. */ }
    }
  }
}
