// @ts-check
import { assertKanataData } from '../../domain/kanataValidation.js'
import { validateArchivePage } from '../messageArchiveCore.js'

const fail = code => Object.assign(new Error(code), { code })
const need = (condition, code) => { if (!condition) throw fail(code) }
const hash = value => typeof value === 'string' && /^[a-f0-9]{64}$/.test(value)

/**
 * Consume the fixed native source session. Never accept a password, filesystem
 * path or interchangeable source receipt. Still synthetic-only and unregistered:
 * the native side must own Auth, source pins and the drained writer fence.
 * Domain/relationship/index validation remains the existing M5 validator.
 * @param {import('./kanataMigrationTypes').KanataNativeMigrationSourceOptions} options
 */
export function createKanataNativeMigrationSource({ nativeSession, assertCurrent, syntheticOnly }) {
  need(syntheticOnly === true, 'KANATA_MIGRATION_SYNTHETIC_ONLY')
  need(typeof assertCurrent === 'function' && nativeSession
    && typeof nativeSession.readHeader === 'function'
    && typeof nativeSession.readArchive === 'function'
    && typeof nativeSession.verifyAll === 'function', 'KANATA_MIGRATION_SESSION_REQUIRED')
  let fingerprint = ''
  let archiveInventory = new Map()
  const check = current => { assertCurrent(); current?.() }
  const verify = async (current = assertCurrent) => {
    check(current)
    need(fingerprint, 'KANATA_MIGRATION_SOURCE_MISSING')
    const receipt = await nativeSession.verifyAll()
    check(current)
    need(receipt?.primaryFingerprint === fingerprint && receipt.archiveCount === archiveInventory.size,
      'KANATA_MIGRATION_SOURCE_CHANGED')
  }
  return Object.freeze({
    async read() {
      assertCurrent()
      const header = await nativeSession.readHeader()
      assertCurrent()
      need(hash(header?.primaryFingerprint) && typeof header.json === 'string',
        'KANATA_MIGRATION_SOURCE_INVALID')
      need(!fingerprint || fingerprint === header.primaryFingerprint, 'KANATA_MIGRATION_SOURCE_CHANGED')
      let parsed
      try { parsed = JSON.parse(header.json) } catch { throw fail('KANATA_MIGRATION_SOURCE_INVALID') }
      const data = assertKanataData(parsed)
      need(header.dataset === data.userId && header.version === data.version, 'KANATA_MIGRATION_SOURCE_CHANGED')
      const descriptors = data.messageArchives ?? []
      const inventory = new Map(descriptors.map(page => [page.key, JSON.stringify(page)]))
      need(inventory.size === descriptors.length && header.archiveCount === descriptors.length,
        'KANATA_MIGRATION_SOURCE_CHANGED')
      if (fingerprint) {
        need(inventory.size === archiveInventory.size
          && [...inventory].every(([key, value]) => archiveInventory.get(key) === value),
        'KANATA_MIGRATION_SOURCE_CHANGED')
      }
      fingerprint = header.primaryFingerprint
      archiveInventory = inventory
      await verify()
      return { status: /** @type {const} */ ('ready'), data, fingerprint, recovered: false, hasPendingSave: false, saveError: '' }
    },
    async inspectArchives(descriptors, current) {
      check(current)
      need(descriptors.length === archiveInventory.size
        && descriptors.every(page => archiveInventory.get(page.key) === JSON.stringify(page)),
      'KANATA_MIGRATION_SOURCE_CHANGED')
      await verify(current)
    },
    async readArchive(descriptor, current) {
      check(current)
      need(archiveInventory.get(descriptor.key) === JSON.stringify(descriptor), 'KANATA_MIGRATION_SOURCE_CHANGED')
      const page = await nativeSession.readArchive(descriptor.key)
      check(current)
      need(page?.primaryFingerprint === fingerprint && page.key === descriptor.key && typeof page.json === 'string',
        'KANATA_MIGRATION_SOURCE_CHANGED')
      let parsed
      try { parsed = JSON.parse(page.json) } catch { throw fail('KANATA_MIGRATION_SOURCE_INVALID') }
      return validateArchivePage(parsed, descriptor)
    },
    verifyBeforeFinalize: verify,
  })
}
