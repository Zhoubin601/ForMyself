import test from 'node:test'
import assert from 'node:assert/strict'
import CryptoJS from 'crypto-js'
import { STORAGE_KEYS } from '../src/platform/storage/keys.js'
import { sha256Text } from '../src/shared/crypto/sha256Text.js'
import { verifyPreviousVaultSnapshot } from '../src/features/vault/verifyPreviousVaultSnapshot.js'

const password = 'Synthetic vault snapshot password'
const encrypt = rows => CryptoJS.AES.encrypt(JSON.stringify(rows), password).toString()
function fixture() {
  const records = encrypt([{ title: 'synthetic account' }])
  const categories = encrypt(['synthetic category'])
  const stored = new Map([[STORAGE_KEYS.passwordVault, records], [STORAGE_KEYS.passwordVaultCategories, categories]])
  const mock = {
    password,
    expectedRecordsDigest: sha256Text(records),
    expectedCategoriesDigest: sha256Text(categories),
    assertCurrent: () => {},
    repository: { async get({ key }) { return { value: stored.get(key) } } },
  }
  return { mock, stored }
}

test('verifies both pinned previous vault slots without a write API', async () => {
  const { mock } = fixture()
  assert.equal(await verifyPreviousVaultSnapshot(mock), true)
})

test('refuses incorrect credential or missing slot with sealed digests', async () => {
  const { mock, stored } = fixture()
  await assert.rejects(verifyPreviousVaultSnapshot({ ...mock, password: 'synthetic incorrect' }), {
    code: 'P7_PREVIOUS_VAULT_CREDENTIAL_REJECTED',
  })
  stored.delete(STORAGE_KEYS.passwordVaultCategories)
  await assert.rejects(verifyPreviousVaultSnapshot(mock), { code: 'P7_PREVIOUS_VAULT_SNAPSHOT_CHANGED' })
})

test('refuses a changed snapshot or a revoked recovery guard before completion', async () => {
  const { mock, stored } = fixture()
  let checks = 0
  await assert.rejects(verifyPreviousVaultSnapshot({ ...mock, assertCurrent() {
    if (++checks === 2) stored.set(STORAGE_KEYS.passwordVault, encrypt([]))
  } }), { code: 'P7_PREVIOUS_VAULT_SNAPSHOT_CHANGED' })
  const clean = fixture().mock
  checks = 0
  await assert.rejects(verifyPreviousVaultSnapshot({ ...clean, assertCurrent() {
    if (++checks === 3) throw new Error('synthetic scope revoked')
  } }), /synthetic scope revoked/)
})
