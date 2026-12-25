// @ts-check
import { registerPlugin } from '@capacitor/core'
import { confirmLegacyChatStorage, isConfirmedLegacyKanataIdentity, isExactKanataP7Identity } from './kanataP7ProtectedChatRuntime.js'
import { resolveKanataChatEntryIdentity } from '../platform/runtime/kanataEntryIdentity.js'

const capability = /** @type {{p7Authority(input: {nonce: string}): Promise<Record<string, unknown>>}} */ (
  registerPlugin('KanataRuntimeCapability')
)

/** @returns {Promise<boolean>} */
async function probeReady() {
  const nonce = 'p7-boot-' + crypto.randomUUID()
  const reply = await capability.p7Authority({ nonce })
  return reply?.nonce === nonce && reply.ok === true && reply.bridgeHandshakeOk === true
    && reply.platform === 'android' && reply.p7SyntheticIdentityActive === true
    && reply.p7SqliteBridgeActivated === true
}

async function probeFresh() {
  const { createKanataP7FirstInstall } = await import('./kanataP7FirstInstall.js')
  return createKanataP7FirstInstall().eligible()
}

/**
 * A positive Android package identity is required before any legacy disk probe.
 * The exact P7 package can only reopen the boot gate with a positive native
 * active-authority or first-install inventory proof, never from an unknown result.
 * @param {{
 *   resolveIdentity?: () => Promise<unknown>,
 *   ready?: () => Promise<boolean>,
 *   fresh?: () => Promise<boolean>,
 *   timeoutMs?: number,
 *   readNativeRoute?: () => unknown,
 * }} [options]
 * @returns {Promise<'legacy' | 'p7-ready' | 'p7-fresh' | 'blocked'>}
 */
export async function resolveAndroidRecoveryBootRoute({
  resolveIdentity = resolveKanataChatEntryIdentity, ready = probeReady, fresh = probeFresh, readNativeRoute, timeoutMs = 3000,
} = {}) {
  /** @type {ReturnType<typeof setTimeout> | undefined} */
  let timer
  let expired = false
  const probe = async () => {
    const raw = await resolveIdentity()
    if (expired) return /** @type {const} */ ('blocked')
    if (isConfirmedLegacyKanataIdentity(raw) && /** @type {any} */ (raw).platform === 'android') {
      // Package identity alone is not storage authority. A migrated ordinary
      // app or unfinished native enrollment must never enter RestoreJournal's
      // legacy cleanup path. The exact isolated M2 recovery route stays intact.
      const legacy = await confirmLegacyChatStorage(raw, readNativeRoute)
      return !expired && legacy === true ? /** @type {const} */ ('legacy') : /** @type {const} */ ('blocked')
    }
    if (!isExactKanataP7Identity(raw)) return /** @type {const} */ ('blocked')
    const readyProof = await ready()
    if (expired) return /** @type {const} */ ('blocked')
    if (readyProof === true) return /** @type {const} */ ('p7-ready')
    const freshProof = await fresh()
    if (!expired && freshProof === true) return /** @type {const} */ ('p7-fresh')
    return /** @type {const} */ ('blocked')
  }
  try {
    return await Promise.race([probe(), new Promise(resolve => {
      timer = setTimeout(() => {
        // An in-flight native bridge call may still settle; do not start any later probe.
        expired = true
        resolve(/** @type {const} */ ('blocked'))
      }, timeoutMs)
    })])
  } catch {
    return 'blocked'
  } finally {
    clearTimeout(timer)
  }
}

/**
 * Do not advertise a positive P7 boot result until the JS writer barrier actually reopens.
 * @param {Pick<import('./contracts').WriterAdmissionCoordinator, 'reopenAfterVerifiedReady'>} admission
 * @param {typeof resolveAndroidRecoveryBootRoute} [resolveRoute]
 */
export async function settleAndroidRecoveryBootRoute(admission, resolveRoute = resolveAndroidRecoveryBootRoute) {
  try {
    const route = await resolveRoute()
    if (route === 'legacy') return route
    if (route !== 'p7-ready' && route !== 'p7-fresh') return /** @type {const} */ ('blocked')
    const result = await admission.reopenAfterVerifiedReady(() => ({
      allowed: true, reason: route === 'p7-fresh' ? 'P7_BOOT_FRESH' : 'P7_BOOT_READY',
    }))
    if (result?.reopened === true) return route
  } catch {
    // A failed boot probe or admission call is not a usable storage route.
  }
  return /** @type {const} */ ('blocked')
}
