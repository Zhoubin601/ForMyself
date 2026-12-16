// @ts-check

/**
 * Only re-observe the read-only capability after its local deadline expires.
 * A negative answer is authoritative and must not be retried here.
 * @template T
 * @param {() => Promise<T>} observe
 * @returns {Promise<T>}
 */
export async function retryP7ReadOnlyHandshake(observe) {
  try {
    return await observe()
  } catch (error) {
    if (!error || typeof error !== 'object' || !('code' in error) || error.code !== 'P7_HANDSHAKE_TIMEOUT') {
      throw error
    }
    return observe()
  }
}
