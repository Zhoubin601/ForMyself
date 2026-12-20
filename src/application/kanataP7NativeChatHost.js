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

/**
 * Observe an injected Capacitor App lifecycle without trusting a saved foreground
 * value. A transition received while requesting initial state wins over that
 * older snapshot. This does not enable any native storage route.
 * @param {Pick<ReturnType<typeof bindKanataP7NativeChatHost>, 'setForeground'>} host
 * @param {Pick<typeof import('@capacitor/app').App, 'addListener' | 'getState'>} app
 */
export function observeKanataP7NativeChatActivity(host, app) {
  let disposed = false
  let subscribed = false
  /** @type {boolean | undefined} */
  let lastTransition
  /** @type {import('@capacitor/core').PluginListenerHandle | undefined} */
  let listener
  host.setForeground(false)

  void (async () => {
    try {
      listener = await app.addListener('appStateChange', ({ isActive }) => {
        if (disposed) return
        lastTransition = isActive === true
        if (subscribed) host.setForeground(lastTransition)
      })
      if (disposed) {
        await listener.remove()
        return
      }
      subscribed = true
      if (lastTransition !== undefined) {
        host.setForeground(lastTransition)
        return
      }
      const initial = await app.getState()
      if (!disposed && lastTransition === undefined) host.setForeground(initial.isActive === true)
    } catch {
      if (!disposed && lastTransition === undefined) host.setForeground(false)
    }
  })()

  return () => {
    if (disposed) return
    disposed = true
    host.setForeground(false)
    if (subscribed && listener) void listener.remove().catch(() => {})
  }
}
