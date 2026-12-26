<script setup>
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
const props=defineProps({store:{type:Object,required:true},worldId:{type:String,required:true},conversationId:{type:String,required:true},messages:{type:Array,required:true},disabled:Boolean})
const emit=defineEmits(['busy','changed'])
const busy=ref(false),messageId=ref(''),record=shallowRef(null),text=ref(''),deleting=ref(false),notice=ref(''),group=shallowRef(null)
const maxSpeakers=ref(1),maxMessages=ref(1)
const timing=shallowRef(null),waitEnabled=ref(false),waitMs=ref(1000),deferred=shallowRef(null)
const organizers=shallowRef([]),organizerCursor=ref(null),organizerActor=ref(''),organizerOpen=ref(false),organizerResult=shallowRef(null)
const memoryList=shallowRef(null),memoryReview=shallowRef(null),memoryDecision=ref('')
let generation=0,disposed=false
const enabled=computed(()=>!disposed&&!props.disabled&&props.store.isDataLoaded&&!!props.store.bindings?.messageControls&&!!props.worldId&&!!props.conversationId)
const editable=computed(()=>props.messages.filter(row=>row.role==='user'&&!row.truncated))
function setBusy(v){busy.value=v}
watch(()=>[busy.value,!!record.value,!!memoryReview.value],values=>emit('busy',values.some(Boolean)),{flush:'sync'})
function clear(){generation++;messageId.value='';record.value=null;text.value='';deleting.value=false;group.value=null;timing.value=null;deferred.value=null;organizers.value=[];organizerCursor.value=null;organizerActor.value='';organizerOpen.value=false;organizerResult.value=null;memoryList.value=null;memoryReview.value=null;memoryDecision.value='';notice.value='';setBusy(false)}
watch(()=>[props.store.bindings,props.worldId,props.conversationId],clear,{flush:'sync'})
onBeforeUnmount(()=>{disposed=true;clear()})
function capture(){
  const token=generation,bindings=props.store.bindings,scope={worldId:props.worldId,conversationId:props.conversationId}
  const current=()=>!disposed&&token===generation&&props.store.isDataLoaded&&bindings===props.store.bindings&&scope.worldId===props.worldId&&scope.conversationId===props.conversationId
  return {api:bindings.messageControls,settings:bindings.settings,scope,current,guard:()=>{if(!current())throw Error('P7_CHAT_CONTROL_STALE')}}
}
async function inspect(){
  if(!enabled.value||busy.value||memoryReview.value||!editable.value.some(row=>row.id===messageId.value))return
  const t=capture(),id=messageId.value;setBusy(true);record.value=null;notice.value=''
  try{
    const value=await t.api.inspect(t.scope,id,t.guard);t.guard()
    if(id!==messageId.value||value.deleted)throw Error('P7_CHAT_CONTROL_STALE')
    record.value=value;text.value=value.content;deleting.value=false
  }catch{if(t.current())notice.value='无法核对原消息，请重新读取。'}
  finally{if(t.current())setBusy(false)}
}
async function save(){
  if(!enabled.value||busy.value||memoryReview.value||!record.value||record.value.messageId!==messageId.value)return
  if(!deleting.value&&(!text.value.trim()||text.value.length>4000||text.value===record.value.content))return
  const t=capture(),id=messageId.value,revision=record.value.revision;setBusy(true);notice.value=''
  try{
    if(deleting.value)await t.api.remove(t.scope,id,revision,t.guard)
    else await t.api.revise(t.scope,id,revision,text.value,t.guard)
    t.guard();record.value=null;messageId.value='';text.value='';deleting.value=false;notice.value='消息已更新。';emit('changed')
  }catch{if(t.current()){record.value=null;notice.value='保存结果未确认，请先重新读取消息。'}}
  finally{if(t.current())setBusy(false)}
}
async function inspectGroup(){
  if(!enabled.value||busy.value||memoryReview.value)return
  const t=capture();setBusy(true);notice.value='';group.value=null
  try{
    const kind=await t.api.kind(t.scope,t.guard);t.guard()
    if(kind.kind!=='group'){notice.value='当前不是群聊。';return}
    const row=await t.api.inspectGroup(t.scope,t.guard);t.guard()
    group.value=row;maxSpeakers.value=row.maxSpeakers;maxMessages.value=row.maxMessages
  }catch{if(t.current())notice.value='无法读取群聊限制。'}
  finally{if(t.current())setBusy(false)}
}
async function loadOrganizers(more=false){
  if(!enabled.value||busy.value||memoryReview.value||more&&organizerCursor.value===null)return
  const t=capture();setBusy(true);notice.value=''
  try{
    if(!more){organizerActor.value='';organizers.value=[];organizerResult.value=null;organizerOpen.value=true}
    const page=await t.api.listActors(t.scope.worldId,more?organizerCursor.value:null,t.guard);t.guard()
    organizers.value=more?[...organizers.value,...page.entries]:page.entries;organizerCursor.value=page.cursor??null
  }catch{if(t.current())notice.value='无法读取当前角色，请重新检查。'}
  finally{if(t.current())setBusy(false)}
}
async function organize(kind){
  if(!enabled.value||busy.value||memoryReview.value||!organizers.value.some(x=>x.id===organizerActor.value))return
  const t=capture(),actor=organizerActor.value;setBusy(true);notice.value='';organizerResult.value=null
  try{
    const result=await t.api.organize(t.scope,actor,kind,t.guard);t.guard()
    organizerResult.value=result
    notice.value=result.status==='completed'?'整理已保存并核对，原文保留。':result.status==='not-needed'?'没有符合条件的整理内容。':'整理未完成，原文保留。'
  }catch{if(t.current())notice.value='整理结果未确认，请重新核对，不会自动重试。'}
  finally{if(t.current())setBusy(false)}
}
async function memoryAction(action){
  if(!enabled.value||busy.value||!organizerActor.value)return
  const t=capture(),actor=organizerActor.value
  setBusy(true);notice.value=''
  const scope={...t.scope,instanceId:actor}
  const guard=()=>{t.guard();if(actor!==organizerActor.value)throw Error('P7_MEMORY_SCOPE_CHANGED')}
  try{await action(command=>t.settings.execute({...command,...scope},guard),guard)}
  catch{if(t.current()){memoryReview.value=null;memoryDecision.value='';notice.value='候选处理未确认，请先重新读取，不会自动重试。'}}
  finally{if(t.current())setBusy(false)}
}
function loadMemory(more=false){return memoryAction(async(send,g)=>{
  if(memoryReview.value)return
  const previous=more?memoryList.value:null
  if(more&&!previous?.cursor)return
  const page=await send({type:'listMemoryCandidates',...(more&&{cursor:previous.cursor})});g()
  memoryList.value={...page,entries:previous?[...previous.entries,...page.entries]:page.entries}
})}
function previewMemory(entry){return memoryAction(async(send,g)=>{
  if(memoryReview.value||!memoryList.value?.entries.some(e=>e.id===entry.id&&e.revision===entry.revision))return
  const review=await send({type:'previewMemoryCandidate',memoryId:entry.id,revision:entry.revision});g()
  memoryReview.value=review;memoryDecision.value=''
})}
function nextMemory(){return memoryAction(async(send,g)=>{
  const r=memoryReview.value;if(!r?.more)return
  const page=await send({type:'nextMemoryCandidate',memoryId:r.memoryId,ticket:r.ticket});g()
  if(page.entries.some(e=>r.entries.some(old=>old.id===e.id)))throw Error('P7_MEMORY_PAGE_DUPLICATE')
  memoryReview.value={...page,entries:[...r.entries,...page.entries]}
})}
function finishMemory(cancel=false){return memoryAction(async(send,g)=>{
  const r=memoryReview.value;if(!r||(!cancel&&(r.more||!['adopt','dismiss'].includes(memoryDecision.value))))return
  const decision=memoryDecision.value
  memoryReview.value=null;memoryDecision.value=''
  const result=await send({type:cancel?'cancelMemoryCandidate':'confirmMemoryCandidate',memoryId:r.memoryId,ticket:r.ticket,...(!cancel&&{decision})});g()
  if(!cancel){memoryList.value=null;notice.value=result.status==='active'?'候选已采用，原始消息保留。':'候选已舍弃，原始消息保留。'}
})}
async function inspectTiming(){
  if(!enabled.value||busy.value||memoryReview.value)return
  const t=capture();setBusy(true);notice.value=''
  try{const rule=await t.api.inspectTiming(t.scope,t.guard);t.guard();timing.value=rule;waitEnabled.value=rule.enabled;waitMs.value=rule.waitMs
    deferred.value=await t.api.inspectDeferred(t.scope,t.guard);t.guard()}
  catch{if(t.current()){timing.value=null;deferred.value=null;notice.value='回复时间未能读取。'}}
  finally{if(t.current())setBusy(false)}
}
async function saveTiming(){
  if(!enabled.value||busy.value||memoryReview.value||!timing.value||!Number.isSafeInteger(waitMs.value)||waitMs.value<1000||waitMs.value>30000)return
  const t=capture(),old=timing.value;setBusy(true);notice.value=''
  try{
    const result=await t.api.setTiming(t.scope,old.revision,waitEnabled.value,waitMs.value,t.guard);t.guard()
    timing.value=result;notice.value='延迟回复设置已保存。'
  }catch{if(t.current()){timing.value=null;notice.value='保存未确认，请重新读取。'}}
  finally{if(t.current())setBusy(false)}
}
async function cancelPending(){
  if(!enabled.value||busy.value||memoryReview.value||deferred.value?.status!=='pending')return
  const t=capture(),id=deferred.value.sourceId;setBusy(true)
  try{deferred.value=await t.api.cancelDeferred(t.scope,id,t.guard);t.guard();notice.value='已重新核对等待任务。原始消息保留。'}
  catch{if(t.current()){deferred.value=null;notice.value='取消未确认，请先重新读取。'}}
  finally{if(t.current())setBusy(false)}
}
async function saveGroup(){
  if(!enabled.value||busy.value||memoryReview.value||!group.value||!Number.isSafeInteger(maxSpeakers.value)||!Number.isSafeInteger(maxMessages.value)
    ||maxSpeakers.value<1||maxSpeakers.value>8||maxMessages.value<maxSpeakers.value||maxMessages.value>32
    ||maxSpeakers.value===group.value.maxSpeakers&&maxMessages.value===group.value.maxMessages)return
  const t=capture(),prior=group.value;setBusy(true);notice.value=''
  try{const row=await t.api.setGroup(t.scope,prior.revision,maxSpeakers.value,maxMessages.value,t.guard);t.guard();group.value=row;notice.value='群聊限制已保存。'}
  catch{if(t.current()){group.value=null;notice.value='群聊限制未确认，请先重新检查。'}}
  finally{if(t.current())setBusy(false)}
}
</script>
<template>
  <section v-if="store.bindings?.messageControls" aria-label="消息和群聊管理" :aria-busy="busy">
    <fieldset v-if="editable.length" :disabled="!enabled||busy||!!memoryReview">
      <legend>选择自己的消息</legend>
      <button v-for="row in editable" :key="row.id" type="button" data-test="p7-product-message-choice" :data-message-id="row.id"
        :aria-pressed="messageId===row.id" @click="messageId=row.id;record=null;deleting=false">{{ row.content.slice(0,80) }}</button>
    </fieldset>
    <button v-if="editable.length" type="button" data-test="p7-product-message-inspect" :disabled="!enabled||busy||!messageId" @click="inspect">编辑或删除</button>
    <div v-if="record">
      <textarea v-model="text" data-test="p7-product-message-content" maxlength="4000" :disabled="busy||!enabled||deleting" aria-label="消息内容" />
      <label><input v-model="deleting" :disabled="busy||!enabled" type="checkbox">确认删除这条消息</label>
      <button type="button" data-test="p7-product-message-save" :disabled="busy||!enabled||(!deleting&&(!text.trim()||text===record.content))" @click="save">{{ deleting?'确认删除':'保存修改' }}</button>
      <button type="button" :disabled="busy" @click="record=null;deleting=false">取消</button>
    </div>
    <button type="button" data-test="p7-product-timing-inspect" :disabled="!enabled||busy||!!memoryReview" @click="inspectTiming">回复时间与等待任务</button>
    <fieldset v-if="timing" :disabled="!enabled||busy||!!memoryReview">
      <label><input v-model="waitEnabled" type="checkbox">根据当前角色活动延迟回复</label>
      <label>等待毫秒<input v-model.number="waitMs" type="number" min="1000" max="30000" step="1000"></label>
      <button type="button" @click="saveTiming">保存回复时间</button>
      <p v-if="deferred">当前任务：{{ deferred.status }}</p>
      <button v-if="deferred?.status==='pending'" type="button" @click="cancelPending">取消等待回复</button>
    </fieldset>
    <button type="button" data-test="p7-product-group-limits" :disabled="!enabled||busy" @click="inspectGroup">群聊发言限制</button>
    <form v-if="group" @submit.prevent="saveGroup">
      <label>最多角色数<input v-model.number="maxSpeakers" type="number" min="1" max="8" :disabled="busy||!enabled"></label>
      <label>最多消息数<input v-model.number="maxMessages" type="number" :min="maxSpeakers" max="32" :disabled="busy||!enabled"></label>
      <button type="submit" :disabled="busy||!enabled">确认保存限制</button>
    </form>
    <button type="button" :disabled="!enabled||busy" @click="loadOrganizers()">整理原文与候选记忆</button>
    <fieldset v-if="organizerOpen" :disabled="!enabled||busy">
      <legend>选择当前会话有权整理的角色</legend>
      <button v-for="a in organizers" :key="a.id" type="button" :aria-pressed="organizerActor===a.id" :disabled="!!memoryReview"
        @click="organizerActor=a.id;memoryList=null;memoryDecision=''">{{ a.title }}</button>
      <button v-if="organizerCursor!==null" type="button" @click="loadOrganizers(true)">更多角色</button>
      <button type="button" :disabled="!organizerActor" @click="organize('summary')">用已配置 AI 整理摘要</button>
      <button type="button" :disabled="!organizerActor" @click="organize('memory')">用已配置 AI 提取候选记忆</button>
      <p v-if="organizerResult">本次整理项数：{{ organizerResult.resultCount }}</p>
      <button type="button" :disabled="!organizerActor||!!memoryReview" @click="loadMemory()">查看候选记忆</button>
      <ul v-if="memoryList"><li v-for="entry in memoryList.entries" :key="entry.id"><button type="button" :disabled="!!memoryReview" @click="previewMemory(entry)">{{ entry.key }} · {{ entry.sourceCount }} 条来源</button></li></ul>
      <button v-if="memoryList?.cursor" type="button" :disabled="!!memoryReview" @click="loadMemory(true)">更多候选</button>
      <div v-if="memoryReview">
        <p>{{ memoryReview.root.key }}：{{ memoryReview.root.content }}</p>
        <p>原文来源 {{ memoryReview.root.sourceCount }} 条，冲突 {{ memoryReview.conflictCount }} 条，已核对 {{ memoryReview.reviewedCount }} 条。</p>
        <ul><li v-for="item in memoryReview.entries" :key="item.id">{{ item.id }} · {{ item.status }}</li></ul>
        <button v-if="memoryReview.more" type="button" @click="nextMemory">继续核对冲突</button>
        <template v-else>
          <label><input v-model="memoryDecision" type="radio" value="adopt">采用候选</label>
          <label><input v-model="memoryDecision" type="radio" value="dismiss">舍弃候选</label>
          <button type="button" :disabled="!memoryDecision" @click="finishMemory()">确认处理</button>
        </template>
        <button type="button" @click="finishMemory(true)">取消核对</button>
      </div>
    </fieldset>
    <p v-if="notice" role="status">{{ notice }}</p>
  </section>
</template>
