// @ts-check
import { watch } from 'vue'
import { createKanataP7NativeChatSession } from './kanataP7NativeChatSession.js'

/**
 * Renderer lifecycle for an injected native chat transport. No bridge is
 * registered here. The native worker still owns authentication and admission.
 * @param {{
 *   transport: Parameters<typeof createKanataP7NativeChatSession>[0],
 *   auth: { isLocked: boolean, sessionRevision: number },
 *   recovery: { blocked: boolean, busy: boolean },
 * }} input
 */
export function bindKanataP7NativeChatHost({ transport, auth, recovery }) {
  const session = createKanataP7NativeChatSession(transport)
  let foreground = false
  let disposed = false
  const canAdopt = () => foreground && auth.isLocked === false
    && recovery.blocked === false && recovery.busy === false
    && Number.isSafeInteger(auth.sessionRevision) && auth.sessionRevision >= 0

  function refresh() {
    // Even when an Auth revision changes from one usable revision to another,
    // the previous receipt and any replies in flight must become unusable.
    session.suspend()
    if (!disposed && canAdopt()) session.resume()
  }

  const stop = watch(
    () => [auth.isLocked, auth.sessionRevision, recovery.blocked, recovery.busy],
    refresh, { flush: 'sync' },
  )

  return Object.freeze({
    /** @param {boolean} active */
    setForeground(active) {
      if (disposed || foreground === (active === true)) return
      foreground = active === true
      refresh()
    },
    adopt: session.adopt,
    execute: session.execute,
    dispose() {
      if (disposed) return
      disposed = true
      stop()
      session.dispose()
    },
  })
}
