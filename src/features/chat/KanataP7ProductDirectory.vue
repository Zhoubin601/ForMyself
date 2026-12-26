<script setup>
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'

const props=defineProps({store:{type:Object,required:true},worldId:{type:String,default:''},conversationId:{type:String,default:''},disabled:Boolean})
const emit=defineEmits(['busy','changed'])
const mode=ref(''),title=ref(''),entry=shallowRef(null),items=shallowRef([]),cursor=ref(null),chosen=ref([]),busy=ref(false),notice=ref('')
let epoch=0,disposed=false
const available=computed(()=>Boolean(props.store.isDataLoaded&&props.store.bindings?.directory&&!props.disabled))
function reset(){
  epoch++;mode.value='';title.value='';entry.value=null;items.value=[];cursor.value=null;chosen.value=[];notice.value='';busy.value=false;emit('busy',false)
}
const ticket=()=>{
  const token=epoch,bindings=props.store.bindings,worldId=props.worldId,conversationId=props.conversationId
  const current=()=>!disposed&&token===epoch&&props.store.isDataLoaded&&props.store.bindings===bindings&&worldId===props.worldId&&conversationId===props.conversationId
  return {current,guard:()=>{if(!current())throw Error('P7_DIRECTORY_SCOPE_CHANGED')},directory:bindings.directory,worldId,conversationId}
}
function setBusy(value){busy.value=value;emit('busy',value)}
watch(()=>[props.store.bindings,props.worldId,props.conversationId],reset,{flush:'sync'})
onBeforeUnmount(()=>{disposed=true;reset()})
async function readPage(more=false){
  if(!available.value||busy.value||!['attach','group'].includes(mode.value)||more&&cursor.value===null)return
  const t=ticket(),selection=mode.value;setBusy(true)
  try{
    const page=selection==='attach'?await t.directory.listCards(more?cursor.value:null,t.guard):
      await t.directory.listActors(t.worldId,more?cursor.value:null,t.guard)
    t.guard()
    items.value=more?[...items.value,...page.entries]:page.entries
    cursor.value=page.cursor??null
  }catch{if(t.current())notice.value='无法读取当前目录，请重新认证并核对。'}
  finally{if(t.current())setBusy(false)}
}
async function open(kind){
  if(!available.value||busy.value)return
  reset();mode.value=kind
  if(kind==='attach'||kind==='group'){await readPage();return}
  if(kind==='create')return
  const t=ticket();setBusy(true)
  try{
    const value=kind==='rename-world'?await t.directory.inspectWorld(t.worldId,t.guard):
      await t.directory.inspectConversation(t.worldId,t.conversationId,t.guard)
    t.guard();entry.value=value;title.value=value.title
  }catch{if(t.current())notice.value='当前名称未能确认，请重新核对。'}
  finally{if(t.current())setBusy(false)}
}
function toggle(id){
  if(busy.value||!items.value.some(row=>row.id===id))return
  chosen.value=chosen.value.includes(id)?chosen.value.filter(value=>value!==id):[...chosen.value,id]
}
async function submit(card=null){
  if(!available.value||busy.value)return
  const kind=mode.value,t=ticket(),name=title.value.trim()
  if(kind==='attach'){
    if(!card||!items.value.some(value=>value.id===card.id&&value.versionId===card.versionId))return
  }else if(!name||name.length>200||kind==='group'&&chosen.value.length<2||kind.startsWith('rename-')&&!entry.value)return
  setBusy(true);notice.value=''
  try{
    let receipt
    if(kind==='create')receipt=await t.directory.createWorld(name,t.guard)
    else if(kind==='attach')receipt=await t.directory.attachCard(t.worldId,card.id,card.versionId,t.guard)
    else if(kind==='group')receipt=await t.directory.createGroup(t.worldId,name,[...chosen.value],t.guard)
    else if(kind==='rename-world')receipt=await t.directory.renameWorld(t.worldId,name,entry.value.revision,t.guard)
    else if(kind==='rename-conversation')receipt=await t.directory.renameConversation(t.worldId,t.conversationId,name,entry.value.revision,t.guard)
    else return
    t.guard()
    reset();notice.value='已保存。';emit('changed',receipt)
  }catch{
    if(t.current()){
      // Do not allow repeating a create after the receipt goes missing.
      reset();notice.value='保存结果未确认。请重新读取目录核对，不要重复创建。'
    }
  }finally{if(t.current())setBusy(false)}
}
</script>
<template>
  <section v-if="store.bindings?.directory" aria-label="世界与角色管理" :aria-busy="busy">
    <div role="group" aria-label="目录操作">
      <button type="button" data-test="p7-product-world-create" :disabled="!available||busy" @click="open('create')">创建世界</button>
      <button v-if="worldId" type="button" data-test="p7-product-world-rename" :disabled="!available||busy" @click="open('rename-world')">重命名世界</button>
      <button v-if="worldId" type="button" data-test="p7-product-card-attach" :disabled="!available||busy" @click="open('attach')">加入角色</button>
      <button v-if="worldId" type="button" data-test="p7-product-group-create" :disabled="!available||busy" @click="open('group')">创建群聊</button>
      <button v-if="conversationId" type="button" data-test="p7-product-conversation-rename" :disabled="!available||busy" @click="open('rename-conversation')">重命名会话</button>
    </div>
    <form v-if="mode&&mode!=='attach'" @submit.prevent="submit()">
      <label>名称<input v-model="title" data-test="p7-product-directory-title" maxlength="200" :disabled="busy||!available"></label>
      <fieldset v-if="mode==='group'" :disabled="busy||!available">
        <legend>选择群聊成员（至少两人）</legend>
        <label v-for="actor in items" :key="actor.id"><input type="checkbox" :checked="chosen.includes(actor.id)" @change="toggle(actor.id)">{{ actor.title }}</label>
      </fieldset>
      <button type="submit" data-test="p7-product-directory-save" :disabled="busy||!available||!title.trim()||mode==='group'&&chosen.length<2||mode.startsWith('rename-')&&!entry">确认保存</button>
    </form>
    <ul v-if="mode==='attach'">
      <li v-for="card in items" :key="card.id">
        <button type="button" :disabled="busy||!available" data-test="p7-product-add-card" @click="submit(card)">{{ card.title }}</button>
      </li>
    </ul>
    <p v-if="['attach','group'].includes(mode)&&!busy&&!items.length">没有可选角色。</p>
    <button v-if="['attach','group'].includes(mode)&&cursor!==null" type="button" :disabled="busy||!available" @click="readPage(true)">加载更多</button>
    <button v-if="mode" type="button" :disabled="busy" @click="reset">取消</button>
    <p v-if="notice" role="status">{{ notice }}</p>
  </section>
</template>
