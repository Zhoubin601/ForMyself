const pattern = /^(20\d{2}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}) ([+-]\d{4})$/
const reasons = { 1: 'EXIT_SELF', 2: 'SIGNALED', 3: 'LOW_MEMORY', 4: 'CRASH', 5: 'CRASH_NATIVE',
  6: 'ANR', 10: 'USER_REQUESTED', 11: 'USER_STOPPED', 12: 'DEPENDENCY_DIED' }
const pkg = 'com.yubin.formyself.p7qa'

function localTime(text) {
  const iso = text.replace(' ', 'T') + 'Z'
  const ms = Date.parse(iso)
  return Number.isFinite(ms) && new Date(ms).toISOString() === iso ? ms : NaN
}

// The Android 14 system records a stable-provider dependency this way.
// Project only a fixed category; never retain the component, process, or raw dump.
const providerDescription = /^ *importance=[0-9]+ pss=[^\r\n]*? description=depends on provider ([A-Za-z0-9_.]+)\/[A-Za-z0-9_.$]+ in dying proc (?:[A-Za-z0-9_.:]+|\?\?) \(adj (?:-?[0-9]+|\?\?)\) state=(?:empty|[0-9]+ bytes) trace=[^\r\n]*$/m
const providerKinds = new Map([
  ['com.google.android.webview', 'WEBVIEW'], ['com.android.webview', 'WEBVIEW'],
  ['com.android.chrome', 'CHROME'],
  ['com.google.android.gms', 'PLAY_SERVICES'], ['com.google.android.gsf', 'GOOGLE_SERVICES'],
  ['com.android.providers.media', 'MEDIA'], ['com.google.android.providers.media.module', 'MEDIA'],
  ['com.android.providers.media.module', 'MEDIA'], ['com.android.documentsui', 'DOCUMENTS'],
  ['com.google.android.documentsui', 'DOCUMENTS'],
])

function reasonFor(block, code) {
  if (code !== 12) return reasons[code] ?? 'UNKNOWN'
  const match = providerDescription.exec(block)
  if (!match) return 'DEPENDENCY_DIED'
  return 'DEPENDENCY_DIED_PROVIDER_' + (providerKinds.get(match[1]) ?? 'OTHER')
}

export function classifyP7ExitInfo(dump, pid, start, stop, elapsed) {
  const a = pattern.exec(start ?? '')
  const b = pattern.exec(stop ?? '')
  if (!a || !b || a[2] !== b[2] || !/^[1-9]\d*$/.test(pid ?? '') || !Number.isFinite(elapsed)) return 'UNKNOWN'
  const from = localTime(a[1])
  const to = localTime(b[1])
  if (!(to >= from) || elapsed < 0 || elapsed > 300_000 || Math.abs(to - from - elapsed) > 1500) return 'UNKNOWN'
  const matches = []
  for (const block of dump.split(/^\s*ApplicationExitInfo #\d+:\s*$/m).slice(1)) {
    const row = /^\s*timestamp=(20\d{2}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}) pid=(\d+)\b/m.exec(block)
    const process = /^\s*process=(\S+) reason=(\d+)\b/m.exec(block)
    if (row?.[2] !== pid || process?.[1] !== pkg) continue
    const time = localTime(row[1])
    if (time >= from && time <= to) matches.push(reasonFor(block, Number(process[2])))
  }
  return matches.length === 1 ? matches[0] : 'UNKNOWN'
}
