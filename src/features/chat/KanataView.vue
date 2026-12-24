<script setup>
import { onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { resolveKanataChatEntryIdentity } from '../../platform/runtime/kanataEntryIdentity.js'
import { confirmLegacyChatStorage } from '../../application/kanataP7ProtectedChatRuntime.js'
import './kanataManagement.css'

defineOptions({ name: 'KanataView' })
const props = defineProps({ isVisible: { type: Boolean, default: true }, p7Access: { type: Object, default: null } })

const routeStatus = ref('checking')
/** @type {import('vue').ShallowRef<any>} */
const LegacyView = shallowRef(null)
/** @type {import('vue').ShallowRef<any>} */
const P7View = shallowRef(null)
const p7Store = shallowRef(null)
let activeRun = 0
let unmounted = false

const verifyEntry = async () => {
  const run = ++activeRun
  try {
    const identity = await resolveKanataChatEntryIdentity()
    if (unmounted || run !== activeRun) return
    if (identity.status === 'p7-unavailable') {
      LegacyView.value = null
      routeStatus.value = 'p7-unavailable'
      if (!props.p7Access) return
      const store = await props.p7Access.getRuntimeStore('chat')
      if (unmounted || run !== activeRun || !store?.isDataLoaded || !store.bindings) return
      const { default: component } = await import('./KanataP7SqliteView.vue')
      if (unmounted || run !== activeRun) return
      p7Store.value = store
      P7View.value = component
      return
    }
    if (!await confirmLegacyChatStorage(identity)) {
      LegacyView.value = null
      routeStatus.value = 'unverified'
      return
    }
    if (unmounted || run !== activeRun) return
    const loaded = await import('./KanataLegacyView.vue')
    if (unmounted || run !== activeRun) return
    if (!await confirmLegacyChatStorage(await resolveKanataChatEntryIdentity())) {
      if (unmounted || run !== activeRun) return
      routeStatus.value = 'unverified'
      return
    }
    if (unmounted || run !== activeRun) return
    LegacyView.value = loaded.default ?? loaded
    routeStatus.value = 'legacy'
  } catch {
    if (unmounted || run !== activeRun || routeStatus.value === 'p7-unavailable') return
    LegacyView.value = null
    routeStatus.value = 'unverified'
  }
}

onMounted(() => {
  void verifyEntry()
})

onBeforeUnmount(() => {
  unmounted = true
  activeRun += 1
  LegacyView.value = null
})
</script>

<template>
  <component :is="LegacyView" v-if="routeStatus === 'legacy' && LegacyView" :is-visible="isVisible" />
  <component :is="P7View" v-else-if="P7View && p7Store?.isDataLoaded && p7Store?.bindings" :store="p7Store" :is-visible="isVisible" />
  <div v-else-if="isVisible" class="kanata-frame">
    <section
      v-if="routeStatus === 'checking'"
      class="kanata-manager"
      aria-busy="true"
      data-test="kanata-entry-checking"
    >
      <div class="kanata-panel" role="status">
        <p class="kanata-eyebrow">彼方 · Kanata</p>
        <h2>正在核验当前运行环境…</h2>
        <p class="kanata-help">正在确认包名与存储边界，不会读取旧存储。</p>
      </div>
    </section>
    <section
      v-else-if="routeStatus === 'p7-unavailable'"
      class="kanata-manager"
      data-test="kanata-p7-unavailable"
    >
      <div class="kanata-panel" role="alert">
        <p class="kanata-eyebrow">彼方 · Kanata · P7 隔离边界</p>
        <h2>P7 新存储当前不可用</h2>
        <p>当前 Android 隔离包（<code>com.yubin.formyself.p7qa</code>）尚未接入经过验证的真实 P7 存储候选，已阻止挂载旧存储，也不会回退到旧数据或伪造就绪状态。</p>
      </div>
    </section>
    <section
      v-else
      class="kanata-manager"
      data-test="kanata-entry-unverified"
    >
      <div class="kanata-panel" role="alert">
        <p class="kanata-eyebrow">彼方 · Kanata</p>
        <h2>无法验证当前存储入口</h2>
        <p>未能完成当前运行环境包名核验，已阻止挂载旧存储，也不会回退到旧数据。</p>
      </div>
    </section>
  </div>
</template>
