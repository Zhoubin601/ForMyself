<script setup>
import { Capacitor, registerPlugin } from '@capacitor/core'
import { PORTABLE_SETTINGS_ROUTE, resolvePortableSettingsRoute } from '../application/kanataP7RestorePreviewSettings.js'
import { onBeforeUnmount, onMounted, shallowRef } from 'vue'
import { isConfirmedLegacyKanataIdentity, isExactKanataP7Identity } from '../application/kanataP7ProtectedChatRuntime.js'
import { resolveKanataChatEntryIdentity } from '../platform/runtime/kanataEntryIdentity.js'

defineOptions({ name: 'SettingsView' })
const props=defineProps({nativeControls:{type:Object,default:null}})

/** @type {import('vue').ShallowRef<any>} */
const LegacySettings = shallowRef(null)
const waiting = shallowRef(true)
const isolatedP7 = shallowRef(false)
const probing = shallowRef(false)
const preview = shallowRef('')
const fixtureAvailable = shallowRef(false)
const P7RestorePreview = registerPlugin('KanataP7RestorePreview')
const P7SettingsCredentialRehearsal = registerPlugin('KanataP7SettingsCredentialRehearsal')
const credentialRehearsal = shallowRef('')
const rotationFixture = shallowRef('')
const credentialRehearsalAvailable = shallowRef(false)
let disposed = false

async function checkRestoreReadiness() {
  if (!isolatedP7.value || probing.value) return
  probing.value = true
  try {
    const route = await resolvePortableSettingsRoute({
      readIdentity: resolveKanataChatEntryIdentity,
      readPreview: true,
      isPreviewRegistered: () => Capacitor.isPluginAvailable('KanataP7RestorePreview'),
      probe: () => P7RestorePreview.probe(),
    })
    if (!disposed) {
      preview.value = route === PORTABLE_SETTINGS_ROUTE.NATIVE_AUTH_REQUIRED ? 'reauth' : 'unavailable'
    }
  } finally {
    if (!disposed) probing.value = false
  }
}

onMounted(async () => {
  if(props.nativeControls){waiting.value=false;return}
  try {
    const identity = await resolveKanataChatEntryIdentity()
    if (disposed) return
    if (isExactKanataP7Identity(identity)) {
      isolatedP7.value = true
      credentialRehearsalAvailable.value = Capacitor.isPluginAvailable('KanataP7SettingsCredentialRehearsal')
      if (Capacitor.isPluginAvailable('KanataP7RestorePreview')) {
        const fixture = await P7RestorePreview.probeOwnedFixture()
        if (!disposed) fixtureAvailable.value = fixture?.state === 'FIXTURE_AVAILABLE' && fixture.canCommit === false
      }
      return
    }
    if (!isConfirmedLegacyKanataIdentity(identity)) return
    const { default: component } = await import('./SettingsLegacyView.vue')
    if (!disposed) LegacySettings.value = component
  } catch {
    // Never mount old backup/password/chat adapters for unverified identities.
  } finally {
    if (!disposed) waiting.value = false
  }
})
async function verifyReadOnlyRestoreIdentity() {
  if (!isolatedP7.value || probing.value || preview.value !== 'reauth') return
  probing.value = true
  try {
    const result = await P7RestorePreview.verifyReadOnly()
    if (!disposed) {
      preview.value = result && Object.keys(result).sort().join(',') === 'canCommit,state'
          && result.state === 'VERIFIED_READ_ONLY' && result.canCommit === false ? 'verified' : 'unavailable'
    }
  } catch {
    if (!disposed) preview.value = 'unavailable'
  } finally {
    if (!disposed) probing.value = false
  }
}

async function checkSystemPicker() {
  if (!isolatedP7.value || probing.value || preview.value !== 'verified') return
  probing.value = true
  try {
    const result = await P7RestorePreview.checkSystemPicker()
    if (!disposed) {
      const valid = result && Object.keys(result).sort().join(',') === 'canCommit,state' && result.canCommit === false
      preview.value = valid && result.state === 'PICKER_CANCELLED_READ_ONLY' ? 'picker-cancelled'
        : valid && result.state === 'PICKER_SELECTION_DISCARDED' ? 'picker-discarded' : 'unavailable'
    }
  } catch {
    if (!disposed) preview.value = 'unavailable'
  } finally {
    if (!disposed) probing.value = false
  }
}

async function stageSyntheticFixture() {
  if (!isolatedP7.value || probing.value || !fixtureAvailable.value) return
  fixtureAvailable.value = false
  probing.value = true
  try {
    const result = await P7RestorePreview.stageOwnedFixture()
    if (!disposed) {
      preview.value = result && Object.keys(result).sort().join(',') === 'canCommit,state'
          && result.state === 'FIXTURE_STAGED_NO_COMMIT' && result.canCommit === false ? 'fixture-staged' : 'unavailable'
    }
  } catch {
    if (!disposed) preview.value = 'unavailable'
  } finally {
    if (!disposed) probing.value = false
  }
}

async function rehearseNativeCredentials() {
  if (disposed || !isolatedP7.value || probing.value || !credentialRehearsalAvailable.value) return
  probing.value = true
  credentialRehearsal.value = ''
  try {
    const result = await P7SettingsCredentialRehearsal.begin()
    if (disposed) return
    const valid = result && Object.keys(result).sort().join(',') === 'canCommit,state' && result.canCommit === false
    credentialRehearsal.value = valid && result.state === 'VERIFIED_CURRENT_ONLY_NO_WRITE' ? 'verified-current-no-write'
      : valid && result.state === 'CANCELLED_NO_WRITE' ? 'cancelled-no-write' : 'unavailable'
  } catch {
    if (!disposed) credentialRehearsal.value = 'unavailable'
  } finally {
    if (!disposed) probing.value = false
  }
}

async function runNativeRotationFixture() {
  if (disposed || !isolatedP7.value || probing.value || !credentialRehearsalAvailable.value) return
  probing.value = true
  rotationFixture.value = ''
  try {
    const result = await P7SettingsCredentialRehearsal.beginDurableFixture()
    if (disposed) return
    const valid = result && Object.keys(result).sort().join(',') === 'scope,state' && result.scope === 'SYNTHETIC_ONLY'
    rotationFixture.value = valid && result.state === 'TARGET_REPLAY_VERIFIED_FENCED' ? 'verified-fenced'
      : valid && result.state === 'NOT_STARTED' ? 'not-started' : 'needs-reconciliation'
  } catch {
    if (!disposed) rotationFixture.value = 'needs-reconciliation'
  } finally {
    if (!disposed) probing.value = false
  }
}

onBeforeUnmount(() => { disposed = true })
</script>

<template>
  <section v-if="nativeControls" class="fade-in settings-container" data-test="p7-active-native-settings" :aria-busy="nativeControls.state.busy">
    <h2>本地数据与安全</h2>
    <p>备份、恢复和主密码操作由 Android 原生认证与当前 SQLite 库控制，不会回退旧存储。</p>
    <p role="status">{{ nativeControls.phaseText() }}</p>
    <p role="status" data-test="p7-native-backup-status">{{ nativeControls.state.notice }}</p>
    <button type="button" data-test="p7-active-settings-probe" :disabled="nativeControls.state.busy || !nativeControls.state.foreground" @click="nativeControls.probe()">核对当前状态</button>
    <button v-if="nativeControls.can('export')" type="button" data-test="p7-native-backup-export" @click="nativeControls.run('export')">导出备份</button>
    <button v-if="nativeControls.can('import')" type="button" data-test="p7-native-backup-import" @click="nativeControls.run('import')">导入备份</button>
    <button v-if="nativeControls.can('restore')" type="button" data-test="p7-native-restore-recover" @click="nativeControls.run('restore')">处理待确认的恢复</button>
    <button v-if="nativeControls.can('rotate')" type="button" data-test="p7-native-rotation" @click="nativeControls.run('rotate')">修改或继续处理主密码</button>
  </section>
  <component :is="LegacySettings" v-else-if="LegacySettings" />
  <section v-else-if="isolatedP7" class="fade-in settings-container" data-test="p7-settings-restore-preview" :aria-busy="probing">
    <h2>隔离恢复预检</h2>
    <button type="button" data-test="p7-check-restore-readiness" :disabled="probing" @click="checkRestoreReadiness">
      检查恢复条件
    </button>
    <button v-if="preview === 'reauth'" type="button" data-test="p7-verify-restore-identity" :disabled="probing" @click="verifyReadOnlyRestoreIdentity">
      在 Android 中验证身份
    </button>
    <button v-if="preview === 'verified'" type="button" data-test="p7-check-system-picker" :disabled="probing" @click="checkSystemPicker">
      测试系统选档（不读取文件）
    </button>
    <button v-if="fixtureAvailable" type="button" data-test="p7-stage-owned-fixture" :disabled="probing" @click="stageSyntheticFixture">
      测试隔离暂存（仅测试备份）
    </button>
    <button v-if="credentialRehearsalAvailable" type="button"
        data-test="p7-native-rotation-credential-rehearsal" :disabled="probing" @click="rehearseNativeCredentials">
      原生改密凭据演练（仅测试，不写入）
    </button>
    <p v-if="credentialRehearsal" data-test="p7-native-rotation-credential-result"
        :data-test-result="credentialRehearsal" aria-live="polite">
      {{ credentialRehearsal === 'verified-current-no-write' ? '已验证当前密码；新密码未保存。'
        : credentialRehearsal === 'cancelled-no-write' ? '已取消，未更改密码。' : '原生凭据未通过验证，未更改密码。' }}
    </p>
    <button v-if="credentialRehearsalAvailable" type="button"
        data-test="p7-native-rotation-fixture" :disabled="probing" @click="runNativeRotationFixture">
      运行隔离改密事务（仅限已授权的测试数据）
    </button>
    <p v-if="rotationFixture" data-test="p7-native-rotation-fixture-result"
        :data-test-result="rotationFixture" aria-live="polite">
      {{ rotationFixture === 'verified-fenced' ? '已核对测试目标数据；写入仍关闭，事务未收尾。'
        : rotationFixture === 'not-started' ? '隔离事务未开始。' : '测试结果待核对，请不要直接重试。' }}
    </p>
    <p role="status" :data-test-result="preview">
      {{ preview === 'fixture-staged' ? '测试备份已完成隔离暂存和读回，当前库未更改。' : preview === 'reauth' ? '当前库已验证，继续前需在原生界面重新认证。' : preview === 'picker-cancelled' ? '选档已取消，文件未读取。' : preview === 'picker-discarded' ? '已选中文件，但本次测试未读取文件。' : preview === 'verified' ? '身份已验证。当前仅完成只读预检。' : preview === 'unavailable' ? '当前环境无法开始隔离恢复。' : '仅检查原生状态。' }}
      预检不会读取文件，也不会更改当前库。
    </p>
  </section>
  <section v-else class="fade-in settings-container" :aria-busy="waiting" data-test="settings-storage-boundary">
    <p role="status">{{ waiting ? '正在核验设置入口…' : '当前环境未启用旧存储设置。P7 的备份、恢复和改密入口尚未接入。' }}</p>
  </section>
</template>
