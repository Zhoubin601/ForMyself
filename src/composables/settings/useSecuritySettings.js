import { Capacitor, registerPlugin } from '@capacitor/core'
import { onBeforeUnmount, ref, watch } from 'vue'
import { useAuthStore } from '../../stores/auth'
import { useSettingsStore } from '../../stores/settings.js'
import { useProtectedAccessStore } from '../../stores/protectedAccess.js'
import { appAlert, appToast } from '../../services/uiFeedback'
import { changeMasterPasswordTransaction } from '../../services/masterPasswordChange.js'
import { beginNativeSettingsRotation, NATIVE_RUNTIME_CAPABILITY_PLUGIN, NATIVE_SETTINGS_ROTATION_PLUGIN, resolveSettingsRotationRoute, SETTINGS_ROTATION_ROUTE } from '../../application/kanataP7SettingsRotation.js'
import { resolveKanataChatEntryIdentity } from '../../platform/runtime/kanataEntryIdentity.js'
import { getSharedMasterPasswordRotationCoordinator } from '../../application/masterPasswordRotationCoordinator.js'

const nativeRotation = registerPlugin(NATIVE_SETTINGS_ROTATION_PLUGIN)
const nativeCapability = registerPlugin(NATIVE_RUNTIME_CAPABILITY_PLUGIN)

export function useSecuritySettings() {

  const authStore = useAuthStore()
  const settingsStore = useSettingsStore()
  const protectedAccess = useProtectedAccessStore()
  const isUpdatingEntryVerification = ref(false)
  const updateEntryVerification = async event => {
    const requested = event.target.checked
    event.target.checked = settingsStore.requireAppUnlock
    if (isUpdatingEntryVerification.value) return
    isUpdatingEntryVerification.value = true
    try {
      if (!requested && !await protectedAccess.authenticate({ force: true })) return
      await settingsStore.updateRequireAppUnlock(requested)
      appToast(requested ? '已开启进入应用验证' : '已关闭进入应用验证，密码库与聊天仍需验证')
    } catch {
      void appAlert('安全设置保存失败，已保留原设置。')
    } finally {
      event.target.checked = settingsStore.requireAppUnlock
      isUpdatingEntryVerification.value = false
    }
  }

  const isChangingPwd = ref(false)
  const isChangingPwdBio = ref(false)

  const oldPwdInput = ref('')
  const newPwdInput = ref('')
  const confirmNewPwdInput = ref('')

  // --- 安全 ---
  const passwordChangeBusy = ref(false)
  const rotationCoordinator = getSharedMasterPasswordRotationCoordinator({
    authStore,
    getProtectedParticipants: () => protectedAccess.rotationParticipants(),
    drainApplicationStores: () => protectedAccess.flushPendingWrites?.() ?? Promise.resolve(),
  })
  const applyPasswordChange = async (current, requestedPassword) => {
    try {
      return await protectedAccess.runOperation(protectedAccess.moduleIds, async (currentPassword, session) => {
        const stillOwnsLegacyChange = async () => current() && session === authStore.sessionRevision
          && await rotationRoute() === SETTINGS_ROTATION_ROUTE.LEGACY
          && current() && session === authStore.sessionRevision
        if (!current() || session !== authStore.sessionRevision) return false
        const dualSlotParticipants = typeof protectedAccess.rotationParticipants === 'function'
          ? await protectedAccess.rotationParticipants()
          : []
        const canUseDualSlot = dualSlotParticipants.length === protectedAccess.moduleIds.length
          && typeof authStore.preparePasswordRotation === 'function'
        const reencryptors = canUseDualSlot ? null : await protectedAccess.reencryptors()
        // The protected-operation and participant lookups are asynchronous. Revalidate
        // immediately before dispatching any write, and never send legacy inputs to native.
        if (!await stillOwnsLegacyChange()) {
          if (current()) { clearPasswordInputs(); void unavailable() }
          return false
        }
        const result = canUseDualSlot
          ? await rotationCoordinator.rotate({
              currentPassword,
              newPassword: requestedPassword,
              sessionRevision: session,
              confirmLegacyEntry: stillOwnsLegacyChange,
            })
          : await changeMasterPasswordTransaction({
              currentPassword,
              newPassword: requestedPassword,
              reencryptors,
              commit: password => authStore.commitPasswordChange(password, session)
            })
        if (result.biometricAttempted && !result.biometricReady) {
          appToast('主密码已更新；生物快捷解锁未启用，请下次用主密码解锁', { duration: 3600 })
        } else {
          appToast('主密码已重设', { tone: 'success' })
        }
        return true
      })
    } catch (error) {
      if (error.code === 'ROTATION_LEGACY_ENTRY_CHANGED') {
        if (current()) { clearPasswordInputs(); void unavailable() }
        return false
      }
      const suffix = error.rollbackFailed ? '，且部分数据回滚失败，请立即保留现有应用数据并联系维护者' : ''
      appAlert(`主密码修改失败${suffix}`)
      return false
    }
  }

  const clearPasswordInputs = () => {
    oldPwdInput.value = ''; newPwdInput.value = ''; confirmNewPwdInput.value = ''
    isChangingPwd.value = false; isChangingPwdBio.value = false
  }
  watch(() => authStore.sessionRevision, clearPasswordInputs, { flush: 'sync' })
  let disposed = false
  onBeforeUnmount(() => { disposed = true; clearPasswordInputs() })

  const rotationRoute = () => resolveSettingsRotationRoute({
    readIdentity: resolveKanataChatEntryIdentity,
    readStorageRoute: () => nativeCapability.getSettingsStorageRoute(),
    isNativeRegistered: () => Capacitor.isPluginAvailable(NATIVE_SETTINGS_ROTATION_PLUGIN),
    probe: () => nativeRotation.probe(),
  })
  const withPasswordAction = async action => {
    if (disposed || passwordChangeBusy.value) return
    const revision = authStore.sessionRevision
    const current = () => !disposed && authStore.sessionRevision === revision
    passwordChangeBusy.value = true
    try {
      const route = await rotationRoute()
      if (current()) await action(route, current)
    } finally {
      passwordChangeBusy.value = false
    }
  }
  const unavailable = () => appAlert('当前存储环境暂不支持安全修改主密码，原密码未更改。')
  const startPasswordChange = biometric => withPasswordAction(async (route, current) => {
    if (route === SETTINGS_ROTATION_ROUTE.NATIVE) {
      clearPasswordInputs()
      const result = await beginNativeSettingsRotation(() => nativeRotation.begin())
      if (!current()) return
      if (result === 'COMPLETED') appToast('主密码已重设', { tone: 'success' })
      else if (result === 'RECOVERY_PENDING') void appAlert('改密尚未完成，请先完成应用恢复。')
      else if (result === 'UNKNOWN') void appAlert('未能确认改密结果，请先核对当前安全状态。')
      return
    }
    if (route !== SETTINGS_ROTATION_ROUTE.LEGACY) return unavailable()
    if (!biometric) {
      isChangingPwd.value = true
      return
    }
    const allowed = await authStore.authorizeBiometricPasswordChange()
    if (!current()) return
    if (allowed) {
      isChangingPwd.value = false; isChangingPwdBio.value = true; newPwdInput.value = ''; confirmNewPwdInput.value = ''
    } else {
      appAlert('身份验证已取消或安全凭据已失效')
    }
  })
  const triggerPasswordChange = () => startPasswordChange(false)
  const triggerBioChangePwd = () => startPasswordChange(true)

  // A legacy form opened before a route/owner change is never forwarded to
  // Android or sent to the legacy mutation after the native route takes over.
  const changeMasterPassword = () => withPasswordAction(async (route, current) => {
    if (route !== SETTINGS_ROTATION_ROUTE.LEGACY) { clearPasswordInputs(); return unavailable() }
    if (!current() || !isChangingPwd.value) return
    const previous = oldPwdInput.value, proposed = newPwdInput.value, confirmation = confirmNewPwdInput.value
    const sameForm = () => current() && isChangingPwd.value && oldPwdInput.value === previous
      && newPwdInput.value === proposed && confirmNewPwdInput.value === confirmation
    const verified = await authStore.unlockWithPassword(previous, { unlockApp: false })
    if (!sameForm()) return
    if (!verified) return appAlert('原密码错误')
    const err = await authStore.validatePasswordChange(previous, proposed, confirmation)
    if (!sameForm()) return
    if (err) return appAlert(err)
    if (await applyPasswordChange(sameForm, proposed) && sameForm()) clearPasswordInputs()
  })

  const changeMasterPasswordBio = () => withPasswordAction(async (route, current) => {
    if (route !== SETTINGS_ROTATION_ROUTE.LEGACY) { clearPasswordInputs(); return unavailable() }
    if (!current() || !isChangingPwdBio.value) return
    const proposed = newPwdInput.value, confirmation = confirmNewPwdInput.value
    const sameForm = () => current() && isChangingPwdBio.value && newPwdInput.value === proposed
      && confirmNewPwdInput.value === confirmation
    const err = authStore.validateBiometricPasswordChange(proposed, confirmation)
    if (err) return appAlert(err)
    if (await applyPasswordChange(sameForm, proposed) && sameForm()) clearPasswordInputs()
  })

  const lockApp = () => { authStore.lockApp() }

  const enableBiometricUnlock = async () => {
    if (!await protectedAccess.authenticate()) return
    if (await authStore.enableBiometricUnlock()) {
      appToast('指纹快捷解锁已启用', { tone: 'success' })
    } else {
      appAlert('未能启用指纹快捷解锁，请确认系统已录入指纹')
    }
  }

  return {
    authStore,
    settingsStore,
    isUpdatingEntryVerification,
    updateEntryVerification,
    isChangingPwd,
    isChangingPwdBio,
    oldPwdInput,
    newPwdInput,
    confirmNewPwdInput,
    passwordChangeBusy,
    changeMasterPassword,
    triggerPasswordChange,
    triggerBioChangePwd,
    changeMasterPasswordBio,
    enableBiometricUnlock,
    lockApp
  }
}
