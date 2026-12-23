import { mkdir, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { createHash } from 'node:crypto'
import { kanataSqliteFixture } from '../tests/helpers/kanataSqliteFixture.js'
import { encryptedFixture } from '../docs/qa/kanata-sqlite-m5/fixture.mjs'
import { decryptPassphraseAes, encryptPassphraseAes } from '../src/shared/crypto/passphraseAes.js'
import { KANATA_DATA_PATH } from '../src/features/chat/storage/kanataRepository.js'

const output = process.argv[2]
if (!output) throw Error('P7_LEGACY_MIGRATION_FIXTURE_OUTPUT_REQUIRED')
const password = '字🙂-test-only'
const hash = bytes => createHash('sha256').update(bytes, 'utf8').digest('hex')
const { legacy } = await encryptedFixture(kanataSqliteFixture(), 55, password)
try {
  const primary = legacy.files.get(KANATA_DATA_PATH)
  const data = JSON.parse(decryptPassphraseAes(primary, password))
  const archivePages = data.messageArchives.map(descriptor => {
    const wire = legacy.files.get('formyself/kanata-pages-v1/' + descriptor.key + '.enc')
    if (hash(wire) !== descriptor.key || wire.length !== descriptor.bytes) throw Error('P7_FIXTURE_ARCHIVE_MISMATCH')
    return { key: descriptor.key, wire, plaintextHash: hash(decryptPassphraseAes(wire, password)) }
  })
  const headerHash = hash(decryptPassphraseAes(primary, password))
  const expectedArchives = data.messageArchives.reduce((total, page) => total + page.messages.length, 0)
  const wrongDescriptor = structuredClone(data)
  wrongDescriptor.messageArchives[0].messages[0].revision++
  const duplicateDescriptor = structuredClone(data)
  duplicateDescriptor.messageArchives.push(duplicateDescriptor.messageArchives[0])
  await mkdir(output, { recursive: true })
  await writeFile(join(output, 'kanata-p7-legacy-migration-v1.json'), JSON.stringify({
    format: 'kanata-p7-legacy-migration-v1',
    primary,
    primaryHash: hash(primary),
    headerHash,
    dataset: data.userId,
    version: data.version,
    active: data.messages.length,
    archived: expectedArchives,
    archivePages,
    wrongDescriptor: encryptPassphraseAes(JSON.stringify(wrongDescriptor), password),
    duplicateDescriptor: encryptPassphraseAes(JSON.stringify(duplicateDescriptor), password),
  }) + '\n', 'utf8')
} finally {
  await legacy.release()
}
