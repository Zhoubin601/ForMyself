import { Capacitor } from '@capacitor/core'
import { restoreJournal } from './platform/storage/restoreJournal.js'
import { restoreState } from './platform/storage/restoreState.js'
import { writerAdmission } from './platform/storage/writerAdmission.js'
import { probeMasterPasswordRotation } from './application/masterPasswordRotationCoordinator.js'
import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './App.vue'
import NativeChatRehearsalView from './features/chat/KanataP7NativeChatRehearsalView.vue'
import { useSettingsStore } from './stores/settings.js'
import { useAuthStore } from './stores/auth.js'

// The Capacitor plugin is registered solely in the disposable rehearsal build.
// Never instantiate the legacy Auth/controller for this route, even if native
// readiness is blocked. Native adoption remains an explicit UI request.
const nativeChatRehearsal = Capacitor.getPlatform() === 'android'
  && Capacitor.isPluginAvailable('KanataP7NativeChat')
const app = createApp(nativeChatRehearsal ? NativeChatRehearsalView : App)
const pinia = createPinia()

app.use(pinia)
// Read and decode the wallpaper before the first app frame, independently of auth/native setup.
restoreState.blocked = true
writerAdmission.markClosed('boot_probe')
const markStorageBoot = route => performance.mark(`kanata:p7:boot:${route}`)
const probeRecovery = async () => {
  try {
    if (Capacitor.getPlatform() === 'android') {
      const { settleAndroidRecoveryBootRoute } = await import('./application/kanataP7RecoveryBoot.js')
      const route = await settleAndroidRecoveryBootRoute(writerAdmission)
      if (route !== 'legacy') {
        markStorageBoot(route)
        restoreState.blocked = route === 'blocked'
        if (restoreState.blocked) {
          // No legacy inspection or mutation when Android identity or P7 authority is unproven.
          writerAdmission.markClosed('android_boot_authority_unverified')
          restoreState.message = '\u65e0\u6cd5\u9a8c\u8bc1\u5f53\u524d\u5b58\u50a8\u72b6\u6001\uff0c\u5df2\u4fdd\u7559\u5199\u5165\u4fdd\u62a4\u3002'
          return
        }
        return
      }
    }
    let blocked = false
    const hasSyntheticBridge = Capacitor.getPlatform() === 'android'
      && Capacitor.isPluginAvailable('KanataM6RestoreBridge')
    // R03.7 / H-05: In the isolated candidate build, ALWAYS run the Native read-only 5-path
    // inventory + authoritative head probe FIRST so legacy `restoreJournal.inspect()` can NEVER
    // silently delete orphan markers (`restore-v1.commit` / `restore-v1.tmp`) before inspection!
    if (hasSyntheticBridge) {
      // Load a dedicated split module that exposes the same singleton to the native QA harness.
      // This is synthetic-only and avoids relying on HTML entry-module export preservation.
      await import('./platform/storage/restoreStateQaProbe.js')
      const { probeNativeDurableControlState } = await import('./application/kanataSyntheticRestoreWiring.js')
      const nativeState = await probeNativeDurableControlState()
      const hasUnconfirmed = Array.isArray(nativeState?.unconfirmed) && nativeState.unconfirmed.length > 0
      if (!nativeState || nativeState.blocked || nativeState.legacyInventory?.clean === false || hasUnconfirmed) {
        blocked = true
      } else {
        blocked = false
      }
    } else {
      // Ordinary production APK & Web keep existing legacy RestoreJournal inspection path unchanged.
      blocked = Boolean(await restoreJournal.inspect())
    }
    const rotationProbe = await probeMasterPasswordRotation({ throwOnCorrupt: false })
    if (rotationProbe.pending || rotationProbe.blocked || rotationProbe.conflict || rotationProbe.rollbackFailed) {
      blocked = true
    }
    restoreState.blocked = blocked
    if (restoreState.blocked) {
      restoreState.message = rotationProbe.rollbackFailed
        ? '检测到主密码修改回滚未完成，请保留现有应用数据并联系维护者。'
        : rotationProbe.conflict
          ? '检测到主密码修改控制记录冲突或无法验证，请保留现有应用数据。'
          : rotationProbe.pending
            ? '检测到未完成的主密码修改，请验证身份后完成恢复。'
            : '检测到未完成的数据恢复，请验证身份后继续。'
      if (hasSyntheticBridge || rotationProbe.pending || rotationProbe.conflict || rotationProbe.rollbackFailed) {
        writerAdmission.markClosed(
          rotationProbe.rollbackFailed
            ? 'boot_rotation_rollback_failed'
            : rotationProbe.conflict
              ? 'boot_rotation_conflict'
              : rotationProbe.pending
                ? 'boot_rotation_recovery_required'
                : 'boot_recovery_required',
        )
      } else {
        // Legacy JSON restore (`RestoreCoordinator.recover()`) uses `restoreState.blocked` to block
        // ordinary UI writes while `apply(target)` replays through `preferenceStorage` / stores.
        // Reopen JS writerAdmission here so legacy cold-start recovery never deadlocks on ordinary APK/Web.
        await writerAdmission.reopenAfterVerifiedReady(() => ({ allowed: true, reason: 'LEGACY_RESTORE_GATE_ACTIVE' }))
      }
    } else {
      await writerAdmission.reopenAfterVerifiedReady(() => ({ allowed: true, reason: 'BOOT_PROBE_CLEAN' }))
    }
  } catch {
    restoreState.blocked = true
    writerAdmission.markClosed('boot_probe_failed')
    restoreState.message = '恢复记录无法读取，请保留应用数据并重试。'
  }
}
if (nativeChatRehearsal) {
  restoreState.blocked = true
  writerAdmission.markClosed('native_chat_rehearsal')
  markStorageBoot('native-chat-rehearsal')
  app.mount('#app')
} else {
  const settings = useSettingsStore(pinia)
  const auth = useAuthStore(pinia)
  probeRecovery().then(() => Promise.all([settings.loadAppearanceSettings(), settings.loadSecuritySettings(), auth.loadAuthData({ checkBiometric: false })])).then(() => {
    if (!settings.requireAppUnlock) auth.enterWithoutUnlock()
    performance.mark('app:appearance-ready')
    app.mount('#app')
  })
}

