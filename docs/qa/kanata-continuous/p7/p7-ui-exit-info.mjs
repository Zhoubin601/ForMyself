const pattern = /^(20\d{2}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}) ([+-]\d{4})$/
const reasons = { 1: 'EXIT_SELF', 2: 'SIGNALED', 3: 'LOW_MEMORY', 4: 'CRASH', 5: 'CRASH_NATIVE',
  6: 'ANR', 10: 'USER_REQUESTED', 11: 'USER_STOPPED', 12: 'DEPENDENCY_DIED' }
const pkg = 'com.yubin.formyself.p7qa'

function localTime(text) {
  const iso = text.replace(' ', 'T') + 'Z'
  const ms = Date.parse(iso)
  return Number.isFinite(ms) && new Date(ms).toISOString() === iso ? ms : NaN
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
    if (time >= from && time <= to) matches.push(reasons[Number(process[2])] ?? 'UNKNOWN')
  }
  return matches.length === 1 ? matches[0] : 'UNKNOWN'
}
