// @ts-check
import { verifyP7ActiveCredential } from './kanataP7ActiveCredential.js'
import { preflightP7PortableExport } from './kanataP7PortableExportPreflight.js'

/** @param {string} reason */
const rejected = reason => Object.assign(new Error('P7_KPB1_EXPORT_READINESS_REJECTED'), {
  code: 'P7_KPB1_EXPORT_READINESS_REJECTED', reason,
})

/**
 * Read-only composition for a future P7 backup entry point; no registration, UI,
 * file selection, writer gate, or stream. A positive result is not authorization
 * for export. Native must verify live ownership and consume fresh credential proof
 * under the writer gate while comparing generation/epoch and pinning the snapshot.
 * @param {Omit<Parameters<typeof preflightP7PortableExport>[0], 'nativeBridge'> & {
 *   exportBridge: unknown,
 *   credentialBridge: Parameters<typeof verifyP7ActiveCredential>[0]['bridge'],
 *   binding: Parameters<typeof verifyP7ActiveCredential>[0]['binding'],
 *   password: string,
 * }} options
 */
export async function verifyP7PortableExportReadiness({
  exportBridge, credentialBridge, binding, password,
  bridgeName, isNativePluginAvailable, assertCurrent, resolveIdentity, createNonce, timeoutMs,
}) {
  try {
    if (!binding || binding.purpose !== 'backup-export') throw rejected('EXPORT_PURPOSE_REQUIRED')
    const expected = Object.freeze({ ...binding })
    const checkHead = () => preflightP7PortableExport({
      nativeBridge: exportBridge, bridgeName, isNativePluginAvailable, assertCurrent, resolveIdentity, createNonce, timeoutMs,
    })
    /** @param {Awaited<ReturnType<typeof preflightP7PortableExport>>} head */
    const matches = head => Number.isSafeInteger(expected.authoritativeEpoch) && expected.authoritativeEpoch >= 0
      && head.authoritativeHeadEpoch === String(expected.authoritativeEpoch)
      && head.activeGenerationId === expected.generationId
    const head = await checkHead()
    if (!matches(head)) throw rejected('CREDENTIAL_HEAD_MISMATCH')
    const pending = verifyP7ActiveCredential({
      bridge: credentialBridge, binding: expected, password, assertCurrent, resolveIdentity, createNonce,
    })
    password = ''
    await pending
    if (!matches(await checkHead())) throw rejected('HEAD_CHANGED_DURING_CREDENTIAL_CHECK')
    return Object.freeze({ credentialVerified: true, ...head })
  } finally {
    password = ''
  }
}
