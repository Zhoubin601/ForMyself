import CryptoJS from 'crypto-js'
import { STORAGE_KEYS } from '../../platform/storage/keys.js'
import { sha256Text } from '../../shared/crypto/sha256Text.js'
import { vaultRepository } from './vaultRepository.js'

const digestPattern = /^[a-f0-9]{64}$/
const fail = code => Object.assign(new Error(code), { code })

function verifySlot(value, digest, password) {
  if (typeof value !== 'string' || !value || sha256Text(value) !== digest) {
    throw fail('P7_PREVIOUS_VAULT_SNAPSHOT_CHANGED')
  }
  try {
    const plaintext = CryptoJS.AES.decrypt(value, password).toString(CryptoJS.enc.Utf8)
    if (!Array.isArray(JSON.parse(plaintext))) throw new Error()
  } catch {
    throw fail('P7_PREVIOUS_VAULT_CREDENTIAL_REJECTED')
  }
}

/**
 * Read-only replay precondition. The caller must supply digests from an already
 * authenticated, frozen decision and a guard over that exact recovery scope.
 * This function issues no approval, receipt, capability or write lease.
 */
export async function verifyPreviousVaultSnapshot({
  password, expectedRecordsDigest, expectedCategoriesDigest, assertCurrent, repository = vaultRepository,
}) {
  if (typeof password !== 'string' || !password || typeof assertCurrent !== 'function'
      || typeof expectedRecordsDigest !== 'string' || !digestPattern.test(expectedRecordsDigest)
      || typeof expectedCategoriesDigest !== 'string' || !digestPattern.test(expectedCategoriesDigest)) {
    throw fail('P7_PREVIOUS_VAULT_BINDING_REQUIRED')
  }
  const readBoth = () => Promise.all([
    repository.get({ key: STORAGE_KEYS.passwordVault }),
    repository.get({ key: STORAGE_KEYS.passwordVaultCategories }),
  ])
  await assertCurrent()
  const [records, categories] = await readBoth()
  await assertCurrent()
  verifySlot(records?.value, expectedRecordsDigest, password)
  verifySlot(categories?.value, expectedCategoriesDigest, password)
  const [recheckedRecords, recheckedCategories] = await readBoth()
  await assertCurrent()
  if (records.value !== recheckedRecords?.value || categories.value !== recheckedCategories?.value) {
    throw fail('P7_PREVIOUS_VAULT_SNAPSHOT_CHANGED')
  }
  return true
}
