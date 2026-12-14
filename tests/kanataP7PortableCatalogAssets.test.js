import assert from 'node:assert/strict'
import { mkdtemp, readFile, readdir, rmdir, unlink, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import { packageP7PortableCatalog, verifyP7PortableCatalog, P7_PORTABLE_CATALOG_ASSET } from '../scripts/package-kanata-p7-portable-catalog.mjs'
import { KANATA_SCHEMA_005_FINGERPRINT } from '../src/features/chat/backup/portable/catalog.js'

const source = new URL('../docs/qa/kanata-sqlite-m6/portable/' + P7_PORTABLE_CATALOG_ASSET, import.meta.url)

async function withOutput(t, fn) {
  const output = await mkdtemp(join(tmpdir(), 'kanata-p7-portable-catalog-'))
  t.after(async () => {
    for (const file of [P7_PORTABLE_CATALOG_ASSET, 'node_interop_populated.kpb1']) {
      try { await unlink(join(output, file)) } catch (error) { if (error.code !== 'ENOENT') throw error }
    }
    await rmdir(output)
  })
  return fn(output)
}

test('P7 packages just the canonical KPB1 catalog with the 45 + 5 verifier contract', async t => {
  await withOutput(t, async output => {
    await packageP7PortableCatalog(output)
    const raw = await readFile(source, 'utf8')
    const actual = await readFile(join(output, P7_PORTABLE_CATALOG_ASSET), 'utf8')
    assert.equal(actual, raw.replace(/\r\n/g, '\n'))
    assert.equal(verifyP7PortableCatalog(actual.replace(/\n/g, '\r\n')), actual)
    assert.deepEqual(await readdir(output), [P7_PORTABLE_CATALOG_ASSET])
    const catalog = JSON.parse(actual)
    assert.equal(catalog.schemaFingerprint, KANATA_SCHEMA_005_FINGERPRINT)
    assert.equal(catalog.tables.filter(table => table.category === 'business').length, 45)
    assert.equal(catalog.tables.filter(table => table.category === 'derived').length, 5)
    assert.equal(catalog.tables.filter(table => table.category === 'runtime').length, 3)
    assert.equal(catalog.migrations.length, 5)
  })
})

test('P7 rejects catalog tampering even when the declared schema fingerprint still matches', async () => {
  const raw = await readFile(source, 'utf8')
  const tampered = raw.replace('"dataset_metadata",', '"invented_table",')
  assert.throws(() => verifyP7PortableCatalog(tampered), /KANATA_P7_PORTABLE_CATALOG_BYTES_CHANGED/)
})

test('P7 refuses to package into a directory with a fixture instead of deleting or shipping it', async t => {
  await withOutput(t, async output => {
    const fake = join(output, 'node_interop_populated.kpb1')
    await writeFile(fake, 'host sentinel')
    await assert.rejects(packageP7PortableCatalog(output), /KANATA_P7_PORTABLE_ASSET_MUST_BE_CATALOG_ONLY/)
    assert.deepEqual(await readdir(output), ['node_interop_populated.kpb1'])
    assert.equal(await readFile(fake, 'utf8'), 'host sentinel')
  })
})
