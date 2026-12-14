// Non-invasive observation of an already selected synthetic emulator WebView.
// The caller never exports the port, PID, target ID, URLs, processes or raw CDP replies.
export function singleLocalPageTarget(items, appHost) {
  if (!Array.isArray(items)) return null
  const locals = items.filter(item => item?.type === 'page' && appHost(item.url))
  return locals.length === 1 && /^[\w-]{1,128}$/.test(locals[0].id ?? '')
    ? locals[0].id : null
}

export function summarizeTransport({ state, pidNow, sockets, forwards, serial, pid, port, targets, initialTarget, version, events }) {
  const socket = 'webview_devtools_remote_' + pid
  return {
    adbConnected: state === null ? null : state === 'device',
    hostPidStillCurrent: pidNow === null ? null : pidNow === pid,
    hostSocketStillListed: sockets === null ? null : sockets.split('\n').some(line => line.trim().endsWith('@' + socket)),
    forwardStillListed: forwards === null ? null : forwards.split('\n')
      .some(line => line.trim().split(/\s+/).join(' ') === serial + ' tcp:' + port + ' localabstract:' + socket),
    cdpVersionResponded: version,
    cdpTargetListResponded: Array.isArray(targets),
    originalSingleTargetStillListed: !initialTarget || !Array.isArray(targets)
      ? null : targets.some(item => item?.id === initialTarget),
    events: events.slice(0, 12).filter(item =>
      ['browser-disconnected', 'page-closed', 'page-crashed', 'main-frame-navigated'].includes(item)),
  }
}

export async function readDevtoolsJson(port, endpoint) {
  if (!/^\d{1,5}$/.test(port) || +port < 1 || +port > 65535 || !['version', 'list'].includes(endpoint)) return null
  try {
    const response = await fetch('http://127.0.0.1:' + port + '/json/' + endpoint, {
      redirect: 'error',
      signal: AbortSignal.timeout(1800),
    })
    if (!response.ok || !response.body) return null
    const reader = response.body.getReader()
    const chunks = []
    let bytes = 0
    try {
      for (;;) {
        const chunk = await reader.read()
        if (chunk.done) break
        bytes += chunk.value.length
        if (bytes > 65536) return null
        chunks.push(chunk.value)
      }
      return JSON.parse(Buffer.concat(chunks, bytes).toString('utf-8'))
    } finally {
      void reader.cancel().catch(() => {})
    }
  } catch {
    return null
  }
}
