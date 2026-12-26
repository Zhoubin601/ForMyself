<script setup>
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import KanataP7SendForm from './KanataP7SendForm.vue'
import KanataP7ProductDirectory from './KanataP7ProductDirectory.vue'
import KanataP7ProductChatControls from './KanataP7ProductChatControls.vue'
import KanataP7ProductLifePolicy from './KanataP7ProductLifePolicy.vue'

const props = defineProps({
  store: { type: Object, required: true },
  isVisible: { type: Boolean, default: true },
})
const worlds = shallowRef([])
const conversations = shallowRef([])
const selected = ref('')
const selectedConversation = ref('')
const messages = shallowRef([])
const recentHasMore=ref(false)
const cursor = ref(null)
const busy = ref(false)
const directoryBusy=ref(false),chatControlBusy=ref(false),lifePolicyBusy=ref(false)
const presetAvailable=ref(false),presetConfirm=ref(false)
const message = ref('')
const summaryOpen=ref(false),summaryBusy=ref(false),summaryActors=shallowRef([]),summaryActor=ref(''),summaryCursor=ref(null)
const summaryResult=shallowRef(null),summaryNotice=ref('')
let summaryController=null,summarySelection=0

let generation = 0
let selection = 0
let conversationSelection = 0
let writeRuntime = null
const scopeKey = computed(() => selected.value && selectedConversation.value ? JSON.stringify([selected.value, selectedConversation.value]) : '')
const canSend = computed(() => Boolean(scopeKey.value && props.store.isDataLoaded && props.isVisible
  && !directoryBusy.value && !chatControlBusy.value && !lifePolicyBusy.value && !summaryBusy.value && !props.store.sendInProgress && !props.store.pendingSource && !props.store.hintBlocked && typeof props.store.bindings?.chat?.send === 'function'))

const canSummary=computed(()=>Boolean(scopeKey.value&&props.store.isDataLoaded&&props.isVisible
  &&!directoryBusy.value&&!chatControlBusy.value&&!lifePolicyBusy.value&&typeof props.store.bindings?.organizeSummary==='function'&&typeof props.store.bindings?.readSummaryMembers==='function'&&typeof props.store.bindings?.readSummaryOutcome==='function'))
function resetSummary(){
  summaryController?.abort();summaryController=null;summarySelection++
  summaryOpen.value=false;summaryBusy.value=false;summaryActors.value=[];summaryActor.value='';summaryCursor.value=null
  summaryResult.value=null;summaryNotice.value=''
}
function summaryContext(){
  const bindings=props.store.bindings,worldId=selected.value,conversationId=selectedConversation.value
  const ticket=summarySelection
  const current=()=>summarySelection===ticket&&bindings===props.store.bindings&&props.isVisible&&props.store.isDataLoaded
    &&worldId===selected.value&&conversationId===selectedConversation.value&&summaryOpen.value
  return {bindings,worldId,conversationId,current,guard:()=>{if(!current())throw new Error('P7_VIEW_SESSION_CHANGED')}}
}
async function loadSummaryMembers(more=false){
  if(!canSummary.value||summaryBusy.value||writeRuntime||more&&summaryCursor.value===null)return
  if(!more){resetSummary();summaryOpen.value=true}
  const {bindings,worldId,conversationId,current,guard}=summaryContext()
  summaryBusy.value=true;summaryNotice.value=''
  try{
    const page=await bindings.readSummaryMembers({worldId,conversationId},more?summaryCursor.value:-1,guard)
    guard()
    summaryActors.value=more?[...summaryActors.value,...page.entries]:page.entries
    summaryCursor.value=page.cursor
    if(summaryActors.value.length===1&&page.cursor===null)summaryActor.value=summaryActors.value[0].id
    if(!summaryActors.value.length&&page.cursor===null)summaryNotice.value='当前会话没有可整理的角色。'
  }catch{if(current())summaryNotice.value='无法读取当前会话角色。'}
  finally{if(current())summaryBusy.value=false}
}
async function runSummary(){
  if(!canSummary.value||!summaryOpen.value||summaryBusy.value||writeRuntime||!summaryActors.value.some(a=>a.id===summaryActor.value))return
  const {bindings,worldId,conversationId,current,guard}=summaryContext(),instanceId=summaryActor.value
  const controller=new AbortController();summaryController=controller
  summaryBusy.value=true;summaryResult.value=null;summaryNotice.value=''
  const exact=()=>{guard();if(instanceId!==summaryActor.value||controller.signal.aborted)throw Error('P7_VIEW_SESSION_CHANGED')}
  try{
    const result=await bindings.organizeSummary({worldId,conversationId,instanceId},{automatic:false,force:true,signal:controller.signal},exact)
    exact();summaryResult.value=result
    summaryNotice.value=result.status==='succeeded'?'摘要已保存并独立核对，原文保留。':result.status==='not-needed'?'原文不足或相同来源已整理。':
      result.status==='unconfirmed'?'写入可能已经完成，先核对本次摘要，不要重复整理。':'摘要未生成，原文保留。'
  }catch{if(current()&&!controller.signal.aborted)summaryNotice.value='整理未完成，原文保留；不要重复提交未确认的结果。'}
  finally{if(summaryController===controller)summaryController=null;if(current())summaryBusy.value=false}
}
async function reconcileSummary(){
  const result=summaryResult.value
  if(result?.status!=='unconfirmed'||summaryBusy.value||!summaryActor.value)return
  const {bindings,worldId,conversationId,current,guard}=summaryContext(),instanceId=summaryActor.value
  summaryBusy.value=true
  try{
    const proof=await bindings.readSummaryOutcome({worldId,conversationId,instanceId},result.taskId,guard)
    guard();if(instanceId!==summaryActor.value)return
    summaryResult.value=proof;summaryNotice.value='已核对本次摘要，原文保留。'
  }catch{if(current())summaryNotice.value='尚不能核对本次结果，不要重复整理。'}
  finally{if(current())summaryBusy.value=false}
}
function resetWrite() {
  if (writeRuntime) writeRuntime.activate(null, { poll: false })
  writeRuntime = null
}

function clear() {
  resetSummary()
  resetWrite()
  generation++
  selection++
  conversationSelection++
  selectedConversation.value = ''
  messages.value = []
  recentHasMore.value=false
  worlds.value = []
  conversations.value = []
  selected.value = ''
  cursor.value = null
  message.value = ''
  presetAvailable.value=false;presetConfirm.value=false
  busy.value = false
  directoryBusy.value=false;chatControlBusy.value=false;lifePolicyBusy.value=false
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
    if(!worlds.value.length&&page.cursor===null&&typeof bindings.inspectDefaultPreset==='function'){
      const eligibility=await bindings.inspectDefaultPreset(guard);guard()
      presetAvailable.value=eligibility.available===true
    }else{presetAvailable.value=false;presetConfirm.value=false}
  } catch {
    if (current()) message.value = '未能从新库读取世界，请重试。'
  } finally {
    if (current()) busy.value = false
  }
}

async function initializePreset(){
  const bindings=props.store.bindings,epoch=generation
  if(!bindings||!props.store.isDataLoaded||!props.isVisible||busy.value||!presetAvailable.value||!presetConfirm.value
    ||typeof bindings.initializeDefaultPreset!=='function')return
  const current=()=>epoch===generation&&props.store.bindings===bindings&&props.isVisible
  const guard=()=>{if(!current())throw new Error('P7_VIEW_SESSION_CHANGED')}
  busy.value=true;presetConfirm.value=false
  try{
    await bindings.initializeDefaultPreset(guard);guard();presetAvailable.value=false
  }catch{if(current())message.value='默认世界创建结果未确认，请先核对，不要重复创建。';return}
  finally{if(current())busy.value=false}
  if(current())await readWorlds()
}

async function directoryChanged(receipt){
  if(!props.store.isDataLoaded||!props.store.bindings||!props.isVisible)return
  const worldId=receipt?.worldId,conversationId=receipt?.conversationId
  await readWorlds()
  if(worldId&&props.store.isDataLoaded&&props.isVisible){
    await selectWorld(worldId)
    if(conversationId&&props.store.isDataLoaded&&selected.value===worldId)await selectConversation(conversationId)
  }
}

async function selectWorld(id) {
  const bindings = props.store.bindings
  if (!bindings || !props.store.isDataLoaded || !props.isVisible) return
  const epoch = generation
  const ticket = ++selection
  resetSummary()
  resetWrite()
  selected.value = id
  conversationSelection++
  selectedConversation.value = ''
  messages.value = []
  recentHasMore.value=false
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
  resetSummary()
  resetWrite()
  selectedConversation.value = conversationId
  messages.value = []
  recentHasMore.value=false
  message.value = ''
  const current = () => epoch === generation && ticket === conversationSelection
    && props.store.bindings === bindings && props.isVisible
  const guard = () => { if (!current()) throw new Error('P7_VIEW_SESSION_CHANGED') }
  try {
    const page = await bindings.readRecent({ worldId, conversationId }, guard)
    guard()
    messages.value = [...page.messages].reverse()
    recentHasMore.value=page.hasMore===true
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

watch(()=>[busy.value,directoryBusy.value,chatControlBusy.value,lifePolicyBusy.value,summaryBusy.value,summaryOpen.value],values=>{
  props.store.bindings?.due?.setInteractiveBusy(values.some(Boolean))
},{flush:'sync'})
watch(()=>props.store.dueVersion,()=>{if(props.store.isDataLoaded&&selectedConversation.value)void selectConversation(selectedConversation.value)})
watch(summaryActor,()=>{summaryResult.value=null;summaryNotice.value=''},{flush:'sync'})
watch(() => [props.store.bindings, props.store.isDataLoaded, props.isVisible], () => {
  clear()
  void readWorlds()
}, { immediate: true, flush: 'sync' })
onBeforeUnmount(()=>{clear();props.store.bindings?.due?.setInteractiveBusy(false)})
</script>

<template>
  <section v-if="isVisible" class="kanata-manager" data-test="kanata-p7-sqlite-view" :aria-busy="busy">
    <div class="kanata-panel">
      <h2>彼方 · SQLite 世界</h2>
      <p>世界、会话和消息使用当前 SQLite 库。</p>
      <button v-if="store.bindings?.due" type="button" :disabled="!store.isDataLoaded" @click="store.dueEnabled?store.bindings.due.stop():store.bindings.due.start()">{{ store.dueEnabled?'停止前台等待回复':'启动前台等待回复' }}</button>
      <p v-if="store.dueEnabled">已启用前台等待回复；到期且权限和原始消息仍有效时使用配置模型。</p>
      <p v-if="message" role="alert">{{ message }}</p>
      <button v-if="message" type="button" @click="readWorlds()">重试读取世界</button>
      <p v-else-if="!busy && !worlds.length" role="status">新库中暂无世界。</p>
      <div v-if="presetAvailable && !worlds.length && !busy && !directoryBusy">
        <button v-if="!presetConfirm" type="button" data-test="p7-product-preset-request" @click="presetConfirm=true">初始化默认世界</button>
        <template v-else>
          <button type="button" data-test="p7-product-preset-confirm" @click="initializePreset">确认创建默认世界</button>
          <button type="button" @click="presetConfirm=false">取消</button>
        </template>
      </div>
      <KanataP7ProductLifePolicy v-if="store.bindings?.settings" :store="store" :world-id="selected"
        :disabled="busy || directoryBusy || chatControlBusy || summaryBusy || store.sendInProgress || !!store.pendingSource || store.hintBlocked"
        @busy="lifePolicyBusy=$event" />
      <KanataP7ProductDirectory v-if="store.bindings?.directory" :store="store" :world-id="selected" :conversation-id="selectedConversation"
        :disabled="busy || summaryBusy || chatControlBusy || lifePolicyBusy || store.sendInProgress || !!store.pendingSource || store.hintBlocked"
        @busy="directoryBusy=$event" @changed="directoryChanged" />
      <ul>
        <li v-for="world in worlds" :key="world.id">
          <button type="button" data-test="p7-shared-world" :data-world-id="world.id" :aria-pressed="selected === world.id" :disabled="directoryBusy || chatControlBusy || lifePolicyBusy" @click="selectWorld(world.id)">{{ world.title }}</button>
        </li>
      </ul>
      <button v-if="cursor !== null" type="button" :disabled="busy" @click="readWorlds(true)">加载更多世界</button>
      <ul v-if="selected" aria-label="会话列表（首批）">
        <li v-for="conversation in conversations" :key="conversation.id">
          <button type="button" data-test="p7-shared-conversation" :data-conversation-id="conversation.id" :aria-pressed="selectedConversation === conversation.id" :disabled="directoryBusy || chatControlBusy || lifePolicyBusy" @click="selectConversation(conversation.id)">{{ conversation.title }}</button>
        </li>
      </ul>
      <ol v-if="selectedConversation" aria-label="最近消息">
        <li v-for="item in messages" :key="item.id" data-test="p7-shared-message" :data-message-id="item.id">
          <strong v-if="item.senderNameSnapshot">{{ item.senderNameSnapshot }}</strong>
          <p>{{ item.content }}</p>
          <small v-if="item.truncated">当前内容为有界预览，完整原文保留。</small>
        </li>
      </ol>
      <KanataP7ProductChatControls v-if="scopeKey && store.bindings?.messageControls" :store="store" :world-id="selected" :conversation-id="selectedConversation" :messages="messages"
        :disabled="directoryBusy || summaryBusy || lifePolicyBusy || store.sendInProgress || !!store.pendingSource || store.hintBlocked"
        @busy="chatControlBusy=$event" @changed="selectConversation(selectedConversation)" />
      <p v-if="recentHasMore" role="status">当前仅显示最近部分消息，历史原文仍保留。</p>
      <button v-if="canSummary && !summaryOpen" type="button" data-test="p7-summary-start" @click="loadSummaryMembers()">整理较早原文</button>
      <section v-if="summaryOpen && canSummary" data-test="p7-summary-panel" :aria-busy="summaryBusy">
        <h3>压缩较早原文</h3>
        <p>仅选择该角色有权记忆的当前会话原文，发送至已配置的 AI。原始消息与先前摘要不会被删除。</p>
        <div role="group" aria-label="选择角色">
          <p>选择角色</p>
          <button v-for="actor in summaryActors" :key="actor.id" type="button" data-test="p7-summary-actor" :data-role-id="actor.id"
            :aria-pressed="summaryActor === actor.id" :disabled="summaryBusy || summaryResult?.status==='unconfirmed'"
            @click="summaryActor=actor.id">
            {{ actor.name }}
          </button>
        </div>
        <button v-if="summaryCursor!==null" data-test="p7-summary-more" type="button" :disabled="summaryBusy" @click="loadSummaryMembers(true)">更多角色</button>
        <button v-if="summaryResult?.status!=='unconfirmed'" data-test="p7-summary-confirm" type="button" :disabled="summaryBusy || !summaryActor" @click="runSummary">确认整理</button>
        <button v-else type="button" data-test="p7-summary-reconcile" :disabled="summaryBusy" @click="reconcileSummary">核对本次摘要</button>
        <button type="button" data-test="p7-summary-close" @click="resetSummary">{{ summaryBusy?'取消':'关闭' }}</button>
        <p v-if="summaryNotice" role="status" data-test="p7-summary-status">{{ summaryNotice }}</p>
        <div v-if="summaryResult?.status==='succeeded'" data-test="p7-summary-result">
          <p>{{ summaryResult.summary }}</p><p>来源：{{ summaryResult.sourceCount }} 条</p>
        </div>
      </section>
      <KanataP7SendForm v-if="scopeKey && typeof store.bindings?.chat?.send === 'function'" :scope-key="scopeKey" :enabled="canSend" :on-send="sendCurrent" :on-reconcile="checkCurrentSend" />
    </div>
  </section>
</template>
