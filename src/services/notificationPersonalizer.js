import { refreshPersonalizedReminderContentCore } from './notificationPersonalizerCore.js'
import { refreshRoleBoundReminderContent } from './roleBoundReminderPersonalizer.js'

// The production entry has no unscoped transport fallback. Explicit injected
// ask remains a pure compatibility seam; ordinary callers never provide it.
export async function refreshPersonalizedReminderContent({
  settings, cache, data, hasApiKey, force = false, referenceDate = new Date(), ask = null
}) {
  if (ask) return refreshPersonalizedReminderContentCore({
    settings, cache, data, hasApiKey, force, referenceDate, ask
  })
  return refreshRoleBoundReminderContent({
    settings, cache, hasApiKey, force, referenceDate,
    createRuntime: async () => (await import('../application/kanataRoutedLifeCompanion.js')).createRoutedKanataLifeCompanion()
  })
}
