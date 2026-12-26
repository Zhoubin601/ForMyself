<script setup>
import {computed,onBeforeUnmount,ref,shallowRef,watch} from 'vue'
import {createKanataP7NativeWorldConsumer} from '../../application/kanataP7NativeWorldConsumer.js'
import {createKanataP7NativeSocialConsumer} from '../../application/kanataP7NativeSocialConsumer.js'
import {createKanataP7NativeContactConsumer} from '../../application/kanataP7NativeContactConsumer.js'
const props=defineProps({store:{type:Object,required:true},worldId:{type:String,default:''},disabled:Boolean})
const emit=defineEmits(['busy'])
const moduleId=ref('home'),binding=shallowRef(null),grant=ref(null),roleWorld=ref(''),roleWorlds=shallowRef([]),roleActors=shallowRef([]),roleCursor=ref(null),worldCursor=ref(null)
const activity=shallowRef(null),activityDraft=ref(null),policy=shallowRef(null),policyDraft=ref(null),actor=ref(''),activityActors=shallowRef([]),activityCursor=ref(null),usage=shallowRef(null)
const busy=ref(false),notice=ref(''),open=ref(false),insight=shallowRef(null)
const ruleEnabled=ref(false),ruleStatus=ref('')
const socialMode=ref(false),contactEnabled=ref(false),contactStatus=ref('')
let contactTimer=null,contactConsumer=null,contactEpoch=0,foregroundRun=false
const eventPage=shallowRef(null),eventDetail=shallowRef(null),eventMode=ref('ordinary'),godConfirm=ref(false)
const eventReview=shallowRef(null),eventReviewKind=ref(''),eventDecision=ref(''),correctEvent=ref(false),correctSummary=ref('')
let ruleTimer=null,ruleConsumer=null,ruleEpoch=0
const modules=[['home','首页'],['mood','心情'],['weight','体重'],['savings','储蓄'],['schedule','日程'],['todo','待办'],['reports','报告']]
const enabled=computed(()=>props.store.isDataLoaded&&!!props.store.bindings?.settings&&!props.disabled)
let generation=0,disposed=false
function setBusy(v){busy.value=v;emit('busy',v||!!eventReview.value)}
function clear(){generation++;binding.value=null;grant.value=null;roleWorld.value='';roleWorlds.value=[];roleActors.value=[];roleCursor.value=null;worldCursor.value=null;activity.value=null;activityDraft.value=null;policy.value=null;policyDraft.value=null;actor.value='';activityActors.value=[];activityCursor.value=null;usage.value=null;insight.value=null;eventPage.value=null;eventDetail.value=null;eventMode.value='ordinary';godConfirm.value=false;eventReview.value=null;eventReviewKind.value='';eventDecision.value='';correctEvent.value=false;correctSummary.value='';notice.value='';setBusy(false)}
watch(()=>[props.store.bindings,props.worldId],clear,{flush:'sync'})
function stopRules(){
  ruleEpoch++;ruleEnabled.value=false
  if(ruleTimer!==null){clearTimeout(ruleTimer);ruleTimer=null}
  ruleConsumer?.reset();ruleConsumer=null
}
function stopContact(){
  contactEpoch++;contactEnabled.value=false
  if(contactTimer!==null){clearTimeout(contactTimer);contactTimer=null}
  contactConsumer?.reset();contactConsumer=null
}
watch(()=>[props.store.bindings,props.store.isDataLoaded,props.store.foreground],()=>{stopRules();stopContact()},{flush:'sync'})
onBeforeUnmount(()=>{disposed=true;stopRules();stopContact();clear()})
function toggleRules(includeSocial=false){
  if(ruleEnabled.value){
    const stop=props.store.bindings?.settings?.stopForeground,active=foregroundRun
    stopRules();ruleStatus.value='前台规则已停止。'
    if(active){stopContact();void stop?.()}
    return
  }
  if(!enabled.value||!props.store.foreground||busy.value)return
  const owner=props.store.bindings,token=++ruleEpoch
  const current=()=>!disposed&&ruleEnabled.value&&ruleEpoch===token&&props.store.bindings===owner&&props.store.isDataLoaded&&props.store.foreground
  const guard=()=>{if(!current())throw Error('P7_RULE_OWNER_CHANGED')}
  ruleEnabled.value=true;socialMode.value=includeSocial;ruleStatus.value=includeSocial?'前台自治启用：按世界/角色开关和预算使用已配置模型。':'零场世界前台规则已启用；不会调用模型。'
  const consumer=includeSocial?createKanataP7NativeSocialConsumer({execute:(_module,command)=>owner.settings.execute(command,guard)}):createKanataP7NativeWorldConsumer({
    execute:(_module,command)=>owner.settings.execute(command,guard),
    command:worldId=>({type:'runProductRuleWorld',worldId}),
    code:'P7_PRODUCT_RULE_WORLD',
    verify:(worldId,r)=>r?.worldId===worldId&&['completed','not-needed'].includes(r.status)&&Number.isSafeInteger(r.windows)&&r.windows>=0&&r.windows<=1
       &&Number.isSafeInteger(r.ruleEvents)&&r.ruleEvents>=0&&r.ruleEvents<=16&&(r.windows!==0||r.ruleEvents===0),
  })
  ruleConsumer=consumer
  async function tick(){
    if(!current())return
    try{
      if(!props.disabled&&!busy.value&&!foregroundRun&&!eventReview.value&&!props.store.sendInProgress&&!props.store.pendingSource&&!props.store.hintBlocked){
        foregroundRun=true;setBusy(true)
        try{
          const result=await consumer.run({current});guard()
          if(result?.windows)ruleStatus.value='已完成一窗，新增 '+result.ruleEvents+' 条规则事件'+(includeSocial?'，实际交流 '+result.socialScenes+' 场。':'。')
        }finally{foregroundRun=false;setBusy(false)}
      }
    }catch{if(current()){stopRules();ruleStatus.value='规则结果未确认，已停止，不重复执行。'}return}
    if(current())ruleTimer=setTimeout(tick,30_000)
  }
  ruleTimer=setTimeout(tick,0)
}
function toggleContact(){
  if(contactEnabled.value){
    const stop=props.store.bindings?.settings?.stopForeground,active=foregroundRun
    stopContact();contactStatus.value='前台主动联系已停止。'
    if(active){stopRules();void stop?.()}
    return
  }
  if(!enabled.value||!props.store.foreground||busy.value)return
  const owner=props.store.bindings,token=++contactEpoch
  const current=()=>!disposed&&contactEnabled.value&&contactEpoch===token&&props.store.bindings===owner&&props.store.isDataLoaded&&props.store.foreground
  const guard=()=>{if(!current())throw Error('P7_CONTACT_OWNER_CHANGED')}
  contactEnabled.value=true;contactStatus.value='前台主动联系启用：按独立开关、真实时间及通知系统授权执行。'
  const consumer=createKanataP7NativeContactConsumer({execute:(_module,command)=>owner.settings.execute(command,guard)})
  contactConsumer=consumer
  async function tick(){
    if(!current())return
    try{
      if(!props.disabled&&!busy.value&&!foregroundRun&&!eventReview.value&&!props.store.sendInProgress&&!props.store.pendingSource&&!props.store.hintBlocked){
        foregroundRun=true;setBusy(true)
        try{const result=await consumer.run({current});guard();if(result?.status==='completed')contactStatus.value='原生主动消息已保存并核对。'}
        finally{foregroundRun=false;setBusy(false)}
      }
    }catch{if(current()){stopContact();contactStatus.value='主动联系结果未确认，已停止，不重复发送。'}return}
    if(current())contactTimer=setTimeout(tick,30_000)
  }
  contactTimer=setTimeout(tick,0)
}
function capture(){
  const token=generation,owner=props.store.bindings,w=props.worldId
  const current=()=>!disposed&&token===generation&&owner===props.store.bindings&&props.store.isDataLoaded&&w===props.worldId
  const guard=()=>{if(!current())throw Error('P7_SETTING_SCOPE_CHANGED')}
  return {worldId:w,current,guard,request:command=>owner.settings.execute(command,guard)}
}
async function perform(action,review=false){
  if(!enabled.value||busy.value||eventReview.value&&!review)return
  const t=capture();setBusy(true);notice.value=''
  try{await action(t);t.guard()}
  catch{if(t.current()){binding.value=null;grant.value=null;activity.value=null;activityDraft.value=null;policy.value=null;policyDraft.value=null;eventReview.value=null;eventReviewKind.value='';notice.value='结果未确认，请重新读取当前状态；不会自动重试。'}}
  finally{if(t.current())setBusy(false)}
}
function accept(row){binding.value=row;grant.value=row.role?{read:row.read,remember:row.remember,share:row.share}:null}
function changeModule(){binding.value=null;grant.value=null;insight.value=null;roleWorld.value='';roleActors.value=[];roleCursor.value=null}
function inspectBinding(){return perform(async t=>{const row=await t.request({type:'inspectLifeBinding',moduleId:moduleId.value});t.guard();accept(row)})}
function loadRoleWorlds(more=false){return perform(async t=>{
  const p=await t.request({type:'listWorlds',...(more&&worldCursor.value&&{cursor:worldCursor.value})});t.guard()
  roleWorlds.value=more?[...roleWorlds.value,...p.entries]:p.entries;worldCursor.value=p.cursor??null
})}
function loadRoleActors(w,more=false){return perform(async t=>{
  if(!roleWorlds.value.some(x=>x.id===w))return
  if(!more){roleWorld.value=w;roleActors.value=[];roleCursor.value=null}
  const p=await t.request({type:'listActors',worldId:w,...(more&&roleCursor.value&&{cursor:roleCursor.value})});t.guard()
  roleActors.value=more?[...roleActors.value,...p.entries]:p.entries;roleCursor.value=p.cursor??null
})}
function setBinding(selection,instanceId){return perform(async t=>{
  const prior=binding.value;if(!prior||prior.moduleId!==moduleId.value)return
  if(selection==='actor'&&!roleActors.value.some(x=>x.id===instanceId))return
  const result=await t.request({type:'setLifeBinding',moduleId:moduleId.value,bindingRevision:prior.bindingRevision,selection,
    ...(selection==='actor'?{worldId:roleWorld.value,instanceId}:{})})
  t.guard();const checked=await t.request({type:'inspectLifeBinding',moduleId:moduleId.value});t.guard()
  if(JSON.stringify(result.projection)!==JSON.stringify(checked))throw Error('P7_BINDING_READBACK')
  accept(checked);notice.value='角色绑定已保存并核对。'
})}
function saveGrant(){return perform(async t=>{
  const prior=binding.value,draft=grant.value
  if(!prior?.role||!draft)return
  const result=await t.request({type:'setLifeGrant',moduleId:prior.moduleId,bindingRevision:prior.bindingRevision,grantRevision:prior.grantRevision,...draft})
  t.guard();const checked=await t.request({type:'inspectLifeBinding',moduleId:prior.moduleId});t.guard()
  if(JSON.stringify(result.projection)!==JSON.stringify(checked)||checked.role?.worldId!==prior.role.worldId||checked.role?.instanceId!==prior.role.instanceId)throw Error('P7_GRANT_READBACK')
  accept(checked);notice.value='角色权限已保存并核对。'
})}
function activityCommand(w,a){return a?{type:'inspectActorActivity',worldId:w,actorId:a}:{type:'inspectWorldActivity',worldId:w}}
function acceptActivity(row){activity.value=row.projection;const a=row.projection.actor??row.projection.world;activityDraft.value={autonomyEnabled:a.autonomyEnabled,proactiveEnabled:a.proactiveEnabled,...(!row.projection.actor&&{notificationsEnabled:a.notificationsEnabled})}}
function inspectActivity(a=''){return perform(async t=>{
  if(!t.worldId||a&&!activityActors.value.some(x=>x.id===a))return
  actor.value=a;const row=await t.request(activityCommand(t.worldId,a));t.guard();acceptActivity(row)
  const p=await t.request({type:'listActors',worldId:t.worldId});t.guard();activityActors.value=p.entries;activityCursor.value=p.cursor??null
  policy.value=null;policyDraft.value=null
})}
function moreActors(){return perform(async t=>{if(!activityCursor.value)return;const p=await t.request({type:'listActors',worldId:t.worldId,cursor:activityCursor.value});t.guard();activityActors.value=[...activityActors.value,...p.entries];activityCursor.value=p.cursor??null})}
function saveActivity(){return perform(async t=>{
  const prior=activity.value,d=activityDraft.value;if(!prior||!d)return
  const cmd=prior.actor?{type:'setActorActivity',worldId:t.worldId,worldRevision:prior.world.worldRevision,actorId:prior.actor.id,actorRevision:prior.actor.revision,...d}
    :{type:'setWorldActivity',worldId:t.worldId,worldRevision:prior.world.worldRevision,...d}
  const result=await t.request(cmd);t.guard();const checked=await t.request(activityCommand(t.worldId,actor.value));t.guard()
  if(JSON.stringify(result.projection)!==JSON.stringify(checked.projection))throw Error('P7_ACTIVITY_READBACK')
  acceptActivity(checked);policy.value=null;policyDraft.value=null;notice.value='活动开关已保存并核对。'
})}
function inspectPolicy(){return perform(async t=>{if(!t.worldId)return;const p=await t.request({type:'inspectWorldPolicy',worldId:t.worldId});t.guard();policy.value=p.projection;policyDraft.value={...p.projection.fields}})}
function savePolicy(){return perform(async t=>{
  const prior=policy.value,d=policyDraft.value;if(!prior||!d)return
  const result=await t.request({type:'setWorldPolicy',worldId:t.worldId,worldRevision:prior.world.worldRevision,policyRevision:prior.policyRevision,...d})
  t.guard();const checked=await t.request({type:'inspectWorldPolicy',worldId:t.worldId});t.guard()
  if(JSON.stringify(result.projection)!==JSON.stringify(checked.projection))throw Error('P7_POLICY_READBACK')
  policy.value=checked.projection;policyDraft.value={...checked.projection.fields};activity.value=null;activityDraft.value=null;notice.value='世界策略已保存并核对。'
})}
function runInsight(){return perform(async t=>{
  const module=moduleId.value
  insight.value=null
  const result=await t.request({type:'runProductLifeInsight',moduleId:module});t.guard()
  if(module!==moduleId.value)throw Error('P7_LIFE_SCOPE_CHANGED')
  insight.value=result
  if(result.status!=='succeeded')notice.value='未生成分析。请确认角色授权、数据和模型设置，不会自动重试。'
})}
function readEvents(mode='ordinary',more=false){
  if(eventReview.value)return
  if(mode==='god'&&eventMode.value!=='god'&&!godConfirm.value){godConfirm.value=true;return}
  return perform(async t=>{
    if(!t.worldId)return
    const prior=more?eventPage.value:null
    if(more&&(!prior||prior.mode!==mode||prior.worldId!==t.worldId||prior.before===undefined))return
    eventMode.value=mode;godConfirm.value=false;eventDetail.value=null
    if(!more)eventPage.value=null
    const page=await t.request({type:'listWorldActivity',worldId:t.worldId,mode,...(more&&{before:prior.before})});t.guard()
    if(prior&&page.entries.some(row=>prior.entries.some(old=>old.id===row.id)))throw Error('P7_EVENT_PAGE_DUPLICATE')
    eventPage.value={...page,entries:prior?[...prior.entries,...page.entries]:page.entries}
  })
}
function inspectEvent(row){return perform(async t=>{
  if(eventReview.value||eventMode.value!=='god'||!eventPage.value?.entries.some(e=>e.id===row.id&&(e.privateScene||e.groupScene)))return
  eventDetail.value=await t.request({type:row.groupScene?'inspectGroupActivityLink':'inspectPrivateActivityScene',worldId:t.worldId,mode:'god',eventId:row.id});t.guard()
})}
function previewEvent(row){return perform(async t=>{
  if(eventReview.value||eventMode.value!=='god'||!eventPage.value?.entries.some(e=>e.id===row.id&&e.revision===row.revision)||row.status==='revoked')return
  const candidate=row.status==='candidate'
  eventDetail.value=null;eventReviewKind.value=candidate?'candidate':'history';eventDecision.value='';correctEvent.value=false;correctSummary.value=''
  eventReview.value=await t.request({type:candidate?'previewCandidateEvent':'previewWorldEventReview',mode:'god',worldId:t.worldId,eventId:row.id,...(candidate&&{revision:row.revision})});t.guard()
})}
function nextEventReview(){return perform(async t=>{
  const r=eventReview.value;if(eventReviewKind.value!=='history'||!r?.more)return
  const page=await t.request({type:'nextWorldEventReview',mode:'god',worldId:t.worldId,eventId:r.eventId,ticket:r.ticket});t.guard()
  if(page.entries.some(e=>r.entries.some(old=>old.id===e.id)))throw Error('P7_EVENT_REVIEW_DUPLICATE')
  eventReview.value={...page,entries:[...r.entries,...page.entries]}
},true)}
function finishEventReview(cancel=false){return perform(async t=>{
  const r=eventReview.value,kind=eventReviewKind.value;if(!r||!kind)return
  if(!cancel&&kind==='history'&&(r.more||r.uncertainCount>0&&!eventDecision.value||correctEvent.value&&!correctSummary.value.trim()))return
  const candidate=kind==='candidate',type=candidate?(cancel?'cancelCandidateEvent':'confirmCandidateEvent'):(cancel?'cancelWorldEventReview':'confirmWorldEventReview')
  const fields=!candidate&&!cancel?{...(eventDecision.value&&{decision:eventDecision.value}),...(correctEvent.value&&{summary:correctSummary.value.trim()})}:{}
  // Consume the local confirmation before sending. Lost response requires
  // fetching current state, never resubmitting the same review.
  eventReview.value=null;eventReviewKind.value=''
  await t.request({type,mode:'god',worldId:t.worldId,eventId:r.eventId,ticket:r.ticket,...fields});t.guard()
  if(!cancel){
    eventPage.value=await t.request({type:'listWorldActivity',mode:'god',worldId:t.worldId});t.guard()
    notice.value='活动处理已提交并重新读取。'
  }
},true)}
function inspectUsage(){return perform(async t=>{usage.value=await t.request({type:'inspectUsageTotals'});t.guard()})}
</script>
<template>
  <section v-if="store.bindings?.settings" aria-label="角色授权和活动设置" :aria-busy="busy">
    <button type="button" :disabled="!enabled||busy" @click="open=!open">{{ open?'关闭角色与活动设置':'角色与活动设置' }}</button>
    <div v-if="open">
      <button v-if="!ruleEnabled" type="button" :disabled="!enabled||busy" @click="toggleRules(false)">启用零场世界前台规则（不调用模型）</button>
      <button v-if="!ruleEnabled" type="button" :disabled="!enabled||busy" @click="toggleRules(true)">启用自主交流（按开关使用已配置 AI）</button>
      <button v-if="ruleEnabled" type="button" @click="toggleRules(false)">{{ socialMode?'停止自主交流':'停止零场世界前台规则' }}</button>
      <button type="button" :disabled="!contactEnabled&&(!enabled||busy)" :aria-pressed="contactEnabled" @click="toggleContact">{{ contactEnabled?'停止主动联系':'启用主动联系（按授权使用已配置 AI）' }}</button>
      <p v-if="ruleStatus" role="status">{{ ruleStatus }}</p><p v-if="contactStatus" role="status">{{ contactStatus }}</p>
      <h3>生活角色与授权</h3>
      <fieldset :disabled="!enabled||busy"><legend>选择生活模块</legend>
        <button v-for="[id,label] in modules" :key="id" type="button" :aria-pressed="moduleId===id" @click="moduleId=id;changeModule()">{{ label }}</button>
      </fieldset>
      <button type="button" data-test="p7-product-life-inspect" :disabled="!enabled||busy" @click="inspectBinding">读取当前设置</button>
      <div v-if="binding">
        <p>{{ binding.role?.name||'未选角色' }} · {{ binding.status }}</p>
        <button v-if="binding.read" data-test="p7-product-life-insight" type="button" :disabled="!enabled||busy" @click="runInsight">使用已配置 AI 分析本模块已授权资料</button>
        <p v-if="insight?.status==='succeeded'" data-test="p7-product-life-insight-result">{{ insight.body }}</p>
        <button type="button" :disabled="!enabled||busy" @click="setBinding('inherit')">继承全局</button>
        <button type="button" :disabled="!enabled||busy" @click="setBinding('none')">不选择角色</button>
        <button type="button" :disabled="!enabled||busy" @click="loadRoleWorlds()">选择世界角色</button>
        <button v-for="w in roleWorlds" :key="w.id" type="button" :disabled="!enabled||busy" @click="loadRoleActors(w.id)">{{ w.title }}</button>
        <button v-if="worldCursor" type="button" :disabled="!enabled||busy" @click="loadRoleWorlds(true)">更多世界</button>
        <button v-for="a in roleActors" :key="a.id" type="button" :disabled="!enabled||busy" @click="setBinding('actor',a.id)">{{ a.title }}</button>
        <button v-if="roleCursor" type="button" :disabled="!enabled||busy" @click="loadRoleActors(roleWorld,true)">更多角色</button>
        <fieldset v-if="grant" data-test="p7-product-life-grant-fields" :disabled="!enabled||busy">
          <label><input v-model="grant.read" type="checkbox">读取资料</label>
          <label><input v-model="grant.remember" type="checkbox">记忆资料</label>
          <label><input v-model="grant.share" type="checkbox">分享资料</label>
          <button type="button" data-test="p7-product-life-grant-save" @click="saveGrant">保存独立授权</button>
        </fieldset>
      </div>
      <template v-if="worldId">
        <h3>当前世界活动设置</h3>
        <button type="button" data-test="p7-product-activity-inspect" :disabled="!enabled||busy" @click="inspectActivity()">读取世界开关</button>
        <button v-for="a in activityActors" :key="a.id" type="button" :disabled="!enabled||busy" @click="inspectActivity(a.id)">{{ a.title }}</button>
        <button v-if="activityCursor" type="button" :disabled="!enabled||busy" @click="moreActors">更多角色</button>
        <fieldset v-if="activityDraft" data-test="p7-product-activity-fields" :disabled="!enabled||busy">
          <legend>{{ actor?'所选角色':'当前世界' }}</legend>
          <label><input v-model="activityDraft.autonomyEnabled" type="checkbox">自治</label>
          <label><input v-model="activityDraft.proactiveEnabled" type="checkbox">主动联系</label>
          <label v-if="!actor"><input v-model="activityDraft.notificationsEnabled" type="checkbox">系统通知</label>
          <button type="button" data-test="p7-product-activity-save" @click="saveActivity">保存开关</button>
        </fieldset>
        <button type="button" :disabled="!enabled||busy" @click="inspectPolicy">读取世界策略</button>
        <fieldset v-if="policyDraft" :disabled="!enabled||busy">
          <label>每日交流场数<input v-model.number="policyDraft.dailyDialogueLimit" type="number" min="0" max="4"></label>
          <label>补算上限（小时）<input v-model.number="policyDraft.maxCatchUpHours" type="number" min="1" max="24"></label>
          <div role="group" aria-label="自由度"><span>自由度</span>
            <button v-for="[value,label] in [['strict','严格'],['standard','标准'],['free','自由'],['unrestricted','不限制']]" :key="value" type="button"
              :aria-pressed="policyDraft.freedom===value" @click="policyDraft.freedom=value">{{ label }}</button></div>
          <label>静默开始（分钟）<input v-model.number="policyDraft.quietStartMinute" type="number" min="0" max="1439"></label>
          <label>静默结束（分钟）<input v-model.number="policyDraft.quietEndMinute" type="number" min="0" max="1439"></label>
          <div role="group" aria-label="交流方式"><span>交流方式</span>
            <button v-for="[value,label] in [['private','私聊'],['group','群聊']]" :key="value" type="button"
              :aria-pressed="policyDraft.socialChannel===value" @click="policyDraft.socialChannel=value">{{ label }}</button></div>
          <button type="button" @click="savePolicy">保存策略</button>
        </fieldset>
        <p>自治、主动联系、通知开关独立。只有前台启用的流程可调用配置模型；关闭后不重发之前的消息。</p>
        <h3>世界活动</h3>
        <button type="button" :disabled="!enabled||busy" @click="readEvents('ordinary')">普通视角</button>
        <button type="button" :disabled="!enabled||busy" @click="readEvents('god')">{{ godConfirm?'确认查看上帝视角':'上帝视角' }}</button>
        <button v-if="godConfirm" type="button" :disabled="busy" @click="godConfirm=false">取消</button>
        <ol v-if="eventPage">
          <li v-for="row in eventPage.entries" :key="row.id"><p>{{ row.summary }}</p><small>{{ row.status }} · {{ row.visibility }}</small>
            <button v-if="eventMode==='god'&&(row.privateScene||row.groupScene)" type="button" :disabled="!enabled||busy" @click="inspectEvent(row)">查看活动详情</button>
            <button v-if="eventMode==='god'&&row.status!=='revoked'" type="button" :disabled="!enabled||busy||!!eventReview" @click="previewEvent(row)">{{ row.status==='candidate'?'核对候选事件':'核对历史影响' }}</button>
          </li>
        </ol>
        <button v-if="eventPage?.before!==undefined" type="button" :disabled="!enabled||busy" @click="readEvents(eventMode,true)">更早活动</button>
        <pre v-if="eventDetail&&eventMode==='god'">{{ JSON.stringify(eventDetail,null,2) }}</pre>
        <fieldset v-if="eventReview" :disabled="!enabled||busy">
          <legend>{{ eventReviewKind==='candidate'?'候选事件确认':'历史撤销/更正影响' }}</legend>
          <template v-if="eventReviewKind==='candidate'">
            <p>{{ eventReview.projection.summary }}</p>
            <ul><li v-for="(effect,i) in eventReview.projection.effects" :key="i">{{ effect.targetType }} · {{ effect.path }} · {{ effect.operation }} {{ effect.value }}</li></ul>
            <button type="button" @click="finishEventReview()">确认提交候选事件</button>
          </template>
          <template v-else>
            <p>撤销 {{ eventReview.revokeCount }} 项，需核对 {{ eventReview.uncertainCount }} 项；已查看 {{ eventReview.reviewedCount }} 项。</p>
            <ul><li v-for="row in eventReview.entries" :key="row.id">{{ row.id }} · {{ row.disposition }} · {{ row.status }}</li></ul>
            <button v-if="eventReview.more" type="button" @click="nextEventReview">继续核对因果后继</button>
            <template v-else>
              <label v-if="eventReview.uncertainCount"><input v-model="eventDecision" type="radio" value="keep-independent">保留不确定后继</label>
              <label v-if="eventReview.uncertainCount"><input v-model="eventDecision" type="radio" value="mark-needs-review">标记待核对</label>
              <label><input v-model="correctEvent" type="checkbox">以新事件更正原历史</label>
              <textarea v-if="correctEvent" v-model="correctSummary" maxlength="2000" aria-label="更正事件说明" />
              <button type="button" :disabled="(eventReview.uncertainCount&&!eventDecision)||(correctEvent&&!correctSummary.trim())" @click="finishEventReview()">{{ correctEvent?'确认更正':'确认撤销' }}</button>
            </template>
          </template>
          <button type="button" @click="finishEventReview(true)">取消核对</button>
        </fieldset>
      </template>
      <button type="button" :disabled="!enabled||busy" @click="inspectUsage">读取用量统计</button>
      <details v-if="usage"><summary>用量明细</summary><pre>{{ JSON.stringify(usage,null,2) }}</pre></details>
      <p v-if="notice" role="status">{{ notice }}</p>
    </div>
  </section>
</template>
