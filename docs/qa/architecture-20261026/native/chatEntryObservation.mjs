// Native UI verifier only. The transient route-check panel also has
// .kanata-manager; it is not evidence of an initialized world.
export function observeNativeChatEntry(doc = document) {
  const visible = el => {
    if (!el || el.getClientRects().length === 0) return false
    const style = doc.defaultView.getComputedStyle(el)
    return style.visibility !== 'hidden' && style.visibility !== 'collapse' && style.display !== 'none'
  }
  const shown = selector => [...doc.querySelectorAll(selector)].find(visible)
  if (shown('[data-test="kanata-entry-unverified"], [data-test="kanata-p7-unavailable"]')) return 'blocked'
  if (shown('[data-test="kanata-entry-checking"]')) return false
  if (shown('.kanata-manager .kanata-sections, .kanata-chat')) return 'world'
  if (shown('.chat-composer textarea')) return 'legacy'
  const setup = shown('.kanata-setup [data-test="setup"] button')
  if (setup?.textContent.trim() === '验证并重试准备') return 'blocked'
  if (setup?.textContent.trim() === '开始准备彼方' && !setup.disabled) return 'setup'
  return false
}
