<script setup>
import { onBeforeUnmount, onMounted, shallowRef } from 'vue'
import { isConfirmedLegacyKanataIdentity } from '../application/kanataP7ProtectedChatRuntime.js'
import { resolveKanataChatEntryIdentity } from '../platform/runtime/kanataEntryIdentity.js'

defineOptions({ name: 'SettingsView' })

/** @type {import('vue').ShallowRef<any>} */
const LegacySettings = shallowRef(null)
const waiting = shallowRef(true)
let disposed = false

onMounted(async () => {
  try {
    const identity = await resolveKanataChatEntryIdentity()
    if (disposed || !isConfirmedLegacyKanataIdentity(identity)) return
    const { default: component } = await import('./SettingsLegacyView.vue')
    if (!disposed) LegacySettings.value = component
  } catch {
    // Never mount old backup/password/chat adapters for unverified identities.
  } finally {
    if (!disposed) waiting.value = false
  }
})
onBeforeUnmount(() => { disposed = true })
</script>

<template>
  <component :is="LegacySettings" v-if="LegacySettings" />
  <section v-else class="fade-in settings-container" :aria-busy="waiting" data-test="settings-storage-boundary">
    <p role="status">{{ waiting ? '正在核验设置入口…' : '当前环境未启用旧存储设置。P7 的备份、恢复和改密入口尚未接入。' }}</p>
  </section>
</template>
