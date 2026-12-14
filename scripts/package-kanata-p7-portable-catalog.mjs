import { createHash } from 'node:crypto'
import { mkdir, readFile, readdir, writeFile } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { KANATA_SCHEMA_005_FINGERPRINT, encodeSchema005CanonicalSequence } from '../src/features/chat/backup/portable/catalog.js'
import { KANATA_SCHEMA_MIGRATIONS } from '../src/features/chat/storage/sqlite/kanataSchema.js'

export const P7_PORTABLE_CATALOG_ASSET = 'kanata-portable-catalog-v1.json'
const REVIEWED_CATALOG = new URL('../docs/qa/kanata-sqlite-m6/portable/' + P7_PORTABLE_CATALOG_ASSET, import.meta.url)
// Pins the complete reviewed catalog, including table metadata and install order,
// not merely the portable wire-format schema fingerprint.
const REVIEWED_CATALOG_DIGEST = 'cb3b601240d7c0deb7aaa10b44b8012d68ffd2dd76811de9582fd85da2ae7871'
const sha256 = value => createHash('sha256').update(value).digest('hex')

export function verifyP7PortableCatalog(source) {
  const normalized = source.replace(/\r\n/g, '\n')
  if (sha256(normalized) !== REVIEWED_CATALOG_DIGEST) {
    throw new Error('KANATA_P7_PORTABLE_CATALOG_BYTES_CHANGED')
  }
  const currentFingerprint = sha256(encodeSchema005CanonicalSequence(KANATA_SCHEMA_MIGRATIONS))
  const catalog = JSON.parse(normalized)
  if (currentFingerprint !== KANATA_SCHEMA_005_FINGERPRINT
      || catalog.schemaFingerprint !== currentFingerprint) {
    throw new Error('KANATA_P7_PORTABLE_CATALOG_SCHEMA_CHANGED')
  }
  return normalized
}

export async function packageP7PortableCatalog(output) {
  const asset = verifyP7PortableCatalog(await readFile(REVIEWED_CATALOG, 'utf8'))
  await mkdir(output, { recursive: true })
  const files = await readdir(output, { withFileTypes: true })
  if (files.some(file => file.name !== P7_PORTABLE_CATALOG_ASSET || !file.isFile())) {
    throw new Error('KANATA_P7_PORTABLE_ASSET_MUST_BE_CATALOG_ONLY')
  }
  await writeFile(join(output, P7_PORTABLE_CATALOG_ASSET), asset, 'utf8')
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  if (process.argv.length !== 3 || !process.argv[2]) {
    throw new Error('P7 portable catalog output directory required')
  }
  await packageP7PortableCatalog(process.argv[2])
}
