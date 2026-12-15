import { defineStore } from 'pinia'
import { getCurrentScope, onScopeDispose, ref, watch } from 'vue'
import { vaultRepository as Preferences } from './vaultRepository.js'
import { STORAGE_KEYS } from '../../platform/storage/keys.js'
import { restoreState } from '../../platform/storage/restoreState.js'
import { writerAdmission } from '../../platform/storage/writerAdmission.js'
import { sha256Text } from '../../shared/crypto/sha256Text.js'
import CryptoJS from 'crypto-js'
import {
  DEFAULT_VAULT_CATEGORY,
  getVaultCategories,
  isVaultCategoryInUse,
  normalizePasswordVaultRecords,
  normalizeVaultCategoryName
} from '../../services/passwordVaultRecords.js'

const ENCRYPTED_KEY = STORAGE_KEYS.passwordVault
const ENCRYPTED_TARGET_KEY = STORAGE_KEYS.passwordVaultTarget
const CATEGORIES_ENCRYPTED_KEY = STORAGE_KEYS.passwordVaultCategories
const CATEGORIES_TARGET_KEY = STORAGE_KEYS.passwordVaultCategoriesTarget
const LEGACY_KEY = STORAGE_KEYS.legacyPasswordVault

const decryptVaultJson = (ciphertext, password, errorCode) => {
  const bytes = CryptoJS.AES.decrypt(ciphertext, password)
  const plaintext = bytes.toString(CryptoJS.enc.Utf8)
  if (!plaintext) throw new Error(errorCode)
  return JSON.parse(plaintext)
}

const buildVaultIdentityDigest = (recordsList, categoriesList) => {
  const normalizedRecords = normalizePasswordVaultRecords(recordsList)
  const normalizedCategories = getVaultCategories(normalizedRecords, categoriesList)
  return {
    recordCount: normalizedRecords.length,
    categoryCount: normalizedCategories.length,
    stableIds: normalizedRecords.map(item => item.id),
    identityDigest: sha256Text(JSON.stringify({ records: normalizedRecords, categories: normalizedCategories })),
  }
}

export const usePasswordVaultStore = defineStore('passwordVault', () => {
  const records = ref([])
  const categories = ref(getVaultCategories())
  const isDataLoaded = ref(false)
  const encryptionPassword = ref('')
  const loadError = ref('')
  const saveError = ref('')
  const pendingSaves = new Map()
  let writes = Promise.resolve()
  const write = (options, leaseOrToken = null) => {
    let lease
    try {
      lease = writerAdmission.acquireLease({
        scope: 'vault',
        label: options?.key || 'write',
        kind: 'write',
        token: leaseOrToken,
      })
    } catch (error) {
      return Promise.reject(error)
    }
    const entry = { ...options }; pendingSaves.set(entry.key, entry)
    let operation
    try { operation = Preferences.set(entry, lease) } catch (error) { operation = Promise.reject(error) }
    const task = Promise.resolve(operation).then(() => {
      if (pendingSaves.get(entry.key) === entry) pendingSaves.delete(entry.key)
      if (!pendingSaves.size) saveError.value = ''
    }).catch(error => {
      saveError.value = '密码库尚未保存，请重试保存，成功前请勿关闭应用'
      throw error
    }).finally(() => {
      lease.release()
    })
    writes = Promise.allSettled([writes, task]).then(() => {})
    return task
  }
  const flushInternal = async (drainToken = null) => {
    await writes
    for (const entry of [...pendingSaves.values()]) await write(entry, drainToken)
    await writes
    if (pendingSaves.size) throw new Error(saveError.value)
  }
  const flush = () => flushInternal(null)
  const unregisterVaultDrain = writerAdmission.registerDrainHook('store:passwordVault', async drainToken => {
    await flushInternal(drainToken)
  })
  if (getCurrentScope()) {
    onScopeDispose(unregisterVaultDrain)
  }
  let loadRevision = 0
  let isReencrypting = false
  let changedDuringReencrypt = false

  const persistEncrypted = async (password = encryptionPassword.value, leaseOrToken = null) => {
    if (!password) return
    const encrypted = CryptoJS.AES.encrypt(JSON.stringify(records.value), password).toString()
    await write({ key: ENCRYPTED_KEY, value: encrypted }, leaseOrToken)
  }

  const persistCategoriesEncrypted = async (password = encryptionPassword.value, leaseOrToken = null) => {
    if (!password) return
    const encrypted = CryptoJS.AES.encrypt(JSON.stringify(categories.value), password).toString()
    await write({ key: CATEGORIES_ENCRYPTED_KEY, value: encrypted }, leaseOrToken)
  }

  const syncCategoriesFromRecords = () => {
    categories.value = getVaultCategories(records.value, categories.value)
  }

  const loadRecords = async (masterPassword) => {
    const revision = ++loadRevision
    if (!masterPassword) throw new Error('VAULT_PASSWORD_REQUIRED')
    isDataLoaded.value = false
    encryptionPassword.value = masterPassword || ''
    loadError.value = ''

    try {
      await flush() // Pending entries contain ciphertext only and must win over older disk snapshots.
      const [encryptedResult, categoriesResult] = await Promise.all([
        Preferences.get({ key: ENCRYPTED_KEY }),
        Preferences.get({ key: CATEGORIES_ENCRYPTED_KEY })
      ])
      if (revision !== loadRevision) return
      if (encryptedResult.value) {
        const bytes = CryptoJS.AES.decrypt(encryptedResult.value, encryptionPassword.value)
        const plaintext = bytes.toString(CryptoJS.enc.Utf8)
        if (!plaintext) throw new Error('DECRYPT_FAILED')
        const parsed = JSON.parse(plaintext)
        records.value = normalizePasswordVaultRecords(parsed)
        if (JSON.stringify(parsed) !== JSON.stringify(records.value)) await persistEncrypted()
      } else {
        const legacyResult = await Preferences.get({ key: LEGACY_KEY })
        if (revision !== loadRevision) return
        if (legacyResult.value) {
          records.value = normalizePasswordVaultRecords(JSON.parse(legacyResult.value))
          if (encryptionPassword.value) {
            await persistEncrypted()
            if (revision !== loadRevision) return
            await Preferences.remove({ key: LEGACY_KEY })
          }
        }
      }

      let savedCategories
      if (revision !== loadRevision) return
      if (categoriesResult.value) {
        const bytes = CryptoJS.AES.decrypt(categoriesResult.value, encryptionPassword.value)
        const plaintext = bytes.toString(CryptoJS.enc.Utf8)
        if (!plaintext) throw new Error('CATEGORY_DECRYPT_FAILED')
        savedCategories = JSON.parse(plaintext)
      }
      categories.value = getVaultCategories(records.value, savedCategories)
      if (!categoriesResult.value && encryptionPassword.value) await persistCategoriesEncrypted()
    } catch (error) {
      if (revision !== loadRevision) return
      console.error('读取密码库失败', error)
      loadError.value = saveError.value || '密码库解密失败，请确认主密码或恢复备份'
      records.value = []
    } finally {
      if (revision === loadRevision) isDataLoaded.value = true
    }
  }

  watch(records, async () => {
    if (isDataLoaded.value && !loadError.value && encryptionPassword.value && !restoreState.blocked && writerAdmission.isOpen()) {
      syncCategoriesFromRecords()
      if (isReencrypting) { changedDuringReencrypt = true; return }
      await persistEncrypted().catch(() => {})
    }
  }, { deep: true, flush: 'sync' })

  watch(categories, async () => {
    if (isDataLoaded.value && !loadError.value && encryptionPassword.value && !restoreState.blocked && writerAdmission.isOpen()) {
      if (isReencrypting) { changedDuringReencrypt = true; return }
      await persistCategoriesEncrypted().catch(() => {})
    }
  }, { deep: true, flush: 'sync' })

  const release = async () => {
    ++loadRevision
    isDataLoaded.value = false
    encryptionPassword.value = ''
    records.value = []
    categories.value = getVaultCategories()
    loadError.value = ''
    await flush()
  }

  const addRecord = (record) => {
    records.value.push(normalizePasswordVaultRecords([record])[0])
    syncCategoriesFromRecords()
  }

  const updateRecord = (id, record) => {
    const index = records.value.findIndex((item) => item.id === id)
    if (index !== -1) {
      records.value[index] = { ...normalizePasswordVaultRecords([record])[0], id }
      syncCategoriesFromRecords()
    }
  }

  const deleteRecord = (id) => {
    records.value = records.value.filter((item) => item.id !== id)
  }

  const replaceRecords = (data) => {
    records.value = normalizePasswordVaultRecords(data)
    syncCategoriesFromRecords()
  }

  const restoreRecords = async (data, metadata = {}) => (
    writerAdmission.withBatchLease(
      { scope: 'vault', label: 'restoreRecords' },
      async lease => {
        records.value = normalizePasswordVaultRecords(data)
        categories.value = getVaultCategories(records.value, metadata.categories)
        await Promise.all([
          persistEncrypted(encryptionPassword.value, lease),
          persistCategoriesEncrypted(encryptionPassword.value, lease),
        ])
      },
    )
  )

  const appendRecords = (data) => {
    records.value = normalizePasswordVaultRecords([...records.value, ...data])
    syncCategoriesFromRecords()
  }

  const addCategory = (value) => {
    const category = normalizeVaultCategoryName(value)
    if (!category) return { ok: false, reason: 'EMPTY' }
    if (categories.value.includes(category)) return { ok: false, reason: 'EXISTS', category }
    categories.value = [...categories.value.filter(item => item !== DEFAULT_VAULT_CATEGORY), category, DEFAULT_VAULT_CATEGORY]
    return { ok: true, category }
  }

  const deleteCategory = (value) => {
    const category = normalizeVaultCategoryName(value)
    if (category === DEFAULT_VAULT_CATEGORY) return { ok: false, reason: 'PROTECTED' }
    if (!categories.value.includes(category)) return { ok: false, reason: 'NOT_FOUND' }
    if (isVaultCategoryInUse(records.value, category)) return { ok: false, reason: 'IN_USE' }
    categories.value = categories.value.filter(item => item !== category)
    return { ok: true, category }
  }

  const toggleFavorite = (id) => {
    const record = records.value.find(item => item.id === id)
    if (record) record.favorite = !record.favorite
  }

  const reencrypt = async (newPassword) => {
    if (!isDataLoaded.value || loadError.value || !newPassword) throw new Error('VAULT_STORAGE_NOT_LOADED')
    if (isReencrypting) throw new Error('VAULT_REENCRYPT_IN_PROGRESS')
    isReencrypting = true
    try {
      await writerAdmission.withBatchLease(
        { scope: 'vault', label: 'reencrypt' },
        async lease => {
          await flushInternal(lease)
          do {
            changedDuringReencrypt = false
            const results = await Promise.allSettled([
              persistEncrypted(newPassword, lease),
              persistCategoriesEncrypted(newPassword, lease),
            ])
            const failure = results.find(result => result.status === 'rejected')
            if (failure) throw failure.reason
          } while (changedDuringReencrypt)
          encryptionPassword.value = newPassword
        },
      )
    } finally {
      isReencrypting = false
    }
  }
  const suspendPersistence = () => {
    loadError.value = '主密码修改回滚未完成，请保留应用数据并联系维护者。'
  }

  /**
   * M6-04 dual-slot Vault preparation:
   * - Encrypts records & categories with newPassword into isolated target preference slots.
   * - Independently reads back and decrypts target slots, verifying stable IDs & business field digest.
   * - Verifies previous slots remain untouched and readable with currentPassword.
   */
  const preparePasswordRotation = async ({ currentPassword, newPassword, lease = null }) => {
    if (!isDataLoaded.value || loadError.value || !newPassword || !currentPassword) {
      throw new Error('VAULT_STORAGE_NOT_LOADED')
    }
    if (isReencrypting) throw new Error('VAULT_REENCRYPT_IN_PROGRESS')
    isReencrypting = true
    try {
      return await writerAdmission.withBatchLease(
        { scope: 'vault', label: 'preparePasswordRotation', token: lease },
        async activeLease => {
          await flushInternal(activeLease)
          const expectedIdentity = buildVaultIdentityDigest(records.value, categories.value)

          // Verify previous slots are intact & readable with currentPassword when present.
          const [prevRecordsStored, prevCategoriesStored] = await Promise.all([
            Preferences.get({ key: ENCRYPTED_KEY }),
            Preferences.get({ key: CATEGORIES_ENCRYPTED_KEY }),
          ])
          if (prevRecordsStored.value) {
            const prevRecords = normalizePasswordVaultRecords(
              decryptVaultJson(prevRecordsStored.value, currentPassword, 'VAULT_PREVIOUS_DECRYPT_FAILED'),
            )
            const prevCats = prevCategoriesStored.value
              ? decryptVaultJson(prevCategoriesStored.value, currentPassword, 'VAULT_PREVIOUS_CATEGORY_DECRYPT_FAILED')
              : undefined
            const prevId = buildVaultIdentityDigest(prevRecords, prevCats)
            if (prevId.identityDigest !== expectedIdentity.identityDigest) {
              throw new Error('VAULT_PREVIOUS_IDENTITY_MISMATCH')
            }
          }

          const targetRecordsCipher = CryptoJS.AES.encrypt(JSON.stringify(records.value), newPassword).toString()
          const targetCategoriesCipher = CryptoJS.AES.encrypt(JSON.stringify(categories.value), newPassword).toString()

          await Preferences.set({ key: ENCRYPTED_TARGET_KEY, value: targetRecordsCipher }, activeLease)
          await Preferences.set({ key: CATEGORIES_TARGET_KEY, value: targetCategoriesCipher }, activeLease)

          const [readRecords, readCategories] = await Promise.all([
            Preferences.get({ key: ENCRYPTED_TARGET_KEY }),
            Preferences.get({ key: CATEGORIES_TARGET_KEY }),
          ])
          if (readRecords.value !== targetRecordsCipher || readCategories.value !== targetCategoriesCipher) {
            throw new Error('VAULT_TARGET_READBACK_MISMATCH')
          }

          const decryptedTargetRecords = normalizePasswordVaultRecords(
            decryptVaultJson(readRecords.value, newPassword, 'VAULT_TARGET_DECRYPT_FAILED'),
          )
          const decryptedTargetCategories = decryptVaultJson(
            readCategories.value,
            newPassword,
            'VAULT_TARGET_CATEGORY_DECRYPT_FAILED',
          )
          const targetIdentity = buildVaultIdentityDigest(decryptedTargetRecords, decryptedTargetCategories)
          if (targetIdentity.identityDigest !== expectedIdentity.identityDigest) {
            throw new Error('VAULT_TARGET_IDENTITY_MISMATCH')
          }

          const targetDigest = sha256Text(`${readRecords.value}\0${readCategories.value}`)
          const previousDigest = sha256Text(`${prevRecordsStored.value || ''}\0${prevCategoriesStored.value || ''}`)

          return {
            participantId: 'passwords',
            previousSlot: `${ENCRYPTED_KEY},${CATEGORIES_ENCRYPTED_KEY}`,
            targetSlot: `${ENCRYPTED_TARGET_KEY},${CATEGORIES_TARGET_KEY}`,
            previousDigest,
            targetDigest,
            metadata: {
              recordCount: expectedIdentity.recordCount,
              categoryCount: expectedIdentity.categoryCount,
              identityDigest: expectedIdentity.identityDigest,
            },
          }
        },
      )
    } finally {
      isReencrypting = false
    }
  }

  const verifyPasswordRotationTarget = async ({ newPassword, slot }) => {
    const [readRecords, readCategories] = await Promise.all([
      Preferences.get({ key: ENCRYPTED_TARGET_KEY }),
      Preferences.get({ key: CATEGORIES_TARGET_KEY }),
    ])
    if (!readRecords.value || !readCategories.value) {
      throw new Error('VAULT_TARGET_MISSING')
    }
    if (slot?.targetDigest && sha256Text(`${readRecords.value}\0${readCategories.value}`) !== slot.targetDigest) {
      throw new Error('VAULT_TARGET_DIGEST_MISMATCH')
    }
    const decryptedRecords = normalizePasswordVaultRecords(
      decryptVaultJson(readRecords.value, newPassword, 'VAULT_TARGET_DECRYPT_FAILED'),
    )
    const decryptedCategories = decryptVaultJson(
      readCategories.value,
      newPassword,
      'VAULT_TARGET_CATEGORY_DECRYPT_FAILED',
    )
    const targetIdentity = buildVaultIdentityDigest(decryptedRecords, decryptedCategories)
    if (slot?.metadata?.identityDigest && targetIdentity.identityDigest !== slot.metadata.identityDigest) {
      throw new Error('VAULT_TARGET_IDENTITY_MISMATCH')
    }
  }

  /** Post-DECISION(target) idempotent promotion (works both in-session and after cold start). */
  const commitPasswordRotation = async ({ newPassword, slot = null, lease = null, p7Target = null }) => (
    writerAdmission.withBatchLease(
      { scope: 'vault', label: 'commitPasswordRotation', token: lease },
      async activeLease => {
        // A decided P7 target binds both persisted ciphertexts, even after cleanup.
        const strict = p7Target !== null
        const digest = strict ? p7Target?.targetDigest : null
        if (strict && (typeof p7Target?.transactionId !== 'string' || !/^[A-Za-z0-9_-]{1,128}$/.test(p7Target.transactionId)
          || typeof digest !== 'string' || !/^[a-f0-9]{64}$/.test(digest)
          || slot?.participantId !== 'passwords' || slot.targetDigest !== digest)) {
          throw new Error('P7_VAULT_TARGET_BINDING_REQUIRED')
        }
        const [targetRecords, targetCategories] = await Promise.all([
          Preferences.get({ key: ENCRYPTED_TARGET_KEY }),
          Preferences.get({ key: CATEGORIES_TARGET_KEY }),
        ])
        let recCipher = targetRecords.value
        let catCipher = targetCategories.value

        if (!recCipher || !catCipher) {
          // Idempotent recovery: primary slots may already hold the verified target ciphertexts.
          const [primaryRec, primaryCat] = await Promise.all([
            Preferences.get({ key: ENCRYPTED_KEY }),
            Preferences.get({ key: CATEGORIES_ENCRYPTED_KEY }),
          ])
          if (primaryRec.value && primaryCat.value) {
            if (strict && sha256Text(`${primaryRec.value}\0${primaryCat.value}`) !== digest) {
              throw new Error('P7_VAULT_ACTIVE_BINDING_MISMATCH')
            }
            const pRec = normalizePasswordVaultRecords(
              decryptVaultJson(primaryRec.value, newPassword, 'VAULT_ACTIVE_TARGET_DECRYPT_FAILED'),
            )
            const pCat = decryptVaultJson(primaryCat.value, newPassword, 'VAULT_ACTIVE_TARGET_CAT_DECRYPT_FAILED')
            const pId = buildVaultIdentityDigest(pRec, pCat)
            if (slot?.metadata?.identityDigest && pId.identityDigest !== slot.metadata.identityDigest) {
              throw new Error('VAULT_ACTIVE_TARGET_IDENTITY_MISMATCH')
            }
            if (isDataLoaded.value) encryptionPassword.value = newPassword
            return { committed: true, alreadyActive: true }
          }
          throw new Error('VAULT_TARGET_MISSING')
        }

        const expectedDigest = strict ? digest : slot?.targetDigest
        if (expectedDigest && sha256Text(`${recCipher}\0${catCipher}`) !== expectedDigest) {
          throw new Error('VAULT_TARGET_DIGEST_MISMATCH')
        }
        const verifiedRec = normalizePasswordVaultRecords(
          decryptVaultJson(recCipher, newPassword, 'VAULT_TARGET_DECRYPT_FAILED'),
        )
        const verifiedCat = decryptVaultJson(catCipher, newPassword, 'VAULT_TARGET_CATEGORY_DECRYPT_FAILED')
        const targetId = buildVaultIdentityDigest(verifiedRec, verifiedCat)
        if (slot?.metadata?.identityDigest && targetId.identityDigest !== slot.metadata.identityDigest) {
          throw new Error('VAULT_TARGET_IDENTITY_MISMATCH')
        }

        await Preferences.set({ key: ENCRYPTED_KEY, value: recCipher }, activeLease)
        await Preferences.set({ key: CATEGORIES_ENCRYPTED_KEY, value: catCipher }, activeLease)

        const [readBackRec, readBackCat] = await Promise.all([
          Preferences.get({ key: ENCRYPTED_KEY }),
          Preferences.get({ key: CATEGORIES_ENCRYPTED_KEY }),
        ])
        if (readBackRec.value !== recCipher || readBackCat.value !== catCipher) {
          throw new Error('VAULT_ACTIVE_PROMOTION_READBACK_MISMATCH')
        }
        if (isDataLoaded.value) {
          records.value = verifiedRec
          categories.value = getVaultCategories(verifiedRec, verifiedCat)
          encryptionPassword.value = newPassword
        }
        return { committed: true, recordCount: targetId.recordCount }
      },
    )
  )

  const verifyActivePasswordRotationTarget = async ({ newPassword, slot = null }) => {
    const [primaryRec, primaryCat] = await Promise.all([
      Preferences.get({ key: ENCRYPTED_KEY }),
      Preferences.get({ key: CATEGORIES_ENCRYPTED_KEY }),
    ])
    if (!primaryRec.value || !primaryCat.value) {
      throw new Error('VAULT_ACTIVE_MISSING')
    }
    const decryptedRec = normalizePasswordVaultRecords(
      decryptVaultJson(primaryRec.value, newPassword, 'VAULT_ACTIVE_DECRYPT_FAILED'),
    )
    const decryptedCat = decryptVaultJson(primaryCat.value, newPassword, 'VAULT_ACTIVE_CAT_DECRYPT_FAILED')
    const actualId = buildVaultIdentityDigest(decryptedRec, decryptedCat)
    if (slot?.metadata?.identityDigest && actualId.identityDigest !== slot.metadata.identityDigest) {
      throw new Error('VAULT_ACTIVE_IDENTITY_MISMATCH')
    }
  }

  /**
   * Pre-DECISION rollback: verify previous primary slots remain readable with currentPassword.
   * Preserves target slots intact until FINALIZED(previous) cleanup so ROLLBACK_FAILED retains dual-slot materials.
   */
  const rollbackPasswordRotation = async ({ currentPassword, slot = null, lease = null }) => (
    writerAdmission.withBatchLease(
      { scope: 'vault', label: 'rollbackPasswordRotation', token: lease },
      async () => {
        const [primaryRec, primaryCat] = await Promise.all([
          Preferences.get({ key: ENCRYPTED_KEY }),
          Preferences.get({ key: CATEGORIES_ENCRYPTED_KEY }),
        ])
        if (primaryRec.value) {
          const prevRec = normalizePasswordVaultRecords(
            decryptVaultJson(primaryRec.value, currentPassword, 'VAULT_PREVIOUS_DECRYPT_FAILED'),
          )
          const prevCat = primaryCat.value
            ? decryptVaultJson(primaryCat.value, currentPassword, 'VAULT_PREVIOUS_CATEGORY_DECRYPT_FAILED')
            : undefined
          const prevId = buildVaultIdentityDigest(prevRec, prevCat)
          if (slot?.metadata?.identityDigest && prevId.identityDigest !== slot.metadata.identityDigest) {
            throw new Error('VAULT_PREVIOUS_IDENTITY_MISMATCH')
          }
        }
      },
    )
  )

  /** Post-FINALIZED idempotent cleanup of target staging preference slots. */
  const cleanupPasswordRotation = async ({ lease = null } = {}) => (
    writerAdmission.withBatchLease(
      { scope: 'vault', label: 'cleanupPasswordRotation', token: lease },
      async activeLease => {
        await Preferences.remove({ key: ENCRYPTED_TARGET_KEY }, activeLease)
        await Preferences.remove({ key: CATEGORIES_TARGET_KEY }, activeLease)
      },
    )
  )

  return {
    saveError, flush,
    records,
    release,
    categories,
    isDataLoaded,
    loadError,
    loadRecords,
    addRecord,
    updateRecord,
    deleteRecord,
    replaceRecords,
    restoreRecords,
    appendRecords,
    addCategory,
    deleteCategory,
    toggleFavorite,
    reencrypt,
    preparePasswordRotation,
    verifyPasswordRotationTarget,
    commitPasswordRotation,
    verifyActivePasswordRotationTarget,
    rollbackPasswordRotation,
    cleanupPasswordRotation,
    suspendPersistence
  }
})
