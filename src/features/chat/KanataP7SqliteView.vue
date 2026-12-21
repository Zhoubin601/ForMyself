<script setup>
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import KanataP7SendForm from './KanataP7SendForm.vue'

const props = defineProps({
  store: { type: Object, required: true },
  isVisible: { type: Boolean, default: true },
})
const worlds = shallowRef([])
const conversations = shallowRef([])
const selected = ref('')
const selectedConversation = ref('')
const messages = shallowRef([])
const cursor = ref(null)
const busy = ref(false)
const message = ref('')
let generation = 0
let selection = 0
let conversationSelection = 0
let writeRuntime = null
const scopeKey = computed(() => selected.value && selectedConversation.value ? JSON.stringify([selected.value, selectedConversation.value]) : '')
const canSend = computed(() => Boolean(scopeKey.value && props.store.isDataLoaded && props.isVisible
  && typeof props.store.bindings?.chat?.send === 'function'))

function resetWrite() {
  if (writeRuntime) writeRuntime.activate(null, { poll: false })
  writeRuntime = null
}

function clear() {
  resetWrite()
  generation++
  selection++
  conversationSelection++
  selectedConversation.value = ''
  messages.value = []
  worlds.value = []
  conversations.value = []
  selected.value = ''
  cursor.value = null
  message.value = ''
  busy.value = false
}

async function readWorlds(more = false) {
  const bindings = props.store.bindings
  if (!bindings || !props.store.isDataLoaded || !props.isVisible || busy.value || (more && cursor.value === null)) return
  const epoch = generation
  const current = () => epoch === generation && props.store.bindings === bindings && props.isVisible
  const guard = () => { if (!current()) throw new Error('P7_VIEW_SESSION_CHANGED') }
  busy.value = true
  message.value = ''
  try {
    const page = await bindings.world.listWorlds(more ? cursor.value : undefined, guard)
    guard()
    worlds.value = more ? [...worlds.value, ...page.entries] : page.entries
    cursor.value = page.cursor
  } catch {
    if (current()) message.value = '未能从新库读取世界，请重试。'
  } finally {
    if (current()) busy.value = false
  }
}

async function selectWorld(id) {
  const bindings = props.store.bindings
  if (!bindings || !props.store.isDataLoaded || !props.isVisible) return
  const epoch = generation
  const ticket = ++selection
  resetWrite()
  selected.value = id
  conversationSelection++
  selectedConversation.value = ''
  messages.value = []
  conversations.value = []
  message.value = ''
  const current = () => epoch === generation && ticket === selection && props.store.bindings === bindings && props.isVisible
  const guard = () => { if (!current()) throw new Error('P7_VIEW_SESSION_CHANGED') }
  try {
    const owner = bindings.world.select(id)
    const page = await owner.list('conversations', undefined, guard)
    guard()
    conversations.value = page.entries
  } catch {
    if (current()) message.value = '未能从新库读取会话，请重试。'
  }
}

async function selectConversation(conversationId) {
  const bindings = props.store.bindings
  const worldId = selected.value
  if (!bindings || !worldId || !props.store.isDataLoaded || !props.isVisible) return
  const epoch = generation
  const ticket = ++conversationSelection
  resetWrite()
  selectedConversation.value = conversationId
  messages.value = []
  message.value = ''
  const current = () => epoch === generation && ticket === conversationSelection
    && props.store.bindings === bindings && props.isVisible
  const guard = () => { if (!current()) throw new Error('P7_VIEW_SESSION_CHANGED') }
  try {
    const page = await bindings.readRecent({ worldId, conversationId }, guard)
    guard()
    messages.value = [...page.messages].reverse()
    return page.messages
  } catch {
    if (current()) message.value = '未能从新库读取消息，请重试。'
  }
}

async function checkCurrentSend(messageId) {
  const rows = await selectConversation(selectedConversation.value)
  // Neither matching text nor a successful but limited page proves an exact write.
  return typeof messageId === 'string' && Boolean(rows?.some(row => row.id === messageId))
}

async function sendCurrent(text) {
  const bindings = props.store.bindings
  if (!canSend.value || !bindings) throw new Error('P7_SEND_UNAVAILABLE')
  const scope = { worldId: selected.value, conversationId: selectedConversation.value }
  const epoch = generation
  const ticket = conversationSelection
  const current = () => epoch === generation && ticket === conversationSelection
    && props.store.bindings === bindings && props.isVisible
  message.value = ''
  const chat = bindings.chat
  writeRuntime = chat
  let sourceSavedWithoutReply = false
  try {
    chat.activate(scope, { poll: false })
    await chat.send(scope.conversationId, { text, timing: 'immediate' })
  } catch (error) {
    if (error?.sourceSaved !== true) throw error
    sourceSavedWithoutReply = true
  } finally {
    if (writeRuntime === chat && current()) resetWrite()
  }
  if (!current()) return
  await selectConversation(scope.conversationId)
  if (sourceSavedWithoutReply && props.store.bindings === bindings && selected.value === scope.worldId
      && selectedConversation.value === scope.conversationId) {
    message.value = '消息已保存，回复未完成。不用重复发送。'
  }
}

watch(() => [props.store.bindings, props.store.isDataLoaded, props.isVisible], () => {
  clear()
  void readWorlds()
}, { immediate: true, flush: 'sync' })
onBeforeUnmount(clear)
</script>

<template>
  <section v-if="isVisible" class="kanata-manager" data-test="kanata-p7-sqlite-view" :aria-busy="busy">
    <div class="kanata-panel">
      <h2>彼方 · SQLite 世界</h2>
      <p>世界、会话和消息使用当前 SQLite 库。</p>
      <p v-if="message" role="alert">{{ message }}</p>
      <button v-if="message" type="button" @click="readWorlds()">重试读取世界</button>
      <p v-else-if="!busy && !worlds.length" role="status">新库中暂无世界。</p>
      <ul>
        <li v-for="world in worlds" :key="world.id">
          <button type="button" :aria-pressed="selected === world.id" @click="selectWorld(world.id)">{{ world.title }}</button>
        </li>
      </ul>
      <button v-if="cursor !== null" type="button" :disabled="busy" @click="readWorlds(true)">加载更多世界</button>
      <ul v-if="selected" aria-label="会话列表（首批）">
        <li v-for="conversation in conversations" :key="conversation.id">
          <button type="button" :aria-pressed="selectedConversation === conversation.id" @click="selectConversation(conversation.id)">{{ conversation.title }}</button>
        </li>
      </ul>
      <ol v-if="selectedConversation" aria-label="最近消息">
        <li v-for="item in messages" :key="item.id">
          <strong v-if="item.senderNameSnapshot">{{ item.senderNameSnapshot }}</strong>
          <p>{{ item.content }}</p>
        </li>
      </ol>
      <KanataP7SendForm v-if="scopeKey" :scope-key="scopeKey" :enabled="canSend" :on-send="sendCurrent" :on-reconcile="checkCurrentSend" />
    </div>
  </section>
</template>
