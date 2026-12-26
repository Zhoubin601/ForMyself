<script setup>
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
const props=defineProps({store:{type:Object,required:true},worldId:{type:String,required:true},conversationId:{type:String,required:true},messages:{type:Array,required:true},disabled:Boolean})
const emit=defineEmits(['busy','changed'])
const busy=ref(false),messageId=ref(''),record=shallowRef(null),text=ref(''),deleting=ref(false),notice=ref(''),group=shallowRef(null)
const maxSpeakers=ref(1),maxMessages=ref(1)
const organizers=shallowRef([]),organizerCursor=ref(null),organizerActor=ref(''),organizerOpen=ref(false),organizerResult=shallowRef(null)
let generation=0,disposed=false
const enabled=computed(()=>!disposed&&!props.disabled&&props.store.isDataLoaded&&!!props.store.bindings?.messageControls&&!!props.worldId&&!!props.conversationId)
const editable=computed(()=>props.messages.filter(row=>row.role==='user'&&!row.truncated))
function setBusy(v){busy.value=v;emit('busy',v)}
function clear(){generation++;messageId.value='';record.value=null;text.value='';deleting.value=false;group.value=null;organizers.value=[];organizerCursor.value=null;organizerActor.value='';organizerOpen.value=false;organizerResult.value=null;notice.value='';setBusy(false)}
watch(()=>[props.store.bindings,props.worldId,props.conversationId],clear,{flush:'sync'})
onBeforeUnmount(()=>{disposed=true;clear()})
function capture(){
  const token=generation,bindings=props.store.bindings,scope={worldId:props.worldId,conversationId:props.conversationId}
  const current=()=>!disposed&&token===generation&&props.store.isDataLoaded&&bindings===props.store.bindings&&scope.worldId===props.worldId&&scope.conversationId===props.conversationId
  return {api:bindings.messageControls,scope,current,guard:()=>{if(!current())throw Error('P7_CHAT_CONTROL_STALE')}}
}
async function inspect(){
  if(!enabled.value||busy.value||!editable.value.some(row=>row.id===messageId.value))return
  const t=capture(),id=messageId.value;setBusy(true);record.value=null;notice.value=''
  try{
    const value=await t.api.inspect(t.scope,id,t.guard);t.guard()
    if(id!==messageId.value||value.deleted)throw Error('P7_CHAT_CONTROL_STALE')
    record.value=value;text.value=value.content;deleting.value=false
  }catch{if(t.current())notice.value='无法核对原消息，请重新读取。'}
  finally{if(t.current())setBusy(false)}
}
async function save(){
  if(!enabled.value||busy.value||!record.value||record.value.messageId!==messageId.value)return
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
  if(!enabled.value||busy.value)return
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
  if(!enabled.value||busy.value||more&&organizerCursor.value===null)return
  const t=capture();setBusy(true);notice.value=''
  try{
    if(!more){organizerActor.value='';organizers.value=[];organizerResult.value=null;organizerOpen.value=true}
    const page=await t.api.listActors(t.scope.worldId,more?organizerCursor.value:null,t.guard);t.guard()
    organizers.value=more?[...organizers.value,...page.entries]:page.entries;organizerCursor.value=page.cursor??null
  }catch{if(t.current())notice.value='无法读取当前角色，请重新检查。'}
  finally{if(t.current())setBusy(false)}
}
async function organize(kind){
  if(!enabled.value||busy.value||!organizers.value.some(x=>x.id===organizerActor.value))return
  const t=capture(),actor=organizerActor.value;setBusy(true);notice.value='';organizerResult.value=null
  try{
    const result=await t.api.organize(t.scope,actor,kind,t.guard);t.guard()
    organizerResult.value=result
    notice.value=result.status==='completed'?'整理已保存并核对，原文保留。':result.status==='not-needed'?'没有符合条件的整理内容。':'整理未完成，原文保留。'
  }catch{if(t.current())notice.value='整理结果未确认，请重新核对，不会自动重试。'}
  finally{if(t.current())setBusy(false)}
}
async function saveGroup(){
  if(!enabled.value||busy.value||!group.value||!Number.isSafeInteger(maxSpeakers.value)||!Number.isSafeInteger(maxMessages.value)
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
    <label v-if="editable.length">选择自己的消息
      <select v-model="messageId" :disabled="!enabled||busy" @change="record=null;deleting=false">
        <option value="">请选择</option>
        <option v-for="row in editable" :key="row.id" :value="row.id">{{ row.content.slice(0,80) }}</option>
      </select>
    </label>
    <button v-if="editable.length" type="button" data-test="p7-product-message-inspect" :disabled="!enabled||busy||!messageId" @click="inspect">编辑或删除</button>
    <div v-if="record">
      <textarea v-model="text" data-test="p7-product-message-content" maxlength="4000" :disabled="busy||!enabled||deleting" aria-label="消息内容" />
      <label><input v-model="deleting" :disabled="busy||!enabled" type="checkbox">确认删除这条消息</label>
      <button type="button" data-test="p7-product-message-save" :disabled="busy||!enabled||(!deleting&&(!text.trim()||text===record.content))" @click="save">{{ deleting?'确认删除':'保存修改' }}</button>
      <button type="button" :disabled="busy" @click="record=null;deleting=false">取消</button>
    </div>
    <button type="button" data-test="p7-product-group-limits" :disabled="!enabled||busy" @click="inspectGroup">群聊发言限制</button>
    <form v-if="group" @submit.prevent="saveGroup">
      <label>最多角色数<input v-model.number="maxSpeakers" type="number" min="1" max="8" :disabled="busy||!enabled"></label>
      <label>最多消息数<input v-model.number="maxMessages" type="number" :min="maxSpeakers" max="32" :disabled="busy||!enabled"></label>
      <button type="submit" :disabled="busy||!enabled">确认保存限制</button>
    </form>
    <button type="button" :disabled="!enabled||busy" @click="loadOrganizers()">整理原文与候选记忆</button>
    <fieldset v-if="organizerOpen" :disabled="!enabled||busy">
      <legend>选择当前会话有权整理的角色</legend>
      <select v-model="organizerActor"><option value="">请选择</option><option v-for="a in organizers" :key="a.id" :value="a.id">{{ a.title }}</option></select>
      <button v-if="organizerCursor!==null" type="button" @click="loadOrganizers(true)">更多角色</button>
      <button type="button" :disabled="!organizerActor" @click="organize('summary')">用已配置 AI 整理摘要</button>
      <button type="button" :disabled="!organizerActor" @click="organize('memory')">用已配置 AI 提取候选记忆</button>
      <p v-if="organizerResult">本次整理项数：{{ organizerResult.resultCount }}</p>
    </fieldset>
    <p v-if="notice" role="status">{{ notice }}</p>
  </section>
</template>
