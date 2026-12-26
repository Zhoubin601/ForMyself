<script setup>
import { onBeforeUnmount,onMounted,ref,watch } from 'vue'
import { Capacitor,registerPlugin } from '@capacitor/core'
import { App } from '@capacitor/app'
import KanataP7SqliteView from './KanataP7SqliteView.vue'
import SettingsView from '../../components/SettingsView.vue'
import { createKanataP7NativeActiveSettings } from '../../application/kanataP7NativeActiveSettings.js'
import { createKanataP7NativeSharedReadStore } from '../../application/kanataP7NativeSharedReadStore.js'
import { createSignedNativeReplyFixtureCompletion,createProductNativeReplyCompletion } from '../../platform/ai/signedNativeReplyFixtureCompletion.js'
import { observeKanataP7NativeChatActivity } from '../../application/kanataP7NativeChatHost.js'

const props=defineProps({productIntegration:{type:Boolean,default:false}})
const bridge=registerPlugin('KanataP7NativeChat')
// Only the already signed native candidate document can select this mode.
// Opaque recovery hints are not storage authority or chat content.
const parameters=new URLSearchParams(globalThis.location.search)
const writeCandidate=props.productIntegration||parameters.get('p7NativeSharedWrite')==='1'
const replyCandidate=!props.productIntegration&&writeCandidate&&parameters.get('p7NativeSharedReply')==='1'
// Signed disposable fixture only: exercise lost renderer acknowledgement
// after the actual native save, never fake a write or enable production.
let dropCommitReceipt=!props.productIntegration&&writeCandidate&&parameters.get('p7DropSourceCommitReceipt')==='1'
const controller=createKanataP7NativeSharedReadStore({
  adopt:()=>bridge.adopt({}),
  async execute(input){
    const result=await bridge.execute(input)
    if(dropCommitReceipt&&input.command?.type==='commitSourceSend'){
      dropCommitReceipt=false
      throw Error('P7_SIGNED_FIXTURE_DROPPED_SOURCE_RECEIPT')
    }
    return result
  },
  revoke:()=>bridge.revoke({}),
},{sourceWriteCandidate:writeCandidate,productPreset:props.productIntegration,...(props.productIntegration?{completeForPrepared:createProductNativeReplyCompletion}:replyCandidate?{completeForPrepared:createSignedNativeReplyFixtureCompletion}:{})})
const {store}=controller
const settingsOpen=ref(false)
const settings=writeCandidate?createKanataP7NativeActiveSettings({
  bridge,portable:Capacitor.isPluginAvailable('KanataP7NativePortableSettings')?registerPlugin('KanataP7NativePortableSettings'):null,
  retireChat:()=>controller.lock(),
}):null
watch(()=>[store.foreground,settingsOpen.value],([foreground,open])=>settings?.setForeground(foreground&&open),{flush:'sync'})
function openSettings(){
  if(!settings||settingsOpen.value||store.unlocking||store.sendInProgress||!store.foreground||store.pendingSource||store.hintBlocked)return
  settingsOpen.value=true
}
function closeSettings(){
  if(settings?.state.busy)return
  settingsOpen.value=false
  if(props.productIntegration&&store.foreground)void checkProductReady()
}
const status=ref('')
const productEditing=ref(false)
async function configureProductProvider(){
  if(!props.productIntegration||productEditing.value||!store.foreground||!store.isDataLoaded
    ||store.sendInProgress||store.pendingSource||store.hintBlocked)return
  productEditing.value=true;status.value=''
  try{
    const result=await bridge.configureProductProvider({})
    const state=result?.state
    status.value=state==='SAVED'?'模型配置已保存，请重新认证。':state==='RECOVERED'?'上次配置已核对，重新认证后可继续。':state==='CANCELLED'?'已取消。':'模型配置待核对，请重新认证后检查。'
  }catch{status.value='模型配置未确认，请重新认证后核对。'}
  finally{await controller.lock().catch(()=>{});productEditing.value=false}
}
async function importProductCard(){
  if(!props.productIntegration||productEditing.value||!store.foreground||!store.isDataLoaded
    ||store.sendInProgress||store.pendingSource||store.hintBlocked)return
  productEditing.value=true;status.value='请在原生窗口认证，然后选择角色卡。'
  try{
    await controller.lock()
    const result=await bridge.importProductCard({})
    status.value=result?.state==='IMPORTED'?'角色卡已导入，请重新解锁后加入世界。':'导入未确认，请重新读取角色库。'
  }catch{status.value='导入未确认，请重新解锁核对角色库，不要重复导入。'}
  finally{productEditing.value=false;if(store.foreground)void checkProductReady()}
}
async function editProductVault(manage){
  if(!props.productIntegration||productEditing.value||!store.foreground||!store.isDataLoaded
    ||store.sendInProgress||store.pendingSource||store.hintBlocked)return
  productEditing.value=true;status.value='请在原生窗口认证并管理密码记录。'
  try{
    await controller.lock()
    const result=await (manage?bridge.vaultManage({}):bridge.vaultEditor({}))
    status.value=result?.state==='SAVED'?'密码记录已保存并核对，请重新解锁。':result?.state==='VIEWED'?'密码读取窗口已关闭，请重新解锁。':'未确认修改，请重新解锁后核对。'
  }catch{status.value='未确认修改，请重新解锁后核对，不要重复提交。'}
  finally{productEditing.value=false;if(store.foreground)void checkProductReady()}
}
const productReady=ref(false),productProbing=ref(false),productPhase=ref("BLOCKED"),freshBusy=ref(false)
let probeEpoch=0
async function checkProductReady(){
  if(!props.productIntegration||!store.foreground||store.isDataLoaded||productProbing.value||productEditing.value)return
  const token=++probeEpoch
  productReady.value=false;productPhase.value="BLOCKED";productProbing.value=true
  try{
    await controller.lock()
    if(token!==probeEpoch||!store.foreground)return
    const result=await bridge.probe({})
    if(token===probeEpoch&&store.foreground&&result&&Object.keys(result).length===1){
      productReady.value=result.state==='PRODUCT_READY'
      productPhase.value=['PRODUCT_READY','PRODUCT_FRESH_AVAILABLE','PRODUCT_ENROLLMENT_FINALIZE','PRODUCT_LEGACY_MIGRATION_AVAILABLE','PRODUCT_LEGACY_CANDIDATE_PRESENT','PRODUCT_LEGACY_FINALIZE','PRODUCT_ROTATION_RECOVER_PREVIOUS','PRODUCT_ROTATION_RECOVER_TARGET','PRODUCT_RESTORE_PREPARED','PRODUCT_RESTORE_DECIDED','PRODUCT_RESTORE_RECOVER_PREVIOUS'].includes(result.state)?result.state:'BLOCKED'
    }
  }catch{if(token===probeEpoch)productReady.value=false}
  finally{if(token===probeEpoch)productProbing.value=false}
}
async function enrollProduct(){
  if(!props.productIntegration||!store.foreground||freshBusy.value||productProbing.value
    ||!['PRODUCT_FRESH_AVAILABLE','PRODUCT_ENROLLMENT_FINALIZE','PRODUCT_LEGACY_MIGRATION_AVAILABLE','PRODUCT_LEGACY_CANDIDATE_PRESENT','PRODUCT_LEGACY_FINALIZE'].includes(productPhase.value))return
  const phase=productPhase.value;freshBusy.value=true;status.value='请在 Android 原生窗口确认主密码。'
  try{
    await controller.lock()
    if(!store.foreground)return
    if(phase==='PRODUCT_FRESH_AVAILABLE')await bridge.enrollFresh({})
    else if(phase==='PRODUCT_ENROLLMENT_FINALIZE')await bridge.activateFresh({})
    else if(phase==='PRODUCT_LEGACY_MIGRATION_AVAILABLE')await bridge.stageLegacyMigration({})
    else if(phase==='PRODUCT_LEGACY_CANDIDATE_PRESENT')await bridge.publishLegacyMigration({})
    else await bridge.activateLegacyMigration({})
  }catch{status.value='首次建库状态未确认，请先重新核对。'}
  finally{freshBusy.value=false;if(store.foreground)void checkProductReady()}
}
watch(()=>store.foreground,active=>{
  if(!props.productIntegration)return
  if(!active){probeEpoch++;productReady.value=false;productPhase.value="BLOCKED";productProbing.value=false}
  else if(!freshBusy.value)void checkProductReady()
},{flush:'sync'})
let stop
function activityBoundary(event){
  if(event.detail!==true&&event.detail!==false)return
  controller.resetLifecycle(event.detail)
  status.value='会话已锁定，请重新验证。'
}
async function unlock(){
  if(settingsOpen.value||productEditing.value||(props.productIntegration&&!productReady.value))return
  status.value=''
  if(!await controller.unlock()&&store.foreground)status.value='未能核验本地会话，请重新解锁。'
}
function lock(){void controller.lock().catch(()=>{});status.value='会话已锁定。'}
const checking=ref(false)
async function reconcilePending(){
  if(checking.value)return
  checking.value=true
  try{
    status.value=await controller.reconcilePending()?'已在同一原生会话找到源消息，不需要重复发送。':'尚未确认保存结果，请勿重复发送。'
  }finally{checking.value=false}
}
async function leave(){
  if(settings?.state.busy)return
  try{await controller.lock()}catch{status.value='未确认会话已关闭，请重新检查。';return}
  const url=new URL(window.location.href)
  url.searchParams.delete('p7NativeSharedRead');url.searchParams.delete('p7NativeSharedWrite');url.searchParams.delete('p7NativeSharedReply');url.searchParams.delete('p7DropSourceCommitReceipt')
  window.location.replace(url.href)
}
onMounted(()=>{
  window.addEventListener('kanata-p7-native-chat-lifecycle',activityBoundary)
  stop=observeKanataP7NativeChatActivity(controller,App)
})
onBeforeUnmount(()=>{
  window.removeEventListener('kanata-p7-native-chat-lifecycle',activityBoundary)
  settings?.dispose();stop?.();controller.dispose()
})
</script>
<template>
  <main data-test="p7-native-shared-read-view">
    <h1>彼方 · 原生会话</h1>
    <p v-if="productIntegration">应用原生 Auth、SQLite、模型、密码库与改密接入候选。便携备份恢复需完成代表性 ARM 校准及正式参数审阅，当前尚未启用；不会使用测试格式。</p>
    <p v-else-if="replyCandidate">签名源消息与离线模型协议候选，不进行真实模型调用或开启正式发行。</p>
    <p v-else-if="writeCandidate">签名源消息保存候选：不调用模型，不生成回复，也不开放正式发行。</p>
    <p v-else>使用现有 SQLite 产品视图只读核对。此候选没有正式写入和模型调用权限。</p>
    <p v-if="store.hintBlocked" role="alert">待核对记录不可验证，已禁止新发送。</p>
    <section v-if="store.pendingSource" data-test="p7-shared-source-pending" :data-pending-message-id="store.pendingSource.messageId" role="alert">
      <p>消息保存结果尚未确认。请先核对，避免重复发送。</p>
      <button data-test="p7-shared-native-reconcile" type="button" :disabled="!store.isDataLoaded || store.hintBlocked || checking" @click="reconcilePending">核对源消息</button>
    </section>
    <p v-if="store.organizerNotice" role="status">{{store.organizerNotice}}</p>
    <p v-if="status || store.revoked" role="status">{{ store.revoked ? '会话已失效，请重新原生认证，不会回退旧存储。' : status }}</p>
    <p v-if="productIntegration && !productReady && !store.isDataLoaded" role="status">{{productPhase==='PRODUCT_FRESH_AVAILABLE'?'本地库尚未建立，请创建原生主密码。':productPhase==='PRODUCT_ENROLLMENT_FINALIZE'?'首次建库待确认，请在原生窗口继续。':productPhase==='PRODUCT_LEGACY_MIGRATION_AVAILABLE'?'检测到旧加密库，请创建并核验迁移候选，原库保留。':productPhase==='PRODUCT_LEGACY_CANDIDATE_PRESENT'?'迁移候选待验证和发布，请再次原生认证。':productPhase==='PRODUCT_LEGACY_FINALIZE'?'迁移已发布待确认，请原生核验并完成启用。':'现有正式 SQLite 状态未确认，不会使用旧存储。'}}</p>
    <button v-if="productIntegration && ['PRODUCT_FRESH_AVAILABLE','PRODUCT_ENROLLMENT_FINALIZE','PRODUCT_LEGACY_MIGRATION_AVAILABLE','PRODUCT_LEGACY_CANDIDATE_PRESENT','PRODUCT_LEGACY_FINALIZE'].includes(productPhase)" data-test="p7-product-enroll-fresh" type="button" :disabled="freshBusy || productProbing || !store.foreground" @click="enrollProduct">{{productPhase==='PRODUCT_FRESH_AVAILABLE'?'创建本地 SQLite 库':productPhase==='PRODUCT_ENROLLMENT_FINALIZE'?'继续完成建库':productPhase==='PRODUCT_LEGACY_MIGRATION_AVAILABLE'?'迁移旧库':productPhase==='PRODUCT_LEGACY_CANDIDATE_PRESENT'?'验证并发布迁移':'确认启用已迁移库'}}</button>
    <button v-if="productIntegration && !productReady && !store.isDataLoaded" data-test="p7-product-retry" :disabled="!store.foreground || productProbing || freshBusy" type="button" @click="checkProductReady">重新核对数据库</button>
    <button v-if="!settingsOpen && !store.isDataLoaded" data-test="p7-shared-native-unlock" type="button" :disabled="!store.foreground||store.unlocking||productEditing||(productIntegration&&!productReady)" @click="unlock">原生密码解锁</button>
    <button v-else-if="!settingsOpen" :disabled="productEditing" data-test="p7-shared-native-lock" type="button" @click="lock">锁定</button>
    <button v-if="productIntegration && store.isDataLoaded" data-test="p7-product-card-import" type="button" :disabled="productEditing || store.sendInProgress || !!store.pendingSource || store.hintBlocked" @click="importProductCard">导入角色卡</button>
    <button v-if="productIntegration && store.isDataLoaded" data-test="p7-product-provider-settings" type="button" :disabled="productEditing || store.sendInProgress || !!store.pendingSource || store.hintBlocked" @click="configureProductProvider">模型设置</button>
    <button v-if="productIntegration && store.isDataLoaded" data-test="p7-product-vault-add" type="button" :disabled="productEditing || store.sendInProgress || !!store.pendingSource || store.hintBlocked" @click="editProductVault(false)">新增密码记录</button>
    <button v-if="productIntegration && store.isDataLoaded" data-test="p7-product-vault-manage" type="button" :disabled="productEditing || store.sendInProgress || !!store.pendingSource || store.hintBlocked" @click="editProductVault(true)">管理密码库</button>
    <button v-if="settings && !settingsOpen" data-test="p7-shared-native-settings" type="button" :disabled="!store.foreground || productEditing || store.unlocking || store.sendInProgress || !!store.pendingSource || store.hintBlocked" @click="openSettings">设置</button>
    <button v-if="settingsOpen" type="button" data-test="p7-shared-settings-back" :disabled="settings.state.busy" @click="closeSettings">返回聊天</button>
    <button v-if="!productIntegration" data-test="p7-shared-native-back" type="button" :disabled="store.unlocking || settings?.state.busy" @click="leave">返回验收控制台</button>
    <SettingsView v-if="settingsOpen && settings" :native-controls="settings" />
    <KanataP7SqliteView v-else-if="store.isDataLoaded && !productEditing" :store="store" :is-visible="store.foreground" />
  </main>
</template>
