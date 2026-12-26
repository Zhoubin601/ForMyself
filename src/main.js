import { Capacitor,registerPlugin } from '@capacitor/core'
import { restoreState } from './platform/storage/restoreState.js'
import { writerAdmission } from './platform/storage/writerAdmission.js'
import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { mountVerifiedStorageUi } from './application/kanataStorageUiBoot.js'

// The Capacitor plugin is registered solely in the disposable rehearsal build.
// Never instantiate the legacy Auth/controller for this route, even if native
// readiness is blocked. Native adoption remains an explicit UI request.
const nativeChatRehearsal = Capacitor.getPlatform() === 'android'
  && Capacitor.isPluginAvailable('KanataP7NativeChat')
const pinia = createPinia()
let mountedApp
const mount = (component,props={}) => {
  if(mountedApp)mountedApp.unmount()
  mountedApp=createApp(component,props).use(pinia)
  mountedApp.mount('#app')
}
// Read and decode the wallpaper before the first app frame, independently of auth/native setup.
restoreState.blocked = true
writerAdmission.markClosed('boot_probe')
const markStorageBoot = route => performance.mark(`kanata:p7:boot:${route}`)
const probeRecovery = async () => {
  // Only a confirmed legacy Android identity (or existing web route)
  // may enter the legacy recovery/auth loader below.
  let admitted = Capacitor.getPlatform() === 'android' ? 'blocked' : 'legacy'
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
          return 'blocked'
        }
        return route
      }
      admitted = 'legacy'
    }
    const {restoreJournal}=await import('./platform/storage/restoreJournal.js')
    const {probeMasterPasswordRotation}=await import('./application/masterPasswordRotationCoordinator.js')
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
  return admitted
}
async function loadBlockedStorageUi(){
  restoreState.blocked=true
  writerAdmission.markClosed('android_boot_authority_unverified')
  const {default:view}=await import('./components/StorageAuthorityBlockedView.vue')
  mount(view)
}
if (nativeChatRehearsal) {
  restoreState.blocked = true
  writerAdmission.markClosed('native_chat_rehearsal')
  markStorageBoot('native-chat-rehearsal')
  // Signed native bridge registration is still the authority boundary. This
  // opt-in route reuses the actual product read view; an ordinary release
  // without that bridge cannot enter it, regardless of URL parameters.
  const bridge=registerPlugin('KanataP7NativeChat')
  void Promise.resolve().then(async()=>{
    const mode=await bridge.mode({})
    if(mode?.state==='PRODUCT_INTEGRATION'){
      const {default:view}=await import('./features/chat/KanataP7NativeSharedReadView.vue')
      mount(view,{productIntegration:true})
      return
    }
    if(mode?.state!=='SIGNED_REHEARSAL')throw Error('NATIVE_ROUTE_UNVERIFIED')
    const sharedRead=new URLSearchParams(globalThis.location.search).get('p7NativeSharedRead')==='1'
    const {default:view}=await (sharedRead?import('./features/chat/KanataP7NativeSharedReadView.vue')
      :import('./features/chat/KanataP7NativeChatRehearsalView.vue'))
    mount(view)
  }).catch(loadBlockedStorageUi)
} else {
  void mountVerifiedStorageUi({
    probe:probeRecovery,
    async loadAdmitted(){
      const [{default:App},{useSettingsStore},{useAuthStore}]=await Promise.all([
        import('./App.vue'),import('./stores/settings.js'),import('./stores/auth.js'),
      ])
      const settings=useSettingsStore(pinia),auth=useAuthStore(pinia)
      await Promise.all([settings.loadAppearanceSettings(),settings.loadSecuritySettings(),auth.loadAuthData({checkBiometric:false})])
      if(!settings.requireAppUnlock)auth.enterWithoutUnlock()
      performance.mark('app:appearance-ready')
      mount(App)
    },
    loadBlocked:loadBlockedStorageUi,
  })
}

