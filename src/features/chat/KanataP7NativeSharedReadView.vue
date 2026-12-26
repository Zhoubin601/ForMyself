<script setup>
import { onBeforeUnmount,onMounted,ref } from 'vue'
import { registerPlugin } from '@capacitor/core'
import { App } from '@capacitor/app'
import KanataP7SqliteView from './KanataP7SqliteView.vue'
import { createKanataP7NativeSharedReadStore } from '../../application/kanataP7NativeSharedReadStore.js'
import { observeKanataP7NativeChatActivity } from '../../application/kanataP7NativeChatHost.js'

const bridge=registerPlugin('KanataP7NativeChat')
const controller=createKanataP7NativeSharedReadStore({
  adopt:()=>bridge.adopt({}),
  execute:input=>bridge.execute(input),
  revoke:()=>bridge.revoke({}),
})
const {store}=controller
const status=ref('')
let stop
function activityBoundary(event){
  if(event.detail!==true&&event.detail!==false)return
  controller.resetLifecycle(event.detail)
  status.value='会话已锁定，请重新验证。'
}
async function unlock(){
  status.value=''
  if(!await controller.unlock()&&store.foreground)status.value='未能核验本地会话，请重新解锁。'
}
function lock(){void controller.lock().catch(()=>{});status.value='会话已锁定。'}
async function leave(){
  try{await controller.lock()}catch{status.value='未确认会话已关闭，请重新检查。';return}
  const url=new URL(window.location.href)
  url.searchParams.delete('p7NativeSharedRead')
  window.location.replace(url.href)
}
onMounted(()=>{
  window.addEventListener('kanata-p7-native-chat-lifecycle',activityBoundary)
  stop=observeKanataP7NativeChatActivity(controller,App)
})
onBeforeUnmount(()=>{
  window.removeEventListener('kanata-p7-native-chat-lifecycle',activityBoundary)
  stop?.();controller.dispose()
})
</script>
<template>
  <main data-test="p7-native-shared-read-view">
    <h1>彼方 · 原生会话</h1>
    <p>使用现有 SQLite 产品视图只读核对。此候选没有正式写入和模型调用权限。</p>
    <p v-if="status || store.revoked" role="status">{{ store.revoked ? '会话已失效，请重新原生认证，不会回退旧存储。' : status }}</p>
    <button v-if="!store.isDataLoaded" data-test="p7-shared-native-unlock" type="button" :disabled="!store.foreground||store.unlocking" @click="unlock">原生密码解锁</button>
    <button v-else data-test="p7-shared-native-lock" type="button" @click="lock">锁定</button>
    <button data-test="p7-shared-native-back" type="button" :disabled="store.unlocking" @click="leave">返回验收控制台</button>
    <KanataP7SqliteView v-if="store.isDataLoaded" :store="store" :is-visible="store.foreground" />
  </main>
</template>
