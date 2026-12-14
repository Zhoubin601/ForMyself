// @ts-check
import { registerPlugin } from '@capacitor/core'
import { isExactKanataP7Identity } from './kanataP7ProtectedChatRuntime.js'
import { resolveKanataChatEntryIdentity } from '../platform/runtime/kanataEntryIdentity.js'

const capability = /** @type {{handshake(input: {nonce: string}): Promise<Record<string, unknown>>}} */ (
  registerPlugin('KanataRuntimeCapability')
)

/** @returns {Promise<boolean>} */
async function probeReady() {
  const nonce = 'p7-boot-' + crypto.randomUUID()
  const reply = await capability.handshake({ nonce })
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
 * }} [options]
 * @returns {Promise<'legacy' | 'p7-ready' | 'p7-fresh' | 'blocked'>}
 */
export async function resolveAndroidRecoveryBootRoute({
  resolveIdentity = resolveKanataChatEntryIdentity, ready = probeReady, fresh = probeFresh, timeoutMs = 3000,
} = {}) {
  /** @type {ReturnType<typeof setTimeout> | undefined} */
  let timer
  const probe = async () => {
    const raw = await resolveIdentity()
    if (raw && typeof raw === 'object' && 'platform' in raw && raw.platform === 'android'
        && 'status' in raw && raw.status === 'legacy' && 'isP7Qa' in raw && raw.isP7Qa === false
        && 'packageId' in raw && typeof raw.packageId === 'string'
        && raw.packageId !== 'com.yubin.formyself.p7qa'
        && /^[a-zA-Z0-9_]+(\.[a-zA-Z0-9_]+)+$/.test(raw.packageId)) return /** @type {const} */ ('legacy')
    if (!isExactKanataP7Identity(raw)) return /** @type {const} */ ('blocked')
    if (await ready() === true) return /** @type {const} */ ('p7-ready')
    if (await fresh() === true) return /** @type {const} */ ('p7-fresh')
    return /** @type {const} */ ('blocked')
  }
  try {
    return await Promise.race([probe(), new Promise(resolve => {
      timer = setTimeout(() => resolve(/** @type {const} */ ('blocked')), timeoutMs)
    })])
  } catch {
    return 'blocked'
  } finally {
    clearTimeout(timer)
  }
}
