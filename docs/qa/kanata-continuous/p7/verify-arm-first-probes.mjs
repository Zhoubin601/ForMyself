import { createHash } from 'node:crypto'
import { lstatSync, readFileSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

const records = Object.freeze([
  'ENV_AND_PROVIDERS',
  'PERF_AND_CANCEL',
  'F08_STD_VECTORS_AND_WIPE',
  'N03_LONG_FIELDS_AND_BOUNDED_MEMORY',
  'N03_BRIDGE_AND_WEBVIEW',
])
const maxCaptureBytes = 4 * 1024 * 1024

function readCapture(directory, basename) {
  const file = join(directory, basename)
  const stat = lstatSync(file)
  if (!stat.isFile() || stat.size < 1 || stat.size > maxCaptureBytes) {
    throw new Error(`Not a bounded capture file: ${basename}`)
  }
  const bytes = readFileSync(file)
  if (bytes.length !== stat.size) throw new Error(`Capture changed during read: ${basename}`)
  return {
    lines: new TextDecoder('utf-8', { fatal: true }).decode(bytes).split(/\r?\n/u),
    sha256: createHash('sha256').update(bytes).digest('hex'),
  }
}

/**
 * Checks only the raw Windows first-probe capture, never device provenance,
 * acceptance measurements, the production profile or release permission.
 */
export function verifyArmFirstProbes(directory) {
  const instrumentation = readCapture(directory, 'instrumentation.txt')
  const log = readCapture(directory, 'probe-log.txt')
  const summaries = instrumentation.lines.filter(line => /^OK \(\d+ tests?\)\s*$/u.test(line))
  if (summaries.length !== 1 || !/^OK \(4 tests\)\s*$/u.test(summaries[0])
      || instrumentation.lines.some(line => /INSTRUMENTATION_FAILED|FAILURES!!!|INSTRUMENTATION_STATUS_CODE:\s*-[12]\b/u.test(line))) {
    throw new Error('Capture does not contain one successful four-test instrumentation run')
  }

  const seen = new Set()
  for (const line of log.lines) {
    const separator = line.indexOf('=')
    if (separator < 0) continue
    const key = line.slice(0, separator)
    if (!records.includes(key)) continue
    if (seen.has(key)) throw new Error(`Repeated record; possible mixed runs: ${key}`)
    let value
    try {
      value = JSON.parse(line.slice(separator + 1))
    } catch {
      throw new Error(`Malformed record: ${key}`)
    }
    if (!value || Array.isArray(value) || typeof value !== 'object' || !Object.keys(value).length) {
      throw new Error(`Empty or non-object record: ${key}`)
    }
    seen.add(key)
  }
  for (const key of records) if (!seen.has(key)) throw new Error(`Missing record: ${key}`)
  return {
    probeCaptureComplete: true,
    releaseApproval: false,
    records,
    'instrumentation.txt': instrumentation.sha256,
    'probe-log.txt': log.sha256,
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  if (process.argv.length !== 3) {
    console.error('Usage: node verify-arm-first-probes.mjs <Windows-evidence-directory>')
    process.exitCode = 2
  } else {
    try {
      console.log(JSON.stringify(verifyArmFirstProbes(process.argv[2]), null, 2))
    } catch (error) {
      // Do not echo log content, filenames outside the capture contract, or paths.
      console.error(error instanceof Error && !('code' in error) ? error.message : 'Capture unreadable')
      process.exitCode = 1
    }
  }
}
