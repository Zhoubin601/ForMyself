<script setup>
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { Capacitor, registerPlugin } from '@capacitor/core'
import { App } from '@capacitor/app'
import { createKanataP7NativeChatSession } from '../../application/kanataP7NativeChatSession.js'
import {createKanataP7NativeDueConsumer} from '../../application/kanataP7NativeDueConsumer.js'
import {createKanataP7NativeContactConsumer} from '../../application/kanataP7NativeContactConsumer.js'
import {createKanataP7NativeSocialConsumer} from '../../application/kanataP7NativeSocialConsumer.js'
import {runKanataP7NativePostReplyOrganizers} from '../../application/kanataP7NativePostReplyOrganizers.js'
import { observeKanataP7NativeChatActivity } from '../../application/kanataP7NativeChatHost.js'
import { createDetailedCompletion } from '../../platform/ai/completion.js'
import {createSignedNativeReplyFixtureCompletion} from '../../platform/ai/signedNativeReplyFixtureCompletion.js'
import { runKanataP7NativeFullReply, runKanataP7NativeGroupReply, runKanataP7NativeDeferredReply, runKanataP7NativeDeferredGroupReply } from '../../application/kanataP7NativeFullReply.js'
import { runKanataP7NativeRoleReminder } from '../../application/kanataP7NativeRoleReminder.js'
import { runKanataP7NativeWeightInsight, runKanataP7NativeAdditionalLifeInsight, runKanataP7NativeRecurringLifeInsight, runKanataP7NativeAggregateLifeInsight } from '../../application/kanataP7NativeWeightInsight.js'
import { isRoleReminderModule,ROLE_REMINDER_TEMPLATES } from '../../services/kanataRoleReminderTemplates.js'
import { sha256Text } from '../../shared/crypto/sha256Text.js'

const bridge = registerPlugin('KanataP7NativeChat')
const portableSettings = registerPlugin('KanataP7NativePortableSettings')
const portableAvailable = Capacitor.isPluginAvailable('KanataP7NativePortableSettings')
const portableBusy = ref(false)
const portableStatus = ref('')
const portableImportReady = ref(false)
const cardImportStatus=ref('')
const cardImportBusy=ref(false)

let revocation = Promise.resolve()
const nativeSession = createKanataP7NativeChatSession({
  adopt: async () => { await revocation; return bridge.adopt({}) },
  execute: input => bridge.execute(input),
})
const foreground = ref(false)
const ready = ref(false)
// On the fresh-generation route only directory, read and source save are admitted.
const freshLimited = ref(false)
const freshEnrollmentAvailable=ref(false),freshEnrollmentSealed=ref(false)
const legacyMigrationAvailable=ref(false),legacyCandidatePresent=ref(false),legacyPublished=ref(false)
const freshRestoredLimited = ref(false)
const recoveryState = ref('')
const rotationState = ref('')
const rotationReady = ref(false)
const vaultStatus = ref('')
const vaultReady = ref(false)
const unlocked = ref(false)
const busy = ref(false)
const status = ref('正在确认本地数据库…')
const worlds = shallowRef([])
const presetAvailable=ref(false),presetConfirm=ref(false)
const conversations = shallowRef([])
const messages = shallowRef([])
const worldCursor = ref(null)
const conversationCursor = ref(null)
const world = ref('')
const conversation = ref('')
const conversationKind = ref('')
const draft = ref('')
const messageEdit=shallowRef(null)
const messageDraft=ref('')
function clearMessageEdit(){messageEdit.value=null;messageDraft.value=''}
const groupLimits=shallowRef(null)
const groupPolicyUncertainScope=shallowRef(null)
const groupPolicyReviewed=ref(false)
const groupLimitSpeakers=ref(2),groupLimitMessages=ref(8)
function clearGroupLimits(){groupLimits.value=null;groupLimitSpeakers.value=2;groupLimitMessages.value=8;groupPolicyReviewed.value=false}
const validGroupLimitDraft=computed(()=>Number.isSafeInteger(groupLimitSpeakers.value)&&groupLimitSpeakers.value>=1&&groupLimitSpeakers.value<=8
  &&Number.isSafeInteger(groupLimitMessages.value)&&groupLimitMessages.value>=groupLimitSpeakers.value&&groupLimitMessages.value<=32)

const titleEdit = shallowRef(null)
const titleDraft = ref('')
const directoryUncertain = ref(false)
const timingUncertainScope=shallowRef(null),timingReviewed=ref(false)
const activityUncertainScope=shallowRef(null),activityReviewed=ref(false)
const scheduleUncertainScope=shallowRef(null),scheduleReviewed=ref(false)
const policyUncertainScope=shallowRef(null),policyReviewed=ref(false)
const manualWindowPending=shallowRef(null),manualWindowReviewed=ref(false)
const eventReviewPending=shallowRef(null),eventReviewReviewed=ref(false)
const candidateReviewPending=shallowRef(null),candidateReviewReviewed=ref(false)
function acknowledgeDirectory(){
  if(busy.value||(groupPolicyUncertainScope.value&&!groupPolicyReviewed.value)||(timingUncertainScope.value&&!timingReviewed.value)||(activityUncertainScope.value&&!activityReviewed.value)||(scheduleUncertainScope.value&&!scheduleReviewed.value)||(policyUncertainScope.value&&!policyReviewed.value)||(manualWindowPending.value&&!manualWindowReviewed.value)||(eventReviewPending.value&&!eventReviewReviewed.value)||(candidateReviewPending.value&&!candidateReviewReviewed.value))return
  directoryUncertain.value=false;groupPolicyUncertainScope.value=null;groupPolicyReviewed.value=false;timingUncertainScope.value=null;timingReviewed.value=false;activityUncertainScope.value=null;activityReviewed.value=false;scheduleUncertainScope.value=null;scheduleReviewed.value=false;policyUncertainScope.value=null;policyReviewed.value=false;manualWindowPending.value=null;manualWindowReviewed.value=false;eventReviewPending.value=null;eventReviewReviewed.value=false;candidateReviewPending.value=null;candidateReviewReviewed.value=false;armDeferredTimer()
}
function clearTitleEdit(){titleEdit.value=null;titleDraft.value=''}
const cardPicker=ref(false)
const cards=shallowRef([])
const cardCursor=ref(null)
const selectedCard=shallowRef(null)
function clearCardPicker(){cardPicker.value=false;cards.value=[];cardCursor.value=null;selectedCard.value=null}
const usageRecorded=shallowRef(null)
const usageLabels=Object.freeze({chat:'对话',memory:'记忆',summary:'摘要',world:'世界',proactive:'主动联系',life:'生活联动',legacy:'历史分类'})
const moneyRange=cost=>cost&&cost.count?('¥'+cost.minimumCny.toFixed(6)+' ~ ¥'+cost.maximumCny.toFixed(6)):'无已结束可估算请求'
const lifeModule=ref('mood')
const lifeBinding=shallowRef(null)
const lifeReminder=shallowRef(null)
const weightInsight=shallowRef(null)
const lifeGrantDraft=ref(null)
const lifeRolePicker=ref(false)
const lifeRoleWorld=ref('')
const lifeRoleActors=shallowRef([])
const lifeRoleCursor=ref(null)
function clearLifeRolePicker(){
  lifeRolePicker.value=false;lifeRoleWorld.value='';lifeRoleActors.value=[];lifeRoleCursor.value=null
}
function acceptLifeProjection(proof){
  lifeBinding.value=proof
  lifeGrantDraft.value=proof?.role?{read:proof.read,remember:proof.remember,share:proof.share}:null
  lifeReminder.value=null;weightInsight.value=null
  clearLifeRolePicker()
}

const lifeModules=Object.freeze([
  ['home','首页'],['mood','心情'],['weight','体重'],['savings','省钱'],
  ['schedule','日程'],['todo','待办'],['reports','报告']
])
function chooseLifeModule(id){
  if(busy.value||!lifeModules.some(([module])=>module===id))return
  lifeModule.value=id;acceptLifeProjection(null)
}
const lifeBindingLabel=computed(()=>({
  unselected:'未选择角色',unavailable:'所选角色或私聊不可用',
  'permission-required':'角色已选择，尚无读取授权',ready:'角色与读取授权已验证',
})[lifeBinding.value?.status]||'')
const groupPicker=ref(false)
const groupTitle=ref('')
const actors=shallowRef([])
const actorCursor=ref(null)
const groupActors=shallowRef([])
let groupWorld=''
function clearGroupPicker(){groupPicker.value=false;groupTitle.value='';actors.value=[];actorCursor.value=null;groupActors.value=[];groupWorld=''}
// A lost commit response is never approval to resend. Retain only the uncertainty
// flag across reauthentication, not the previous message text or displayed data.
const uncertain = ref(false)
let uncertainScope = null
let uncertainMessageId = null
const reviewed = ref(false)
let epoch = 0
let disposed = false
let stopActivity
let providerAbort
const deferredView=shallowRef(null)
const deferredDelay=ref(5000)
const replyTiming=shallowRef(null),timingEnabled=ref(false),timingWait=ref(5000),timingError=ref('')
function clearReplyTiming(){replyTiming.value=null;timingEnabled.value=false;timingWait.value=5000;timingError.value='';timingReviewed.value=false}
const activityProjection=shallowRef(null),activityDraft=ref(null),activityActors=shallowRef([]),activityCursor=ref(null)
function clearActivityEditor(){clearScheduleEditor();clearWorldPolicy();clearManualWindow();activityProjection.value=null;activityDraft.value=null;activityActors.value=[];activityCursor.value=null;activityReviewed.value=false}
function acceptActivityProjection(receipt){
  const value=receipt.projection
  activityProjection.value=value
  const fields=value.actor||value.world
  activityDraft.value={autonomyEnabled:fields.autonomyEnabled,proactiveEnabled:fields.proactiveEnabled,
    ...(!value.actor&&{notificationsEnabled:fields.notificationsEnabled})}
}
const activityDraftChanged=computed(()=>{
  const prior=activityProjection.value?.actor||activityProjection.value?.world,d=activityDraft.value
  return Boolean(prior&&d&&(d.autonomyEnabled!==prior.autonomyEnabled||d.proactiveEnabled!==prior.proactiveEnabled
    ||(!activityProjection.value.actor&&d.notificationsEnabled!==prior.notificationsEnabled)))
})
const manualWindowConfirm=ref(false),manualWindowResult=shallowRef(null)
function clearManualWindow(){manualWindowConfirm.value=false;manualWindowResult.value=null;manualWindowReviewed.value=false}
const worldPolicy=shallowRef(null),policyDraft=ref(null)
function clearWorldPolicy(){worldPolicy.value=null;policyDraft.value=null;policyReviewed.value=false}
function acceptWorldPolicy(receipt){worldPolicy.value=receipt.projection;policyDraft.value={...receipt.projection.fields}}
function samePolicyFields(a,b){return a&&b&&a.dailyDialogueLimit===b.dailyDialogueLimit&&a.maxCatchUpHours===b.maxCatchUpHours
  &&a.freedom===b.freedom&&a.quietStartMinute===b.quietStartMinute&&a.quietEndMinute===b.quietEndMinute&&a.socialChannel===b.socialChannel}
const validPolicyDraft=computed(()=>{
  const p=policyDraft.value
  return Boolean(p&&Number.isSafeInteger(p.dailyDialogueLimit)&&p.dailyDialogueLimit>=0&&p.dailyDialogueLimit<=4
    &&Number.isSafeInteger(p.maxCatchUpHours)&&p.maxCatchUpHours>=1&&p.maxCatchUpHours<=24
    &&Number.isSafeInteger(p.quietStartMinute)&&p.quietStartMinute>=0&&p.quietStartMinute<1440
    &&Number.isSafeInteger(p.quietEndMinute)&&p.quietEndMinute>=0&&p.quietEndMinute<1440
    &&['strict','standard','free','unrestricted'].includes(p.freedom)&&['private','group'].includes(p.socialChannel))
})
const policyChanged=computed(()=>Boolean(worldPolicy.value&&policyDraft.value&&!samePolicyFields(worldPolicy.value.fields,policyDraft.value)))
const schedulePage=shallowRef(null),scheduleDraft=ref(null),scheduleDelete=shallowRef(null),scheduleReviewItem=shallowRef(null)
function clearScheduleEditor(){schedulePage.value=null;scheduleDraft.value=null;scheduleDelete.value=null;scheduleReviewItem.value=null;scheduleReviewed.value=false}
const scheduleDays=['一','二','三','四','五','六','日']
const localScheduleConflict=computed(()=>{
  const d=scheduleDraft.value
  return Boolean(d&&schedulePage.value?.entries.some(row=>row.id!==d.id&&(row.daysMask&d.daysMask)!==0
    &&row.startMinute<d.endMinute&&d.startMinute<row.endMinute))
})
const validScheduleDraft=computed(()=>{
  const d=scheduleDraft.value
  return Boolean(d&&Number.isSafeInteger(d.daysMask)&&d.daysMask>=1&&d.daysMask<=127
    &&Number.isSafeInteger(d.startMinute)&&d.startMinute>=0&&d.startMinute<1440&&Number.isSafeInteger(d.endMinute)
    &&d.endMinute>d.startMinute&&d.endMinute<=1440&& !localScheduleConflict.value&&d.location.trim()&&d.location.length<=200&&d.activity.trim()&&d.activity.length<=200)
})
function formatScheduleMinute(minute){return String(Math.floor(minute/60)).padStart(2,'0')+':'+String(minute%60).padStart(2,'0')}
function scheduleDayLabel(mask){return scheduleDays.filter((_,i)=>Boolean(mask&(1<<i))).join('、')}
function scheduleFieldsFrom(d){return {daysMask:d.daysMask,startMinute:d.startMinute,endMinute:d.endMinute,location:d.location,activity:d.activity,resting:d.resting}}
function sameScheduleFields(a,b){return a&&b&&JSON.stringify(scheduleFieldsFrom(a))===JSON.stringify(scheduleFieldsFrom(b))}
function scheduleProof(value){return sha256Text(JSON.stringify(scheduleFieldsFrom(value)))}
const validTimingWait=computed(()=>Number.isSafeInteger(timingWait.value)&&timingWait.value>=1000&&timingWait.value<=30000)

let deferredTimer
let dueTimer
const dueEnabled=ref(false)
const memoryCandidatePage=shallowRef(null)
const memoryReviewPage=shallowRef(null)
const memoryReviewDecision=ref(null)
const memoryReviewUncertain=shallowRef(null),memoryReviewChecked=shallowRef(null)
const contactEnabled=ref(false)
const socialEnabled=ref(false)
const postReplyOrganizerEnabled=ref(false)
function clearDueTimer(){if(dueTimer!==undefined)clearTimeout(dueTimer);dueTimer=undefined}
function clearDeferredTimer(){if(deferredTimer!==undefined)clearTimeout(deferredTimer);deferredTimer=undefined}
function clearDeferred(){clearDeferredTimer();deferredView.value=null;clearReplyTiming()}
const scopedDeferred=computed(()=>{
  const value=deferredView.value
  return value?.worldId===world.value&&value?.conversationId===conversation.value?value:null
})
const canDefer=computed(()=>canSave.value&&['private','group'].includes(conversationKind.value)&&ready.value)
const deferredBlocksImmediate=computed(()=>scopedDeferred.value?.sourceId===latestUserSource.value
  &&['pending','running','failed','cancelled'].includes(scopedDeferred.value?.status))
const canSave = computed(() => unlocked.value && !busy.value && !uncertain.value && !directoryUncertain.value
  && Boolean(world.value && conversation.value && draft.value.trim()) && draft.value.length <= 4000)

const latestUserSource = computed(() => {
  const latest = messages.value[messages.value.length - 1]
  return latest && latest.role === 'user' && !latest.truncated ? latest.id : ''
})
const canSyntheticReply = computed(() => unlocked.value && !busy.value && !uncertain.value && !directoryUncertain.value
  && conversationKind.value==='private' && !deferredBlocksImmediate.value && Boolean(world.value && conversation.value && latestUserSource.value))
const canGroupReply = computed(() => ready.value && unlocked.value && !busy.value && !uncertain.value && !directoryUncertain.value
  && conversationKind.value==='group' && !deferredBlocksImmediate.value && Boolean(world.value && conversation.value && latestUserSource.value))

const worldEvents=shallowRef(null),viewMode=ref('ordinary'),godConfirm=ref(false),activityDetail=shallowRef(null),activityGroupLink=shallowRef(null)
const eventReviewPage=shallowRef(null),eventReviewDecision=ref(''),eventReviewCorrection=ref(false),eventReviewSummary=ref(''),eventReviewConfirm=ref(false),eventReviewResult=shallowRef(null)
function clearEventReviewEditor(){
  eventReviewPage.value=null;eventReviewDecision.value='';eventReviewCorrection.value=false;eventReviewSummary.value='';eventReviewConfirm.value=false
}
const validEventReview=computed(()=>{
  const page=eventReviewPage.value,summary=eventReviewSummary.value.trim()
  return Boolean(page&&!page.more&&page.reviewedCount===page.revokeCount+page.uncertainCount
    &&(!page.uncertainCount||['keep-independent','mark-needs-review'].includes(eventReviewDecision.value))
    &&(!eventReviewCorrection.value||summary.length>0&&summary.length<=2000&&!/[\u0000\ud800-\udfff]/u.test(summary)))
})
function sameReview(a,b){
  return a.worldId===b.worldId&&a.eventId===b.eventId&&a.ticket===b.ticket&&a.rootRevision===b.rootRevision&&a.revokeCount===b.revokeCount
    &&a.uncertainCount===b.uncertainCount&&JSON.stringify(a.impact)===JSON.stringify(b.impact)
}
async function startEventReview(event,correction=false){
  if(!worldEvents.value||viewMode.value!=='god'||worldEvents.value.worldId!==world.value||busy.value||uncertain.value||directoryUncertain.value
    ||!worldEvents.value.entries.some(row=>row.id===event.id&&row.revision===event.revision&&row.status!=='revoked'))return
  const worldId=world.value
  clearEventReviewEditor();eventReviewResult.value=null;candidateReviewResult.value=null;activityDetail.value=null;activityGroupLink.value=null
  eventReviewCorrection.value=correction
  if(correction&&!event.truncated&&event.summary.length<=2000)eventReviewSummary.value=event.summary
  return perform(async current=>{
    const page=await nativeSession.execute('chat',{type:'previewWorldEventReview',mode:'god',worldId,eventId:event.id})
    if(!current()||world.value!==worldId||viewMode.value!=='god')return
    if(page.rootRevision!==event.revision)throw Error('P7_EVENT_REVIEW_STALE')
    eventReviewPage.value=page
  },true)
}
async function moreEventReview(){
  const prior=eventReviewPage.value
  if(!prior||!prior.more||viewMode.value!=='god'||prior.worldId!==world.value||busy.value||uncertain.value||directoryUncertain.value)return
  eventReviewConfirm.value=false
  return perform(async current=>{
    const page=await nativeSession.execute('chat',{type:'nextWorldEventReview',mode:'god',worldId:prior.worldId,eventId:prior.eventId,ticket:prior.ticket})
    if(!current()||world.value!==prior.worldId||viewMode.value!=='god')return
    if(!sameReview(prior,page)||page.reviewedCount!==prior.reviewedCount+page.entries.length
      ||page.entries.some(row=>prior.entries.some(old=>old.id===row.id)))throw Error('P7_EVENT_REVIEW_STALE')
    eventReviewPage.value=page
  },true)
}
async function cancelEventReview(){
  const page=eventReviewPage.value
  if(!page||busy.value||viewMode.value!=='god'||page.worldId!==world.value)return
  clearEventReviewEditor()
  return perform(async current=>{
    await nativeSession.execute('chat',{type:'cancelWorldEventReview',mode:'god',worldId:page.worldId,eventId:page.eventId,ticket:page.ticket})
    if(!current())return
  },true)
}
async function submitEventReview(){
  const page=eventReviewPage.value
  if(!page||!eventReviewConfirm.value||!validEventReview.value||viewMode.value!=='god'||page.worldId!==world.value
    ||busy.value||uncertain.value||directoryUncertain.value)return
  const correction=eventReviewCorrection.value,decision=eventReviewDecision.value||undefined,summary=correction?eventReviewSummary.value.trim():undefined
  const pending={worldId:page.worldId,eventId:page.eventId,ticket:page.ticket,rootRevision:page.rootRevision,correction,
    revoked:page.revokeCount,needsReview:decision==='mark-needs-review'?page.uncertainCount:0}
  eventReviewPending.value=pending;eventReviewReviewed.value=false;directoryUncertain.value=true
  clearEventReviewEditor();eventReviewResult.value=null;candidateReviewResult.value=null;activityDetail.value=null;activityGroupLink.value=null;worldEvents.value=null
  return perform(async current=>{
    const receipt=await nativeSession.execute('chat',{type:'confirmWorldEventReview',mode:'god',worldId:pending.worldId,eventId:pending.eventId,ticket:pending.ticket,
      ...(decision&&{decision}),...(correction&&{summary})})
    if(!current())return
    if(receipt.rootRevision!==pending.rootRevision+1||receipt.revoked!==pending.revoked||receipt.needsReview!==pending.needsReview)
      throw Error('P7_EVENT_REVIEW_RESULT_UNCONFIRMED')
    const proof=await nativeSession.execute('chat',{type:'inspectWorldEventReviewOutcome',mode:'god',worldId:pending.worldId,eventId:pending.eventId,ticket:pending.ticket,
      rootRevision:pending.rootRevision,correction})
    if(!current())return
    if(proof.status!=='confirmed'||receipt.replacementId!==proof.replacementId)throw Error('P7_EVENT_REVIEW_RESULT_UNCONFIRMED')
    const updated=await nativeSession.execute('chat',{type:'listWorldActivity',worldId:pending.worldId,mode:'god'})
    if(!current())return
    worldEvents.value=updated;eventReviewResult.value={status:'confirmed',correction,revoked:receipt.revoked,needsReview:receipt.needsReview,replacementId:receipt.replacementId}
    directoryUncertain.value=false;eventReviewPending.value=null;eventReviewReviewed.value=false
  },true)
}
async function reviewEventOutcome(){
  const pending=eventReviewPending.value
  if(!pending||pending.worldId!==world.value||busy.value||uncertain.value)return
  eventReviewResult.value=null
  return perform(async current=>{
    const proof=await nativeSession.execute('chat',{type:'inspectWorldEventReviewOutcome',mode:'god',worldId:pending.worldId,eventId:pending.eventId,ticket:pending.ticket,
      rootRevision:pending.rootRevision,correction:pending.correction})
    if(!current()||world.value!==pending.worldId)return
    eventReviewResult.value={status:proof.status,correction:pending.correction,currentStatus:proof.currentStatus,currentRevision:proof.currentRevision,replacementId:proof.replacementId}
    eventReviewReviewed.value=true
  },true)
}
const candidateReviewPage=shallowRef(null),candidateReviewConfirm=ref(false),candidateReviewResult=shallowRef(null)
function clearCandidateReviewEditor(){candidateReviewPage.value=null;candidateReviewConfirm.value=false}
async function startCandidateReview(event){
  if(!worldEvents.value||viewMode.value!=='god'||worldEvents.value.worldId!==world.value||busy.value||uncertain.value||directoryUncertain.value
    ||!worldEvents.value.entries.some(row=>row.id===event.id&&row.revision===event.revision&&row.status==='candidate'))return
  const worldId=world.value
  clearCandidateReviewEditor();candidateReviewResult.value=null;eventReviewResult.value=null;activityDetail.value=null;activityGroupLink.value=null
  return perform(async current=>{
    const page=await nativeSession.execute('chat',{type:'previewCandidateEvent',mode:'god',worldId,eventId:event.id,revision:event.revision})
    if(!current()||world.value!==worldId||viewMode.value!=='god')return
    if(page.projection.revision!==event.revision)throw Error('P7_CANDIDATE_EVENT_STALE')
    candidateReviewPage.value=page
  },false,true)
}
async function cancelCandidateReview(){
  const page=candidateReviewPage.value
  if(!page||busy.value||viewMode.value!=='god'||page.worldId!==world.value)return
  clearCandidateReviewEditor()
  return perform(async current=>{
    await nativeSession.execute('chat',{type:'cancelCandidateEvent',mode:'god',worldId:page.worldId,eventId:page.eventId,ticket:page.ticket})
    if(!current())return
  },false,true)
}
async function submitCandidateReview(){
  const page=candidateReviewPage.value
  if(!page||!candidateReviewConfirm.value||viewMode.value!=='god'||page.worldId!==world.value||busy.value||uncertain.value||directoryUncertain.value)return
  const pending={worldId:page.worldId,eventId:page.eventId,revision:page.projection.revision,effectCount:page.projection.effects.length}
  candidateReviewPending.value=pending;candidateReviewReviewed.value=false;directoryUncertain.value=true
  clearCandidateReviewEditor();candidateReviewResult.value=null;activityDetail.value=null;activityGroupLink.value=null;worldEvents.value=null
  return perform(async current=>{
    const receipt=await nativeSession.execute('chat',{type:'confirmCandidateEvent',mode:'god',worldId:pending.worldId,eventId:pending.eventId,ticket:page.ticket})
    if(!current())return
    if(receipt.revision!==pending.revision+1||receipt.effectCount!==pending.effectCount)throw Error('P7_CANDIDATE_EVENT_UNCONFIRMED')
    const proof=await nativeSession.execute('chat',{type:'inspectCandidateEventOutcome',mode:'god',worldId:pending.worldId,eventId:pending.eventId,revision:pending.revision})
    if(!current())return
    if(proof.status!=='confirmed')throw Error('P7_CANDIDATE_EVENT_UNCONFIRMED')
    const updated=await nativeSession.execute('chat',{type:'listWorldActivity',mode:'god',worldId:pending.worldId})
    if(!current())return
    worldEvents.value=updated;candidateReviewResult.value={status:'confirmed',effectCount:receipt.effectCount}
    directoryUncertain.value=false;candidateReviewPending.value=null;candidateReviewReviewed.value=false
  },false,true)
}
async function reviewCandidateOutcome(){
  const pending=candidateReviewPending.value
  if(!pending||pending.worldId!==world.value||busy.value||uncertain.value)return
  candidateReviewResult.value=null
  return perform(async current=>{
    const proof=await nativeSession.execute('chat',{type:'inspectCandidateEventOutcome',mode:'god',worldId:pending.worldId,eventId:pending.eventId,revision:pending.revision})
    if(!current()||world.value!==pending.worldId)return
    candidateReviewResult.value={status:proof.status,currentStatus:proof.currentStatus,currentRevision:proof.currentRevision}
    candidateReviewReviewed.value=true
  },false,true)
}
function clearWorldActivity(){
  clearEventReviewEditor();eventReviewResult.value=null;eventReviewReviewed.value=false
  clearCandidateReviewEditor();candidateReviewResult.value=null;candidateReviewReviewed.value=false
  worldEvents.value=null;viewMode.value='ordinary';godConfirm.value=false;activityDetail.value=null;activityGroupLink.value=null
}
async function openWorldActivity(mode='ordinary',more=false){
  if(!world.value||!ready.value||busy.value||uncertain.value||directoryUncertain.value)return
  if(mode==='god'&&viewMode.value!=='god'&&!godConfirm.value)return
  const worldId=world.value, previous=more?worldEvents.value:null
  if(more&&(!previous||previous.mode!==mode||previous.worldId!==worldId||previous.before===undefined))return
  godConfirm.value=false;activityDetail.value=null;activityGroupLink.value=null
  if(!more)worldEvents.value=null
  viewMode.value=mode
  return perform(async current=>{
    const page=await nativeSession.execute('chat',{type:'listWorldActivity',worldId,mode,...(more&&{before:previous.before})})
    if(!current()||world.value!==worldId||viewMode.value!==mode)return
    if(previous&&page.entries.some(row=>previous.entries.some(old=>old.id===row.id)))throw Error('P7_ACTIVITY_PAGE_DUPLICATE')
    worldEvents.value={...page,entries:previous?[...previous.entries,...page.entries]:page.entries}
  })
}
async function inspectActivityEvent(event,group=false){
  if(!worldEvents.value||viewMode.value!=='god'||busy.value||uncertain.value||directoryUncertain.value
    ||worldEvents.value.worldId!==world.value||worldEvents.value.mode!=='god'
    ||!worldEvents.value.entries.some(row=>row.id===event.id&&(group?row.groupScene:row.privateScene)))return
  const worldId=world.value
  activityDetail.value=null;activityGroupLink.value=null
  return perform(async current=>{
    const result=await nativeSession.execute('chat',{type:group?'inspectGroupActivityLink':'inspectPrivateActivityScene',worldId,mode:'god',eventId:event.id})
    if(!current()||world.value!==worldId||viewMode.value!=='god')return
    if(group)activityGroupLink.value=result;else activityDetail.value=result
  })
}
function enterActivityGroup(){
  const link=activityGroupLink.value
  if(!link||viewMode.value!=='god'||link.worldId!==world.value||busy.value||uncertain.value||directoryUncertain.value)return
  chooseConversation(link.conversationId)
}
function clearData() {
  clearWorldActivity()
  clearActivityEditor()
  clearDeferred()
  dueEnabled.value=false;contactEnabled.value=false;socialEnabled.value=false;postReplyOrganizerEnabled.value=false;clearDueTimer();nativeDueConsumer.reset();nativeContactConsumer.reset();nativeSocialConsumer.reset();clearMemoryReviewEditor()
  providerAbort?.abort()
  providerAbort = undefined
  epoch++
  unlocked.value = false
  ready.value = false
  freshLimited.value = false
  freshEnrollmentAvailable.value=false;freshEnrollmentSealed.value=false
  legacyMigrationAvailable.value=false;legacyCandidatePresent.value=false;legacyPublished.value=false
  freshRestoredLimited.value = false
  portableImportReady.value = false
  recoveryState.value = ''
  rotationState.value = ''
  rotationReady.value = false
  vaultStatus.value = ''
  vaultReady.value = false
  busy.value = false
  worlds.value = []
  presetAvailable.value=false;presetConfirm.value=false
  conversations.value = []
  messages.value = []
  world.value = ''
  conversation.value = ''
  conversationKind.value = ''
  worldCursor.value = null
  conversationCursor.value = null
  draft.value = ''
  clearTitleEdit()
  clearMessageEdit()
  clearGroupLimits()
  clearCardPicker()
  clearGroupPicker()
  acceptLifeProjection(null)
  usageRecorded.value=null
  lifeModule.value='mood'
  reviewed.value = false
}

function revokeNative() {
  nativeSession.suspend()
  clearData()
  // Sequence native revoke acknowledgements before another explicit adopt,
  // while an older renderer operation is independently fenced by epoch.
  revocation = revocation.catch(() => {}).then(() => bridge.revoke({}))
  void revocation.catch(() => {})
}

async function probe() {
  if (!foreground.value || disposed || busy.value || portableBusy.value) return
  const ticket = ++epoch
  const current = () => !disposed && foreground.value && ticket === epoch
  busy.value = true
  try {
    await revocation
    const reply = await bridge.probe({})
    if (!current()) return
    const state = reply && Object.keys(reply).length === 1 ? reply.state : 'BLOCKED'
    freshEnrollmentAvailable.value=state==='REHEARSAL_FRESH_ENROLLMENT_AVAILABLE'
    freshEnrollmentSealed.value=['REHEARSAL_FRESH_SEALED','REHEARSAL_FRESH_WRITER_PREPARED'].includes(state)
    legacyMigrationAvailable.value=state==='REHEARSAL_LEGACY_MIGRATION_AVAILABLE'
    legacyCandidatePresent.value=state==='REHEARSAL_LEGACY_CANDIDATE_PRESENT'
    legacyPublished.value=state==='REHEARSAL_LEGACY_PUBLISHED'
    freshLimited.value = state === 'REHEARSAL_FRESH_READY'
    vaultReady.value = ['REHEARSAL_FRESH_READY', 'REHEARSAL_FRESH_ROTATED_READY', 'REHEARSAL_REPEAT_RESTORED_READY'].includes(state)
    freshRestoredLimited.value = ['REHEARSAL_FRESH_RESTORED_READY', 'REHEARSAL_FRESH_ROTATED_READY', 'REHEARSAL_REPEAT_RESTORED_READY'].includes(state)
    ready.value = state === 'REHEARSAL_READY' || freshLimited.value || freshRestoredLimited.value
    recoveryState.value = ['REHEARSAL_RESTORE_PREPARED', 'REHEARSAL_RESTORE_DECIDED'].includes(state) ? state : ''
    rotationReady.value = ['REHEARSAL_FRESH_READY', 'REHEARSAL_FRESH_RESTORED_READY'].includes(state)
    rotationState.value = ['REHEARSAL_ROTATION_STAGED', 'REHEARSAL_ROTATION_PREPARED', 'REHEARSAL_ROTATION_DECIDED'].includes(state) ? state : ''
    status.value = freshEnrollmentAvailable.value ? '全新本地库：请在 Android 原生窗口创建并确认主密码。'
      : legacyMigrationAvailable.value ? '检测到旧加密库，请原生认证并封存迁移候选；原库不会删除。'
      : legacyCandidatePresent.value ? '存在未决旧库迁移候选，需独立原生认证完整核验后才能切换。'
      : legacyPublished.value ? '旧库迁移已发布验收 HEAD，普通写入仍关闭，原库保留。'
      : state==='REHEARSAL_FRESH_WRITER_PREPARED' ? '空库 writer 已准备，需重新原生认证完成验收启用。'
      : freshEnrollmentSealed.value ? '首次建库已安全封存，普通写入仍关闭，待独立冷启动认证核验。'
      : state === 'REHEARSAL_REPEAT_RESTORED_READY' ? '再次恢复后的原生会话：请使用当前有效密码解锁。'
      : state === 'REHEARSAL_FRESH_ROTATED_READY' ? '改密后的原生会话：请使用当前有效密码解锁。'
      : freshRestoredLimited.value ? '恢复后的原生会话：请通过 Android 原生窗口解锁，目前验收读取、保存、回复和备份。'
      : freshLimited.value ? '首次建库会话：请通过 Android 原生窗口解锁，目前验收读取、保存、原生回复与离线完整上下文。'
      : ready.value ? '请通过 Android 原生窗口解锁本地会话。'
      : rotationState.value === 'REHEARSAL_ROTATION_STAGED' ? '新密码候选已封存，尚未改变当前密码。'
      : rotationState.value === 'REHEARSAL_ROTATION_PREPARED' ? '改密准备完成，请原生确认生效或回退。'
      : rotationState.value === 'REHEARSAL_ROTATION_DECIDED' ? '改密方向已保存，请验证选定密码并完成。'
      : recoveryState.value === 'REHEARSAL_RESTORE_PREPARED' ? '已发现待处理的恢复，必须通过原生确认。'
        : recoveryState.value === 'REHEARSAL_RESTORE_DECIDED' ? '恢复决策已保存，请验证并完成恢复。'
          : '本地数据库暂不可用，不会使用旧存储。' 
    if (ready.value && !freshRestoredLimited.value && portableAvailable) {
      try {
        const portable = await portableSettings.probe({})
        if (current()) portableImportReady.value = portable && Object.keys(portable).length === 1
          && portable.state === 'IMPORT_AVAILABLE'
      } catch { if (current()) portableImportReady.value = false }
    }
  } catch {
    if (current()) status.value = '本地数据库状态未确认，请重试。'
  } finally { if (current()) busy.value = false }
}

async function enrollFresh(){
  if(!freshEnrollmentAvailable.value||!foreground.value||disposed||busy.value||portableBusy.value)return
  const ticket=++epoch,current=()=>!disposed&&foreground.value&&ticket===epoch
  busy.value=true;freshEnrollmentAvailable.value=false
  let cancelled=false
  try{
    await revocation
    if(!current())return
    const reply=await bridge.enrollFresh({})
    if(!current())return
    cancelled=reply&&Object.keys(reply).length===1&&reply.state==='CANCELLED'
  }catch{/* Result may be ambiguous. Read-only probe; never auto-resubmit. */}
  finally{if(current())busy.value=false}
  if(!current())return
  await probe()
  if(cancelled&&freshEnrollmentAvailable.value&&foreground.value)status.value='未创建本地库：已取消或两次密码不一致。'
}

async function activateFresh(){
  if(!freshEnrollmentSealed.value||!foreground.value||disposed||busy.value||portableBusy.value)return
  const ticket=++epoch,current=()=>!disposed&&foreground.value&&ticket===epoch
  busy.value=true;freshEnrollmentSealed.value=false
  try{
    await revocation
    if(!current())return
    await bridge.activateFresh({})
  }catch{/* Never retry an ambiguous native state transition. */}
  finally{if(current())busy.value=false}
  if(current()){
    await probe()
    if(freshEnrollmentSealed.value&&foreground.value&&!disposed&&!busy.value)
      status.value='空库尚未启用，已保留当前状态；请重新原生认证核对。'
  }
}

async function runLegacyMigration(publish=false,activate=false){
  if(!(activate?legacyPublished.value:publish?legacyCandidatePresent.value:legacyMigrationAvailable.value)||!foreground.value||disposed||busy.value||portableBusy.value)return
  const ticket=++epoch,current=()=>!disposed&&foreground.value&&ticket===epoch
  busy.value=true;legacyMigrationAvailable.value=false;legacyCandidatePresent.value=false;legacyPublished.value=false
  try{
    await revocation
    if(!current())return
    if(activate)await bridge.activateLegacyMigration({})
    else if(publish)await bridge.publishLegacyMigration({})
    else await bridge.stageLegacyMigration({})
  }catch{/* The native stage may be ambiguous; only read-only probe. */}
  finally{if(current())busy.value=false}
  if(current())await probe()
}




function setForeground(active) {
  if (disposed || foreground.value === active) return
  foreground.value = active
  if (active) {
    nativeSession.resume()
    void probe()
  } else {
    revokeNative()
    status.value = '会话已锁定，请重新解锁。'
  }
}

// A genuine Activity pause/resume invalidates displayed data even if the
// Capacitor App transition was coalesced. It never grants native authority.
function nativeLifecycleBoundary(event) {
  if (disposed || (event.detail !== true && event.detail !== false)) return
  foreground.value = event.detail
  revokeNative()
  status.value = '会话已锁定，请重新解锁。'
  if (foreground.value) {
    nativeSession.resume()
    void probe()
  }
}

function retryProbe() {
  if (!foreground.value || busy.value || disposed) return
  revokeNative()
  nativeSession.resume()
  void probe()
}

function lock() {
  revokeNative()
  status.value = '会话已锁定。'
  if (foreground.value) {
    nativeSession.resume()
    void probe()
  }
}

// Dedicated native Settings ceremony owns the picker pause. Chat admission is
// revoked first; the renderer only observes the final VERIFIED status.
async function exportBackup() {
  if (!portableAvailable || portableBusy.value || !ready.value || unlocked.value || busy.value || disposed || !foreground.value) return
  portableBusy.value = true
  portableStatus.value = '正在进行原生备份，请按系统窗口操作。'
  revokeNative()
  try {
    await revocation
    const result = await portableSettings.createBackup({})
    if (!disposed) portableStatus.value = result && Object.keys(result).length === 1 && result.state === 'VERIFIED'
      ? '备份已导出，读回验证成功。' : '备份结果未确认，请勿重复覆盖。'
  } catch {
    if (!disposed) portableStatus.value = '备份未确认成功，请检查所选文件。'
  } finally {
    portableBusy.value = false
    if (!disposed && foreground.value) {
      nativeSession.resume()
      void probe()
    }
  }
}

async function importNativeCard() {
  if (!portableAvailable || !ready.value || unlocked.value || busy.value || portableBusy.value || disposed || !foreground.value) return
  portableBusy.value=true
  cardImportBusy.value=true
  cardImportStatus.value='请在原生窗口验证密码并选择角色卡。'
  revokeNative()
  try {
    await revocation
    // A view can be disposed or lose foreground while the previous native
    // chat lease is draining. Do not start a picker for an abandoned click.
    if(disposed||!foreground.value||!cardImportBusy.value)return
    const reply=await portableSettings.importCard({})
    if(!disposed)cardImportStatus.value=reply&&Object.keys(reply).length===1&&reply.state==='IMPORTED'
      ? '角色卡已导入，请重新解锁后查看全局角色库。' : '导入结果未确认，请核对角色库。'
  }catch{
    if(!disposed)cardImportStatus.value='未确认导入成功，请核对角色库；不会自动重试。'
  }finally{
    cardImportBusy.value=false
    portableBusy.value=false
    if(!disposed&&foreground.value){nativeSession.resume();void probe()}
  }
}

async function importBackup() {
  if (!portableImportReady.value || portableBusy.value || !ready.value || unlocked.value || busy.value || disposed || !foreground.value) return
  portableBusy.value = true
  portableStatus.value = '请选择备份并按原生窗口验证密码。'
  revokeNative()
  try {
    await revocation
    const result = await portableSettings.prepareRestore({})
    if (!disposed) portableStatus.value = result && Object.keys(result).length === 1 && result.state === 'PREPARED'
      ? '备份已验证并准备恢复；尚未切换当前库。' : '未确认恢复准备成功，请检查实际状态。'
  } catch {
    if (!disposed) portableStatus.value = '未确认恢复准备成功；不会自动重试或切库。'
  } finally {
    portableBusy.value = false
    if (!disposed && foreground.value) {
      nativeSession.resume()
      void probe()
    }
  }
}

async function resolveRestore() {
  if (!recoveryState.value || !foreground.value || disposed || busy.value || portableBusy.value || unlocked.value) return
  const ticket = ++epoch
  busy.value = true
  try {
    await revocation
    await bridge.restoreRecovery({})
  } catch {
    // A decision may already be durable; do not offer an old direction or retry.
  } finally {
    if (!disposed && foreground.value && ticket === epoch) {
      busy.value = false
      await probe()
    }
  }
}

async function rotatePassword() {
  if ((!rotationReady.value && !rotationState.value) || unlocked.value || busy.value || portableBusy.value || disposed || !foreground.value) return
  const ticket = ++epoch
  busy.value = true
  try {
    await revocation
    await bridge.rotationCeremony({})
  } catch {
    // Do not repeat a phase or infer success from a dropped dialog response.
  } finally {
    if (!disposed && foreground.value && ticket === epoch) {
      busy.value = false
      await probe()
    }
  }
}

async function editVault(manage = false) {
  if (!vaultReady.value || !ready.value || unlocked.value || busy.value || portableBusy.value || disposed || !foreground.value) return
  const ticket = ++epoch
  busy.value = true
  vaultStatus.value = ''
  try {
    await revocation
    const reply = await (manage ? bridge.vaultManage({}) : bridge.vaultEditor({}))
    if (!disposed && foreground.value && ticket === epoch && reply?.state === 'SAVED') vaultStatus.value = manage ? '原生密码记录修改已保存。' : '原生密码记录已保存。'
  } catch {
    if (!disposed && foreground.value && ticket === epoch) vaultStatus.value = '未确认保存，请先核对当前状态。'
  } finally {
    if (!disposed && foreground.value && ticket === epoch) {
      busy.value = false
      await probe()
    }
  }
}

async function unlock() {
  if (!ready.value || busy.value || portableBusy.value || !foreground.value || disposed) return
  const ticket = ++epoch
  const current = () => !disposed && foreground.value && ticket === epoch
  busy.value = true
  try {
    const admitted = await nativeSession.adopt('chat')
    if (!current()) return
    if (!admitted) { status.value = '未能解锁，请确认密码后重试。'; return }
    const page = await nativeSession.execute('chat', { type: 'listWorlds' })
    if (!current()) return
    worlds.value = page.entries
    worldCursor.value = page.cursor ?? null
    presetAvailable.value=false;presetConfirm.value=false
    // A visible empty world list is not proof that there are no archived
    // worlds, cards, bindings, or pending migration rows.
    if(freshLimited.value && !page.entries.length && !page.cursor){
      const eligibility=await nativeSession.execute('chat',{type:'inspectDefaultPreset'})
      if(!current())return
      presetAvailable.value=eligibility.available
    }
    unlocked.value = true
    status.value = '已解锁本地 SQLite 会话。'
  } catch {
    if (current()) { lock(); status.value = '解锁后读取失败，请重新认证。' }
  } finally { if (current()) busy.value = false }
}

async function perform(work,keepEventReview=false,keepCandidateReview=false,keepMemoryReview=false) {
  if (!unlocked.value || busy.value || !foreground.value || disposed) return
  if(!keepEventReview)clearEventReviewEditor()
  if(!keepCandidateReview)clearCandidateReviewEditor()
  if(!keepMemoryReview)clearMemoryReviewEditor()
  const ticket = ++epoch
  const current = () => !disposed && foreground.value && ticket === epoch
  busy.value = true
  try { await work(current) }
  catch {
    if (current()) { lock(); status.value = '会话已失效，请重新认证，不会转用旧存储。' }
  } finally { if (current()) {busy.value = false;armDeferredTimer();armDueTimer()} }
}

async function inspectUsageTotals(){
  usageRecorded.value=null
  return perform(async current=>{
    const proof=await nativeSession.execute('chat',{type:'inspectUsageTotals'})
    if(current())usageRecorded.value=proof
  })
}

async function inspectLifeBinding(){
  acceptLifeProjection(null)
  const moduleId=lifeModule.value
  return perform(async current=>{
    const proof=await nativeSession.execute('chat',{type:'inspectLifeBinding',moduleId})
    if(current()&&lifeModule.value===moduleId)acceptLifeProjection(proof)
  })
}
// Role edits are explicit, one-shot, signed native transactions. They use
// the exact revision of the last verified binding, not a cached actor ID.
function startLifeRolePicker(){
  if(!ready.value||!unlocked.value||busy.value||!lifeBinding.value)return
  clearLifeRolePicker();lifeRolePicker.value=true
}
async function chooseLifeRoleWorld(worldId){
  if(!lifeRolePicker.value||!worlds.value.some(row=>row.id===worldId)||busy.value)return
  lifeRoleWorld.value=worldId;lifeRoleActors.value=[];lifeRoleCursor.value=null
  await perform(async current=>{
    const page=await nativeSession.execute('chat',{type:'listActors',worldId})
    if(current()&&lifeRolePicker.value&&lifeRoleWorld.value===worldId){
      lifeRoleActors.value=page.entries;lifeRoleCursor.value=page.cursor??null
    }
  })
}
async function moreLifeRoleActors(){
  const worldId=lifeRoleWorld.value,cursor=lifeRoleCursor.value
  if(!lifeRolePicker.value||!worldId||!cursor||busy.value)return
  await perform(async current=>{
    const page=await nativeSession.execute('chat',{type:'listActors',worldId,cursor})
    if(current()&&lifeRolePicker.value&&lifeRoleWorld.value===worldId){
      lifeRoleActors.value=[...lifeRoleActors.value,...page.entries.filter(row=>!lifeRoleActors.value.some(old=>old.id===row.id))];lifeRoleCursor.value=page.cursor??null
    }
  })
}
async function setLifeBinding(selection,instanceId){
  const proof=lifeBinding.value,moduleId=lifeModule.value
  if(!ready.value||!unlocked.value||busy.value||!proof||proof.moduleId!==moduleId)return
  const worldId=lifeRoleWorld.value
  if(selection==='actor'&&(!lifeRolePicker.value||!worldId||!lifeRoleActors.value.some(row=>row.id===instanceId)))return
  if(!['actor','none','inherit'].includes(selection))return
  await perform(async current=>{
    const receipt=await nativeSession.execute('chat',{type:'setLifeBinding',moduleId,bindingRevision:proof.bindingRevision,selection,
      ...(selection==='actor'?{worldId,instanceId}:{})})
    if(current()&&lifeModule.value===moduleId)acceptLifeProjection(receipt.projection)
  })
}
async function saveLifeGrant(){
  const proof=lifeBinding.value,moduleId=lifeModule.value,draft=lifeGrantDraft.value
  if(!ready.value||!unlocked.value||busy.value||!proof?.role||proof.moduleId!==moduleId||!draft)return
  await perform(async current=>{
    const receipt=await nativeSession.execute('chat',{type:'setLifeGrant',moduleId,bindingRevision:proof.bindingRevision,grantRevision:proof.grantRevision,
      read:draft.read,remember:draft.remember,share:draft.share})
    if(receipt.projection.role?.worldId!==proof.role.worldId||receipt.projection.role?.instanceId!==proof.role.instanceId)
      throw Error('P7_ROLE_CONTROL_ACTOR_CHANGED')
    if(current()&&lifeModule.value===moduleId)acceptLifeProjection(receipt.projection)
  })
}

function startPreset(){
  if(!freshLimited.value||!presetAvailable.value||!unlocked.value||busy.value||uncertain.value||directoryUncertain.value
    ||worlds.value.length||worldCursor.value)return
  clearTitleEdit();clearCardPicker();clearGroupPicker()
  presetConfirm.value=true
}
async function confirmPreset(){
  if(!presetConfirm.value||!freshLimited.value||!presetAvailable.value||!unlocked.value||busy.value||uncertain.value
    ||directoryUncertain.value||worlds.value.length||worldCursor.value)return
  return perform(async current=>{
    presetConfirm.value=false;presetAvailable.value=false;directoryUncertain.value=true
    // No source graph, time, requested owner or SQL crosses the bridge.
    const receipt=await nativeSession.execute('chat',{type:'initializeDefaultPreset'})
    if(!current())return
    const page=await nativeSession.execute('chat',{type:'listWorlds'})
    if(!current())return
    if(page.cursor||page.entries.length!==1||page.entries[0].id!==receipt.worldId)throw Error('P7_PRESET_DIRECTORY_MISMATCH')
    const entries=await nativeSession.execute('chat',{type:'listConversations',worldId:receipt.worldId})
    if(!current())return
    if(entries.cursor||entries.entries.length!==6)throw Error('P7_PRESET_DIRECTORY_MISMATCH')
    worlds.value=page.entries;worldCursor.value=null;world.value=receipt.worldId
    conversations.value=entries.entries;conversationCursor.value=null
    clearDeferred();conversation.value='';conversationKind.value='';messages.value=[];draft.value=''
    directoryUncertain.value=false;status.value='五人预设已初始化并完成原生读回。'
  })
}

function startCreateWorld(){
  presetConfirm.value=false;clearCardPicker();clearGroupPicker()
  if(!unlocked.value||busy.value||uncertain.value||directoryUncertain.value)return
  titleEdit.value={create:true,original:''}
  titleDraft.value=''
}

async function createWorld(title){
  return perform(async current=>{
    directoryUncertain.value=true
    const receipt=await nativeSession.execute('chat',{type:'createWorld',title})
    if(!current())return
    const page=await nativeSession.execute('chat',{type:'listConversations',worldId:receipt.worldId})
    if(!current())return
    if(page.entries.length!==0||page.cursor)throw Error('P7_NEW_WORLD_NOT_EMPTY')
    // Keep the authenticated receipt visible even if its UUID lies beyond the
    // current directory page. The unmodified native cursor remains authoritative.
    if(worlds.value.some(row=>row.id===receipt.worldId))throw Error('P7_NEW_WORLD_ID_REUSED')
    worlds.value=[...worlds.value,{id:receipt.worldId,title:receipt.title}]
    presetAvailable.value=false;presetConfirm.value=false
    world.value=receipt.worldId
    clearDeferred();conversation.value='';conversationKind.value='';conversations.value=[];conversationCursor.value=null
    messages.value=[];draft.value='';reviewed.value=false
    directoryUncertain.value=false;clearTitleEdit()
    status.value='空白世界已创建。'
  })
}

function inspectTitle(worldOnly) {
  clearCardPicker();clearGroupPicker()
  if(!world.value || (!worldOnly&&!conversation.value) || uncertain.value || directoryUncertain.value)return
  const worldId=world.value,conversationId=worldOnly?null:conversation.value
  return perform(async current=>{
    const entry=await nativeSession.execute('chat',worldOnly?{type:'inspectWorldTitle',worldId}:
      {type:'inspectConversationTitle',worldId,conversationId})
    if(!current())return
    titleEdit.value={worldOnly,worldId,conversationId,revision:entry.revision,original:entry.title}
    titleDraft.value=entry.title
  })
}

function saveTitle() {
  const edit=titleEdit.value,title=titleDraft.value
  if(!edit||!title.trim()||title!==title.trim()||title.length>200||title===edit.original
    ||uncertain.value||directoryUncertain.value)return
  if(edit.create)return createWorld(title)
  if(edit.worldId!==world.value
    ||(!edit.worldOnly&&edit.conversationId!==conversation.value))return
  return perform(async current=>{
    // A dispatched rename is never replayed after an ambiguous result. Lock clears
    // the draft; the next explicit unlock re-reads the directory from native storage.
    directoryUncertain.value=true
    const input={worldId:edit.worldId,expectedRevision:edit.revision,title}
    const receipt=await nativeSession.execute('chat',edit.worldOnly?{type:'renameWorld',...input}:
      {type:'renameConversation',...input,conversationId:edit.conversationId})
    if(!current())return
    if(edit.worldOnly)worlds.value=worlds.value.map(row=>row.id===edit.worldId?{...row,title:receipt.title}:row)
    else conversations.value=conversations.value.map(row=>row.id===edit.conversationId?{...row,title:receipt.title}:row)
    directoryUncertain.value=false
    clearTitleEdit()
    status.value='名称已更新。'
  })
}

function openCardPicker(){
  if(!world.value||uncertain.value||directoryUncertain.value)return
  return perform(async current=>{
    clearTitleEdit();clearCardPicker();clearGroupPicker()
    const page=await nativeSession.execute('chat',{type:'listCards'})
    if(!current())return
    cards.value=page.entries;cardCursor.value=page.cursor??null;cardPicker.value=true
  })
}

function moreCards(){
  if(!cardPicker.value||cardCursor.value===null)return
  const cursor=cardCursor.value
  return perform(async current=>{
    const page=await nativeSession.execute('chat',{type:'listCards',cursor})
    if(!current())return
    cards.value=[...cards.value,...page.entries.filter(row=>!cards.value.some(old=>old.id===row.id))]
    cardCursor.value=page.cursor??null
  })
}

function selectCard(row){
  if(cardPicker.value&&!busy.value&&world.value)selectedCard.value={...row,worldId:world.value}
}

function attachSelectedCard(){
  const item=selectedCard.value
  if(!item||!cardPicker.value||item.worldId!==world.value||uncertain.value||directoryUncertain.value)return
  return perform(async current=>{
    directoryUncertain.value=true
    const receipt=await nativeSession.execute('chat',{type:'attachCard',worldId:item.worldId,cardId:item.id,versionId:item.versionId})
    if(!current())return
    if(receipt.title!==item.title||conversations.value.some(row=>row.id===receipt.conversationId))throw Error('P7_ATTACH_RECEIPT_REFUSED')
    const page=await nativeSession.execute('chat',{type:'readConversation',worldId:item.worldId,conversationId:receipt.conversationId})
    if(!current())return
    if(page.messages.length!==0||page.hasMore)throw Error('P7_NEW_PRIVATE_CHAT_NOT_EMPTY')
    conversations.value=[...conversations.value,{id:receipt.conversationId,title:receipt.title}]
    clearDeferred();conversation.value=receipt.conversationId;conversationKind.value='private';messages.value=[];draft.value='';reviewed.value=false
    directoryUncertain.value=false;clearCardPicker()
    status.value='角色已加入当前世界，独立私聊已创建。'
  })
}

function openGroupPicker(){
  if(!world.value||uncertain.value||directoryUncertain.value)return
  return perform(async current=>{
    clearTitleEdit();clearCardPicker();clearGroupPicker()
    const worldId=world.value
    const page=await nativeSession.execute('chat',{type:'listActors',worldId})
    if(!current())return
    groupWorld=worldId;actors.value=page.entries;actorCursor.value=page.cursor??null;groupPicker.value=true
  })
}
function moreActors(){
  if(!groupPicker.value||actorCursor.value===null||groupWorld!==world.value)return
  const cursor=actorCursor.value,worldId=groupWorld
  return perform(async current=>{
    const page=await nativeSession.execute('chat',{type:'listActors',worldId,cursor})
    if(!current())return
    actors.value=[...actors.value,...page.entries.filter(row=>!actors.value.some(old=>old.id===row.id))]
    actorCursor.value=page.cursor??null
  })
}
function toggleActor(id){
  if(!groupPicker.value||busy.value||groupWorld!==world.value||!actors.value.some(x=>x.id===id))return
  if(groupActors.value.includes(id))groupActors.value=groupActors.value.filter(x=>x!==id)
  else if(groupActors.value.length<50)groupActors.value=[...groupActors.value,id]
}
function createSelectedGroup(){
  const worldId=groupWorld,title=groupTitle.value,actorIds=[...groupActors.value]
  if(!groupPicker.value||worldId!==world.value||uncertain.value||directoryUncertain.value||!title.trim()
    ||title!==title.trim()||title.length>200||actorIds.length<2||actorIds.length>50)return
  return perform(async current=>{
    directoryUncertain.value=true
    const receipt=await nativeSession.execute('chat',{type:'createGroup',worldId,title,actorIds})
    if(!current())return
    if(conversations.value.some(row=>row.id===receipt.conversationId))throw Error('P7_GROUP_ID_REUSED')
    const page=await nativeSession.execute('chat',{type:'readConversation',worldId,conversationId:receipt.conversationId})
    if(!current())return
    if(page.messages.length!==0||page.hasMore)throw Error('P7_NEW_GROUP_NOT_EMPTY')
    const kind=await nativeSession.execute('chat',{type:'inspectConversationKind',worldId,conversationId:receipt.conversationId})
    if(!current())return
    if(kind.kind!=='group')throw Error('P7_GROUP_KIND_MISMATCH')
    conversations.value=[...conversations.value,{id:receipt.conversationId,title:receipt.title}]
    clearDeferred();conversation.value=receipt.conversationId;conversationKind.value='group';messages.value=[];draft.value='';reviewed.value=false
    directoryUncertain.value=false;clearGroupPicker()
    status.value='群聊已创建，可以保存消息。'
  })
}

function moreWorlds() {
  if (worldCursor.value === null) return
  const cursor = worldCursor.value
  return perform(async current => {
    const page = await nativeSession.execute('chat', { type: 'listWorlds', cursor })
    if (!current()) return
    worlds.value = [...worlds.value, ...page.entries.filter(row=>!worlds.value.some(old=>old.id===row.id))]
    worldCursor.value = page.cursor ?? null
  })
}

function chooseWorld(id) {
  return perform(async current => {
    clearWorldActivity()
    clearActivityEditor()
    clearTitleEdit()
    clearMessageEdit()
    clearGroupLimits()
    clearCardPicker()
    clearGroupPicker()
    clearDeferred()
    world.value = id
    conversation.value = ''
    conversationKind.value = ''
    reviewed.value = false
    messages.value = []
    conversations.value = []
    draft.value = ''
    const page = await nativeSession.execute('chat', { type: 'listConversations', worldId: id })
    if (!current()) return
    conversations.value = page.entries
    conversationCursor.value = page.cursor ?? null
  })
}

function moreConversations() {
  if (conversationCursor.value === null || !world.value) return
  const cursor = conversationCursor.value
  const id = world.value
  return perform(async current => {
    const page = await nativeSession.execute('chat', { type: 'listConversations', worldId: id, cursor })
    if (!current()) return
    conversations.value = [...conversations.value, ...page.entries.filter(row=>!conversations.value.some(old=>old.id===row.id))]
    conversationCursor.value = page.cursor ?? null
  })
}

function chooseConversation(id) {
  clearWorldActivity()
  clearActivityEditor()
  clearTitleEdit()
  clearMessageEdit()
  clearGroupLimits()
  clearCardPicker()
  clearGroupPicker()
  const worldId = world.value
  return perform(async current => {
    clearDeferred()
    conversation.value = id
    conversationKind.value = ''
    reviewed.value = false
    messages.value = []
    draft.value = ''
    const page = await nativeSession.execute('chat', { type: 'readConversation', worldId, conversationId: id })
    if (!current()) return
    const capability=await nativeSession.execute('chat',{type:'inspectConversationKind',worldId,conversationId:id})
    if(!current())return
    conversationKind.value=capability.kind
    messages.value = [...page.messages].reverse()
    if(['private','group'].includes(capability.kind))await refreshDeferred(current,worldId,id)
    if(!current())return
    if (uncertain.value && uncertainScope?.worldId === worldId && uncertainScope?.conversationId === id) {
      if (uncertainMessageId && messages.value.some(row => row.id === uncertainMessageId)) {
        uncertain.value = false
        uncertainScope = null
        uncertainMessageId = null
        reviewed.value = false
        status.value = '已核实上一条消息保存成功。'
      } else {
        reviewed.value = true
      }
    }
  })
}

function inspectGroupLimits(){
  if(!ready.value||conversationKind.value!=='group'||!world.value||!conversation.value||uncertain.value)return
  clearTitleEdit();clearMessageEdit();clearGroupLimits()
  const worldId=world.value,conversationId=conversation.value
  return perform(async current=>{
    const entry=await nativeSession.execute('chat',{type:'inspectGroupLimits',worldId,conversationId})
    if(!current())return
    groupLimits.value=entry;groupLimitSpeakers.value=entry.maxSpeakers;groupLimitMessages.value=entry.maxMessages
    const pending=groupPolicyUncertainScope.value
    if(pending&&pending.worldId===worldId&&pending.conversationId===conversationId){
      groupPolicyReviewed.value=true
      if(entry.revision===pending.expectedRevision+1&&entry.maxSpeakers===pending.maxSpeakers&&entry.maxMessages===pending.maxMessages){
        directoryUncertain.value=false;groupPolicyUncertainScope.value=null;groupPolicyReviewed.value=false
        status.value='已核实上次发言限额保存成功。'
      }else status.value='已读取当前发言限额，请核对后确认，不会重试上次保存。'
    }
  })
}
function saveGroupLimits(){
  const entry=groupLimits.value,maxSpeakers=groupLimitSpeakers.value,maxMessages=groupLimitMessages.value
  if(!ready.value||!entry||conversationKind.value!=='group'||uncertain.value||directoryUncertain.value||!validGroupLimitDraft.value
    ||entry.worldId!==world.value||entry.conversationId!==conversation.value||(entry.maxSpeakers===maxSpeakers&&entry.maxMessages===maxMessages))return
  return perform(async current=>{
    directoryUncertain.value=true
    const {worldId,conversationId,revision}=entry
    groupPolicyUncertainScope.value={worldId,conversationId,expectedRevision:revision,maxSpeakers,maxMessages};groupPolicyReviewed.value=false
    const result=await nativeSession.execute('chat',{type:'setGroupLimits',worldId,conversationId,expectedRevision:revision,maxSpeakers,maxMessages})
    if(!current())return
    const checked=await nativeSession.execute('chat',{type:'inspectGroupLimits',worldId,conversationId})
    if(!current())return
    if(checked.revision!==result.revision||checked.maxSpeakers!==maxSpeakers||checked.maxMessages!==maxMessages)throw Error('P7_GROUP_LIMITS_READBACK_REQUIRED')
    groupLimits.value=checked
    directoryUncertain.value=false;groupPolicyUncertainScope.value=null;groupPolicyReviewed.value=false;status.value='群聊发言限额已保存并读回。'
  })
}

function inspectMessage(row){
  if(!ready.value||!world.value||!conversation.value||uncertain.value||directoryUncertain.value
    ||row.role!=='user'||row.truncated||!row.text||row.text.length>4000)return
  clearTitleEdit();clearCardPicker();clearGroupPicker();clearMessageEdit();clearGroupLimits()
  const worldId=world.value,conversationId=conversation.value,messageId=row.id
  return perform(async current=>{
    const entry=await nativeSession.execute('chat',{type:'inspectMessageRevision',worldId,conversationId,messageId})
    if(!current())return
    if(entry.deleted){status.value='这条记录已删除。';return}
    if(entry.content!==row.text)throw Error('P7_MESSAGE_RELOAD_REQUIRED')
    messageEdit.value=entry;messageDraft.value=entry.content
  })
}

function saveMessageRevision(deleted){
  const edit=messageEdit.value,content=messageDraft.value
  if(!ready.value||!edit||uncertain.value||directoryUncertain.value||edit.worldId!==world.value
    ||edit.conversationId!==conversation.value||(!deleted&&(!content.trim()||content.length>4000||content===edit.content)))return
  return perform(async current=>{
    const {worldId,conversationId,messageId,revision}=edit
    uncertain.value=true;uncertainScope={worldId,conversationId};uncertainMessageId=null;reviewed.value=false
    const common={worldId,conversationId,messageId,expectedRevision:revision}
    const receipt=await nativeSession.execute('chat',deleted?{type:'deleteMessage',...common}:{type:'reviseMessage',...common,content})
    if(!current())return
    const checked=await nativeSession.execute('chat',{type:'inspectMessageRevision',worldId,conversationId,messageId})
    if(!current())return
    if(checked.revision!==receipt.revision||checked.deleted!==deleted||checked.content!==(deleted?'':content))throw Error('P7_MESSAGE_READBACK_REQUIRED')
    const page=await nativeSession.execute('chat',{type:'readConversation',worldId,conversationId})
    if(!current())return
    const shown=deleted?'（已删除的原始记录）':content
    if(!page.messages.some(row=>row.id===messageId&&row.text===shown))throw Error('P7_MESSAGE_READBACK_REQUIRED')
    messages.value=[...page.messages].reverse()
    clearMessageEdit();uncertain.value=false;uncertainScope=null;reviewed.value=false
    if(['private','group'].includes(conversationKind.value))await refreshDeferred(current,worldId,conversationId)
    if(!current())return
    status.value=deleted?'记录已删除并读回。':'记录已修订并读回。'
  })
}

function acknowledgeReview() {
  if (!uncertain.value || !reviewed.value || busy.value || !unlocked.value
    || uncertainScope?.worldId !== world.value || uncertainScope?.conversationId !== conversation.value) return
  uncertain.value = false
  uncertainScope = null
  uncertainMessageId = null
  reviewed.value = false
  draft.value = ''
  status.value = '已确认核对记录；不会重发上一条消息。'
  armDeferredTimer()
}

async function save() {
  if (!canSave.value) return
  const worldId = world.value, conversationId = conversation.value, text = draft.value.trim()
  // Uncertainty persists even if backgrounding crosses a committed write.
  uncertain.value = true
  uncertainScope = { worldId, conversationId }
  uncertainMessageId = null
  reviewed.value = false
  await perform(async current => {
    const receipt = await nativeSession.execute('chat', { type: 'sendMessage', worldId, conversationId, text })
    if (!current()) return
    uncertainMessageId = receipt.messageId
    const page = await nativeSession.execute('chat', { type: 'readConversation', worldId, conversationId })
    if (!current()) return
    messages.value = [...page.messages].reverse()
    if (!messages.value.some(row => row.id === receipt.messageId)) {
      status.value = '保存结果未确认，请核对会话记录，不要重复提交。'
      return
    }
    draft.value = ''
    uncertain.value = false
    uncertainScope = null
    uncertainMessageId = null
    reviewed.value = false
    clearDeferred()
    status.value = '消息已保存并读回。本专项不生成 AI 回复。'
  })
}

// Explicit fixed-delay signed rehearsal. The native SQLite worker owns all
// IDs, time, due checks, attempt/lease, and exact scope; WebView timers only
// ask it to check a task and never carry an authorization token.
async function refreshDeferred(current,worldId,conversationId){
  const observed=await nativeSession.execute('chat',{type:'inspectDeferredReply',worldId,conversationId})
  if(current()&&world.value===worldId&&conversation.value===conversationId)deferredView.value=observed
}
function armDeferredTimer(){
  if(eventReviewPage.value||candidateReviewPage.value){clearDeferredTimer();return}
  clearDeferredTimer()
  const task=scopedDeferred.value
  if(!task||!foreground.value||!unlocked.value||disposed||busy.value||uncertain.value||directoryUncertain.value
      ||!['pending','running'].includes(task.status)
      ||task.status==='pending'&&task.sourceId!==latestUserSource.value)return
  const delay=Math.max(100,Math.min(30000,task.checkAt-Date.now()+30))
  deferredTimer=setTimeout(()=>{
    deferredTimer=undefined
    if(disposed||!foreground.value||!unlocked.value||busy.value||uncertain.value||directoryUncertain.value||scopedDeferred.value!==task)return
    if(Date.now()<task.checkAt){armDeferredTimer();return}
    if(task.status==='pending')void completeDeferred(task)
    else void perform(current=>refreshDeferred(current,task.worldId,task.conversationId))
  },delay)
}
// This extra scheduler is opt-in only in the signed disposable rehearsal;
// normal production admission remains vetoed. It never deselects the UI.
function armDueTimer(){
  clearDueTimer()
  if((!dueEnabled.value&&!contactEnabled.value&&!socialEnabled.value)||!foreground.value||!unlocked.value||disposed||busy.value||uncertain.value||directoryUncertain.value
    ||eventReviewPage.value||candidateReviewPage.value)return
  dueTimer=setTimeout(()=>{dueTimer=undefined;void runDuePage()},30000)
}
async function runDuePage(){
  if((!dueEnabled.value&&!contactEnabled.value&&!socialEnabled.value)||!foreground.value||!unlocked.value||disposed||busy.value||uncertain.value||directoryUncertain.value
    ||eventReviewPage.value||candidateReviewPage.value)return
  await perform(async current=>{
    const controller=new AbortController();providerAbort=controller
    try{
      const organized={summaryCount:0,memoryCount:0,failed:0}
      const result=dueEnabled.value?await nativeDueConsumer.run({signal:controller.signal,current,
        beforeCommit:scope=>{uncertain.value=true;uncertainScope=scope;uncertainMessageId=null;reviewed.value=false},
        onVerified:scope=>{
          if(uncertainScope&&uncertainScope.worldId===scope.worldId&&uncertainScope.conversationId===scope.conversationId){
            uncertain.value=false;uncertainScope=null;uncertainMessageId=null;reviewed.value=false
          }
        },afterVerified:async scope=>{
          if(!postReplyOrganizerEnabled.value)return
          const outcome=await postReplyOrganizers(current,scope,false)
          if(outcome){organized.summaryCount+=outcome.summaryCount;organized.memoryCount+=outcome.memoryCount;organized.failed+=outcome.failed}
        }}):null
      if(current()&&result&&(result.succeeded||result.failed)){
        status.value='其他会话延期回复已核对：完成 '+result.succeeded+'，失败 '+result.failed+'。'
        if(organized.summaryCount||organized.memoryCount||organized.failed)status.value+=' 自动整理已核对：摘要 '+organized.summaryCount+'，候选记忆 '+organized.memoryCount+'，未完成 '+organized.failed+'。'
      }
      if(current()&&contactEnabled.value){
        const receipt=await nativeContactConsumer.run({current})
        if(current()&&receipt?.status==='completed'){
          if(receipt.worldId===world.value&&conversation.value){
            const page=await nativeSession.execute('chat',{type:'readConversation',worldId:world.value,conversationId:conversation.value})
            if(!current())return
            messages.value=[...page.messages].reverse()
          }
          if(current())status.value='主动联系已由原生保存并核对（封闭离线验收）。'
        }else if(current()&&receipt?.status==='failed')status.value='主动联系未完成，本次任务不会自动重试。'
      }
      if(current()&&socialEnabled.value){
        const receipt=await nativeSocialConsumer.run({current})
        if(current()&&receipt?.status==='completed'){
          if(receipt.worldId===world.value&&conversation.value){
            const page=await nativeSession.execute('chat',{type:'readConversation',worldId:world.value,conversationId:conversation.value})
            if(!current())return
            messages.value=[...page.messages].reverse()
          }
          if(current())status.value='自主活动已由原生核对：规则窗口 '+receipt.windows+'，规则事件 '+receipt.ruleEvents+'，自主交流 '+receipt.socialScenes+' 场（封闭离线验收）。'
        }
      }
    }finally{if(providerAbort===controller)providerAbort=undefined;controller.abort()}
  })
}
function toggleDue(){
  if(dueEnabled.value){dueEnabled.value=false;clearDueTimer();armDueTimer();return}
  if(!foreground.value||!unlocked.value||busy.value||uncertain.value||directoryUncertain.value)return
  dueEnabled.value=true;nativeDueConsumer.reset();void runDuePage()
}
function toggleSocial(){
  if(socialEnabled.value){socialEnabled.value=false;nativeSocialConsumer.reset();clearDueTimer();armDueTimer();return}
  if(!foreground.value||!unlocked.value||busy.value||uncertain.value||directoryUncertain.value)return
  socialEnabled.value=true;nativeSocialConsumer.reset();void runDuePage()
}
function toggleContact(){
  if(contactEnabled.value){contactEnabled.value=false;nativeContactConsumer.reset();clearDueTimer();armDueTimer();return}
  if(!foreground.value||!unlocked.value||busy.value||uncertain.value||directoryUncertain.value)return
  contactEnabled.value=true;nativeContactConsumer.reset();void runDuePage()
}
async function postReplyOrganizers(current,scope,show=true){
  if(!postReplyOrganizerEnabled.value||!current())return
  const before=status.value
  try{
    const outcome=await runKanataP7NativePostReplyOrganizers({execute:nativeSession.execute,scope,current})
    if(show&&current()&&(outcome.summaryCount||outcome.memoryCount||outcome.failed))
      status.value=before+' 自动整理已核对：摘要 '+outcome.summaryCount+'，候选记忆 '+outcome.memoryCount+'，未完成 '+outcome.failed+'。'
    return outcome
  }catch{
    if(current()){lock();status.value='原回复已保存并读回；自动整理结果未确认，请重新认证，不会重发原回复。'}
  }
}
function togglePostReplyOrganizer(){
  if(!foreground.value||!unlocked.value||busy.value||uncertain.value||directoryUncertain.value)return
  postReplyOrganizerEnabled.value=!postReplyOrganizerEnabled.value
}
function runActualOrganizer(kind){
  const worldId=world.value,conversationId=conversation.value
  const projection=activityProjection.value
  const instanceId=projection?.world.worldId===worldId?projection.actor?.id:null
  if(!ready.value||!worldId||!foreground.value||!unlocked.value||busy.value||uncertain.value||directoryUncertain.value
    ||(kind!=='contact'&&(!conversationId||!instanceId)))return
  return perform(async current=>{
    const command=kind==='contact'?{type:'runActualOrganizer',kind,worldId}:{type:'runActualOrganizer',kind,worldId,conversationId,instanceId}
    const receipt=await nativeSession.execute('chat',command)
    if(!current()||world.value!==worldId)return
    if(kind==='contact'&&receipt.status==='completed'&&conversationId&&conversation.value===conversationId){
      const page=await nativeSession.execute('chat',{type:'readConversation',worldId,conversationId})
      if(!current())return
      messages.value=[...page.messages].reverse()
    }
    const label=kind==='contact'?'主动联系':kind==='memory'?'候选记忆':'摘要'
    status.value=receipt.status==='waiting'?label+'等待可信到期，请稍后再检查。':
      receipt.status==='not-needed'?label+'当前无需执行。':receipt.status==='failed'?label+'未完成，不自动重试。':
        label+'已保存并由原生核对，共 '+receipt.resultCount+' 项（封闭离线验收）。'
  })
}
function clearMemoryReviewEditor(){
  memoryCandidatePage.value=null;memoryReviewPage.value=null;memoryReviewDecision.value=null;memoryReviewChecked.value=null
}
function memoryCandidateScope(){
  const projection=activityProjection.value
  if(!world.value||!conversation.value||projection?.world.worldId!==world.value||!projection.actor)return null
  return {worldId:world.value,conversationId:conversation.value,instanceId:projection.actor.id}
}
function sameMemoryScope(a,b){
  return a&&b&&a.worldId===b.worldId&&a.conversationId===b.conversationId&&a.instanceId===b.instanceId
}
function memoryReviewCommand(type,page,fields={}){
  const {worldId,conversationId,instanceId,memoryId,ticket}=page
  return {type,worldId,conversationId,instanceId,memoryId,ticket,...fields}
}
async function loadMemoryCandidates(more=false){
  const scope=memoryCandidateScope(),old=memoryCandidatePage.value
  if(!scope||!ready.value||busy.value||uncertain.value||directoryUncertain.value||memoryReviewUncertain.value||more&&(!sameMemoryScope(old,scope)||!old.cursor))return
  memoryReviewPage.value=null;memoryReviewDecision.value=null
  return perform(async current=>{
    const page=await nativeSession.execute('chat',{type:'listMemoryCandidates',...scope,...(more&&{cursor:old.cursor})})
    if(!current())return
    if(!sameMemoryScope(page,scope))throw Error('P7_MEMORY_REVIEW_SCOPE')
    memoryCandidatePage.value=page
  },false,false,true)
}
async function previewMemoryCandidate(entry){
  const scope=memoryCandidateScope(),list=memoryCandidatePage.value
  if(!sameMemoryScope(scope,list)||!list.entries.some(row=>row.id===entry.id&&row.revision===entry.revision)||busy.value||uncertain.value||directoryUncertain.value||memoryReviewUncertain.value)return
  memoryReviewPage.value=null;memoryReviewDecision.value=null
  return perform(async current=>{
    const page=await nativeSession.execute('chat',{type:'previewMemoryCandidate',...scope,memoryId:entry.id,revision:entry.revision})
    if(!current())return
    if(!sameMemoryScope(page,scope)||page.memoryId!==entry.id||page.revision!==entry.revision)throw Error('P7_MEMORY_REVIEW_SCOPE')
    memoryReviewPage.value=page
  },false,false,true)
}
async function nextMemoryConflictPage(){
  const old=memoryReviewPage.value
  if(!old?.more||busy.value||directoryUncertain.value||memoryReviewDecision.value)return
  return perform(async current=>{
    const page=await nativeSession.execute('chat',memoryReviewCommand('nextMemoryCandidate',old))
    if(!current())return
    if(!sameMemoryScope(page,old)||page.memoryId!==old.memoryId||page.ticket!==old.ticket||page.revision!==old.revision
      ||page.reviewedCount!==old.reviewedCount+page.entries.length||page.conflictCount!==old.conflictCount||JSON.stringify(page.root)!==JSON.stringify(old.root))
      throw Error('P7_MEMORY_REVIEW_SCOPE')
    memoryReviewPage.value=page
  },false,false,true)
}
async function cancelMemoryCandidate(){
  const old=memoryReviewPage.value
  if(!old||busy.value)return
  return perform(async current=>{
    const result=await nativeSession.execute('chat',memoryReviewCommand('cancelMemoryCandidate',old))
    if(current()&&result.status==='cancelled'){memoryReviewPage.value=null;memoryReviewDecision.value=null}
  },false,false,true)
}
function chooseMemoryDecision(decision){
  if(!memoryReviewPage.value||memoryReviewPage.value.more||busy.value||uncertain.value||directoryUncertain.value)return
  memoryReviewDecision.value=decision
}
async function confirmMemoryCandidate(){
  const old=memoryReviewPage.value,decision=memoryReviewDecision.value
  if(!old||old.more||!['adopt','dismiss'].includes(decision)||busy.value||uncertain.value||directoryUncertain.value||memoryReviewUncertain.value)return
  return perform(async current=>{
    try{
      memoryReviewUncertain.value={worldId:old.worldId,conversationId:old.conversationId,instanceId:old.instanceId,memoryId:old.memoryId,revision:old.revision,sourceCount:old.root.sourceCount,decision}
      memoryReviewChecked.value=null
      const result=await nativeSession.execute('chat',memoryReviewCommand('confirmMemoryCandidate',old,{decision}))
      if(!current())return
      if(result.revision!==old.revision+1||result.sourceCount!==old.root.sourceCount||result.status!==(decision==='adopt'?'active':'deleted'))throw Error('P7_MEMORY_REVIEW_UNCONFIRMED')
      memoryReviewPage.value=null;memoryReviewDecision.value=null
      const scope=memoryCandidateScope()
      if(!sameMemoryScope(scope,old))throw Error('P7_MEMORY_REVIEW_SCOPE')
      const page=await nativeSession.execute('chat',{type:'listMemoryCandidates',...scope})
      if(current()){
        if(!sameMemoryScope(page,scope)||page.entries.some(row=>row.id===old.memoryId))throw Error('P7_MEMORY_REVIEW_UNCONFIRMED')
        memoryCandidatePage.value=page;memoryReviewUncertain.value=null;memoryReviewChecked.value=null;status.value=decision==='adopt'?'候选记忆已采用并独立读回。':'候选记忆已舍弃并独立读回，原始消息保留。'
      }
    }catch{
      if(current()){lock();status.value='候选记忆处理结果未确认，请重新认证核对，不会重复提交。'}
    }
  },false,false,true)
}
async function inspectUncertainMemoryReview(){
  const pending=memoryReviewUncertain.value,scope=memoryCandidateScope()
  if(!pending||!sameMemoryScope(scope,pending)||busy.value||!unlocked.value)return
  return perform(async current=>{
    const result=await nativeSession.execute('chat',{type:'inspectMemoryCandidateOutcome',...scope,memoryId:pending.memoryId})
    if(!current())return
    if(!sameMemoryScope(result,pending)||result.memoryId!==pending.memoryId)throw Error('P7_MEMORY_REVIEW_SCOPE')
    const expected=pending.decision==='adopt'?'active':'deleted'
    const known=result.status===expected&&result.revision===pending.revision+1&&result.sourceCount===pending.sourceCount
      &&(expected==='active'?result.confirmed:result.redacted)
    if(known){
      memoryReviewUncertain.value=null;memoryReviewChecked.value=null;status.value='已核实上次候选记忆处理成功，无需重试。'
    }else if(result.status==='candidate'&&result.revision===pending.revision&&result.sourceCount===pending.sourceCount){
      memoryReviewUncertain.value=null;memoryReviewChecked.value=null;status.value='已核实上次候选处理未提交，不会自动重试。'
    }else{
      memoryReviewChecked.value=result;status.value='候选记忆已发生其他变化，请核对状态后明确确认，不会重试。'
    }
  },false,false,true)
}
function acknowledgeMemoryReviewOutcome(){
  if(!memoryReviewUncertain.value||!memoryReviewChecked.value||!sameMemoryScope(memoryCandidateScope(),memoryReviewUncertain.value)||busy.value)return
  memoryReviewUncertain.value=null;memoryReviewChecked.value=null;status.value='已核对候选记忆当前状态。'
}
function inspectActivityCommand(worldId,actorId){
  return actorId?{type:'inspectActorActivity',worldId,actorId}:{type:'inspectWorldActivity',worldId}
}
function matchingActivity(receipt,command,prior){
  const current=receipt.projection,actor=command.type==='setActorActivity'
  const fields=actor?current.actor:current.world
  const expectedRevision=command.worldRevision+1
  return current.world.worldId===command.worldId&&current.world.worldRevision===expectedRevision
    &&fields?.autonomyEnabled===command.autonomyEnabled&&fields?.proactiveEnabled===command.proactiveEnabled
    &&(actor?current.actor?.id===command.actorId&&current.actor.revision===command.actorRevision+1
        &&current.world.autonomyEnabled===prior.world.autonomyEnabled&&current.world.proactiveEnabled===prior.world.proactiveEnabled
        &&current.world.notificationsEnabled===prior.world.notificationsEnabled
      :current.world.notificationsEnabled===command.notificationsEnabled)
}
async function openActivityControls(actorId=null){
  const worldId=world.value,pending=activityUncertainScope.value
  if(!ready.value||!worldId||!unlocked.value||busy.value||uncertain.value
    ||directoryUncertain.value&&pending?.command.worldId!==worldId)return
  // A missing receipt may only be reconciled against the exact original target.
  if(pending)actorId=pending.command.actorId||null
  return perform(async current=>{
    clearTitleEdit();clearCardPicker();clearGroupPicker();clearMessageEdit();clearGroupLimits();clearScheduleEditor();clearWorldPolicy();clearManualWindow()
    const receipt=await nativeSession.execute('chat',inspectActivityCommand(worldId,actorId))
    if(!current())return
    acceptActivityProjection(receipt)
    if(pending){
      activityReviewed.value=true
      if(matchingActivity(receipt,pending.command,pending.prior)){
        directoryUncertain.value=false;activityUncertainScope.value=null;activityReviewed.value=false
        status.value='已核实上次自主活动开关保存成功。'
      }else status.value='已读取当前自主活动开关，请核对并确认，不会重试上次保存。'
    }
    if(!directoryUncertain.value){
      const page=await nativeSession.execute('chat',{type:'listActors',worldId})
      if(!current())return
      activityActors.value=page.entries;activityCursor.value=page.cursor??null
    }
  })
}
async function moreActivityActors(){
  if(!activityProjection.value||!activityCursor.value||busy.value||directoryUncertain.value)return
  const worldId=world.value,cursor=activityCursor.value
  return perform(async current=>{
    const page=await nativeSession.execute('chat',{type:'listActors',worldId,cursor})
    if(!current())return
    activityActors.value=[...activityActors.value,...page.entries.filter(row=>!activityActors.value.some(old=>old.id===row.id))]
    activityCursor.value=page.cursor??null
  })
}
async function saveActivityControls(){
  const prior=activityProjection.value,d=activityDraft.value
  if(!prior||!d||prior.world.worldId!==world.value||busy.value||uncertain.value||directoryUncertain.value||!activityDraftChanged.value)return
  const worldId=prior.world.worldId,worldRevision=prior.world.worldRevision
  const command=prior.actor?{type:'setActorActivity',worldId,worldRevision,actorId:prior.actor.id,actorRevision:prior.actor.revision,
    autonomyEnabled:d.autonomyEnabled,proactiveEnabled:d.proactiveEnabled}:
    {type:'setWorldActivity',worldId,worldRevision,autonomyEnabled:d.autonomyEnabled,proactiveEnabled:d.proactiveEnabled,notificationsEnabled:d.notificationsEnabled}
  directoryUncertain.value=true;activityUncertainScope.value={command,prior};activityReviewed.value=false
  await perform(async current=>{
    const receipt=await nativeSession.execute('chat',command)
    if(!current())return
    const checked=await nativeSession.execute('chat',inspectActivityCommand(worldId,command.actorId))
    if(!current())return
    if(!receipt.changed||!matchingActivity(checked,command,prior)||JSON.stringify(receipt.projection)!==JSON.stringify(checked.projection))
      throw Error('P7_ACTIVITY_CONTROL_READBACK_REQUIRED')
    acceptActivityProjection(checked);clearScheduleEditor();clearWorldPolicy()
    // No provider/notification/autonomous dispatch from a flag mutation.
    directoryUncertain.value=false;activityUncertainScope.value=null;activityReviewed.value=false
    status.value='自主活动开关已保存并读回。'
  })
}
function startManualWindow(){
  const w=activityProjection.value?.world
  if(!w||activityProjection.value.actor||!w.autonomyEnabled||w.worldId!==world.value||busy.value||uncertain.value||directoryUncertain.value)return
  manualWindowConfirm.value=true
}
async function confirmManualWindows(){
  const w=activityProjection.value?.world
  if(!manualWindowConfirm.value||!w||activityProjection.value.actor||!w.autonomyEnabled||w.worldId!==world.value||busy.value||uncertain.value||directoryUncertain.value)return
  manualWindowConfirm.value=false;manualWindowResult.value=null;clearWorldPolicy();clearScheduleEditor()
  const worldId=w.worldId,worldRevision=w.worldRevision,from=w.lastSimulatedAt
  let watermark=from,windows=0,events=0,skippedMs=0,more=false
  directoryUncertain.value=true;manualWindowPending.value={worldId,worldRevision,from,lastConfirmed:from,windows:0,events:0,skippedMs:0};manualWindowReviewed.value=false
  await perform(async current=>{
    for(let i=0;i<6;i++){
      if(!current())return
      const receipt=await nativeSession.execute('chat',{type:'advanceManualWindow',worldId,worldRevision,watermark})
      if(!current())return
      watermark=receipt.watermark;windows+=receipt.windows;events+=receipt.events;skippedMs+=receipt.skippedMs;more=receipt.more
      manualWindowPending.value={worldId,worldRevision,from,lastConfirmed:watermark,windows,events,skippedMs}
      if(!more||receipt.windows===0)break
    }
    const checked=await nativeSession.execute('chat',{type:'inspectWorldActivity',worldId})
    if(!current())return
    const after=checked.projection.world
    if(after.worldRevision!==worldRevision||after.lastSimulatedAt!==watermark||after.autonomyEnabled!==w.autonomyEnabled
      ||after.proactiveEnabled!==w.proactiveEnabled||after.notificationsEnabled!==w.notificationsEnabled)throw Error('P7_MANUAL_WINDOW_READBACK_REQUIRED')
    acceptActivityProjection(checked);manualWindowResult.value={windows,events,skippedMs,watermark,more}
    directoryUncertain.value=false;manualWindowPending.value=null;manualWindowReviewed.value=false
    status.value=windows?'规则补算已完成并读回。':'目前没有需要补算的完整窗口。'
  })
}
async function reviewManualWindows(){
  const pending=manualWindowPending.value
  if(!pending||pending.worldId!==world.value||!directoryUncertain.value||busy.value||uncertain.value)return
  return perform(async current=>{
    const checked=await nativeSession.execute('chat',{type:'inspectWorldActivity',worldId:pending.worldId})
    if(!current())return
    acceptActivityProjection(checked)
    manualWindowResult.value={windows:pending.windows,events:pending.events,skippedMs:pending.skippedMs,
      watermark:checked.projection.world.lastSimulatedAt,lastConfirmed:pending.lastConfirmed,uncertain:true}
    manualWindowReviewed.value=true
    status.value='已读取真实补算水位，请核对；不会重试上次未确认的窗口。'
  })
}
async function openWorldPolicy(){
  const pending=policyUncertainScope.value,worldId=world.value
  if(!worldId||busy.value||uncertain.value||directoryUncertain.value&&pending?.worldId!==worldId)return
  if(!pending&&(!activityProjection.value||activityProjection.value.actor))return
  return perform(async current=>{
    const receipt=await nativeSession.execute('chat',{type:'inspectWorldPolicy',worldId})
    if(!current())return
    acceptWorldPolicy(receipt)
    if(pending){
      const activity=await nativeSession.execute('chat',{type:'inspectWorldActivity',worldId})
      if(!current())return
      if(activity.projection.world.worldRevision!==receipt.projection.world.worldRevision)throw Error('P7_WORLD_POLICY_CHANGED')
      acceptActivityProjection(activity);policyReviewed.value=true
      if(receipt.projection.world.worldRevision===pending.worldRevision+1&&receipt.projection.policyRevision===pending.policyRevision+1
        &&samePolicyFields(receipt.projection.fields,pending)){
        directoryUncertain.value=false;policyUncertainScope.value=null;policyReviewed.value=false
        status.value='已核实上次世界活动策略保存成功。'
      }else status.value='已读取当前世界活动策略，请核对，不会自动重试。'
    }else if(activityProjection.value.world.worldRevision!==receipt.projection.world.worldRevision)throw Error('P7_WORLD_POLICY_CHANGED')
  })
}
async function saveWorldPolicy(){
  const p=worldPolicy.value,d=policyDraft.value
  if(!p||!d||p.world.worldId!==world.value||busy.value||uncertain.value||directoryUncertain.value||!validPolicyDraft.value||!policyChanged.value)return
  const worldId=p.world.worldId
  const command={type:'setWorldPolicy',worldId,worldRevision:p.world.worldRevision,policyRevision:p.policyRevision,...d}
  directoryUncertain.value=true;policyUncertainScope.value=command;policyReviewed.value=false
  await perform(async current=>{
    const receipt=await nativeSession.execute('chat',command)
    if(!current())return
    const checked=await nativeSession.execute('chat',{type:'inspectWorldPolicy',worldId})
    if(!current())return
    if(!receipt.changed||JSON.stringify(receipt.projection)!==JSON.stringify(checked.projection)
      ||!samePolicyFields(checked.projection.fields,command))throw Error('P7_WORLD_POLICY_READBACK_REQUIRED')
    const activity=await nativeSession.execute('chat',{type:'inspectWorldActivity',worldId})
    if(!current())return
    if(activity.projection.world.worldRevision!==checked.projection.world.worldRevision)throw Error('P7_WORLD_POLICY_CHANGED')
    acceptActivityProjection(activity);acceptWorldPolicy(checked)
    directoryUncertain.value=false;policyUncertainScope.value=null;policyReviewed.value=false
    status.value='世界活动策略已保存并读回。'
  })
}
async function readActorSchedules(){
  const a=activityProjection.value
  if(!a?.actor||a.world.worldId!==world.value||busy.value||uncertain.value||directoryUncertain.value)return
  return perform(async current=>{
    const page=await nativeSession.execute('chat',{type:'listActorSchedules',worldId:world.value,actorId:a.actor.id})
    if(!current())return
    if(page.worldRevision!==a.world.worldRevision)throw Error('P7_SCHEDULE_WORLD_CHANGED')
    schedulePage.value=page;scheduleDraft.value=null;scheduleDelete.value=null
  })
}
async function moreActorSchedules(){
  const old=schedulePage.value
  if(!old?.cursor||old.worldId!==world.value||busy.value||uncertain.value
    ||directoryUncertain.value&&scheduleUncertainScope.value?.command.actorId!==old.actorId)return
  return perform(async current=>{
    const page=await nativeSession.execute('chat',{type:'listActorSchedules',worldId:old.worldId,actorId:old.actorId,cursor:old.cursor})
    if(!current())return
    if(page.worldRevision!==old.worldRevision||page.entries.some(row=>old.entries.some(entry=>entry.id===row.id)))throw Error('P7_SCHEDULE_WORLD_CHANGED')
    schedulePage.value={...page,entries:[...old.entries,...page.entries]}
    if(directoryUncertain.value&&scheduleUncertainScope.value&&!page.cursor)scheduleReviewed.value=true
  })
}
function startSchedule(item=null){
  if(!schedulePage.value||busy.value||directoryUncertain.value)return
  scheduleDelete.value=null
  scheduleDraft.value=item?{id:item.id,revision:item.revision,...scheduleFieldsFrom(item)}:
    {daysMask:1,startMinute:600,endMinute:660,location:'',activity:'',resting:false}
}
function toggleScheduleDay(index){if(scheduleDraft.value&&!busy.value&&!directoryUncertain.value)scheduleDraft.value.daysMask^=1<<index}
function confirmScheduleDelete(item){
  if(!schedulePage.value?.entries.some(row=>row.id===item.id&&row.revision===item.revision)||busy.value||directoryUncertain.value)return
  scheduleDraft.value=null;scheduleDelete.value=item
}
function matchesScheduleReadback(read,command,receipt){
  if(read.worldRevision!==receipt.worldRevision||read.actorId!==command.actorId||read.worldId!==command.worldId)return false
  if(command.type==='deleteActorSchedule')return !read.present&&receipt.deletedId===command.scheduleId
  return read.present&&read.item.id===receipt.item.id&&read.item.revision===receipt.item.revision&&sameScheduleFields(read.item,command)
}
async function saveActorSchedule(deleting=false){
  const page=schedulePage.value,d=scheduleDraft.value,del=scheduleDelete.value
  if(!page||page.worldId!==world.value||activityProjection.value?.actor?.id!==page.actorId||busy.value||uncertain.value||directoryUncertain.value)return
  if(deleting?!del:!validScheduleDraft.value||!d)return
  const {worldId,actorId,worldRevision}=page
  const command=deleting?{type:'deleteActorSchedule',worldId,actorId,worldRevision,scheduleId:del.id,scheduleRevision:del.revision}:
    d.id?{type:'editActorSchedule',worldId,actorId,worldRevision,scheduleId:d.id,scheduleRevision:d.revision,...scheduleFieldsFrom(d)}:
      {type:'createActorSchedule',worldId,actorId,worldRevision,...scheduleFieldsFrom(d)}
  directoryUncertain.value=true
  // The lock/revoke path retains scope and a digest, never the plaintext
  // location/activity draft. A lost create has no trustworthy native ID.
  scheduleUncertainScope.value={command:{type:command.type,worldId,actorId,worldRevision,
    ...(command.scheduleId&&{scheduleId:command.scheduleId,scheduleRevision:command.scheduleRevision})},
    proof:deleting?null:scheduleProof(command)}
  scheduleReviewed.value=false
  await perform(async current=>{
    const receipt=await nativeSession.execute('chat',command)
    if(!current())return
    const scheduleId=receipt.item?.id||receipt.deletedId
    const read=await nativeSession.execute('chat',{type:'inspectActorSchedule',worldId,actorId,scheduleId})
    if(!current())return
    if(!matchesScheduleReadback(read,command,receipt))throw Error('P7_SCHEDULE_READBACK_REQUIRED')
    const activity=await nativeSession.execute('chat',{type:'inspectActorActivity',worldId,actorId})
    if(!current())return
    const fresh=await nativeSession.execute('chat',{type:'listActorSchedules',worldId,actorId})
    if(!current())return
    if(fresh.worldRevision!==receipt.worldRevision||activity.projection.world.worldRevision!==receipt.worldRevision)throw Error('P7_SCHEDULE_WORLD_CHANGED')
    acceptActivityProjection(activity);schedulePage.value=fresh;scheduleDraft.value=null;scheduleDelete.value=null
    directoryUncertain.value=false;scheduleUncertainScope.value=null;scheduleReviewed.value=false
    status.value='角色虚拟日程已保存并读回。'
  })
}
async function reviewActorSchedule(){
  const pending=scheduleUncertainScope.value
  if(!pending||!directoryUncertain.value||pending.command.worldId!==world.value||busy.value||uncertain.value)return
  const command=pending.command,{worldId,actorId}=command
  return perform(async current=>{
    const activity=await nativeSession.execute('chat',{type:'inspectActorActivity',worldId,actorId})
    if(!current())return
    const page=await nativeSession.execute('chat',{type:'listActorSchedules',worldId,actorId})
    if(!current())return
    if(activity.projection.world.worldRevision!==page.worldRevision)throw Error('P7_SCHEDULE_WORLD_CHANGED')
    acceptActivityProjection(activity);schedulePage.value=page;scheduleDraft.value=null;scheduleDelete.value=null
    if(command.scheduleId){
      const checked=await nativeSession.execute('chat',{type:'inspectActorSchedule',worldId,actorId,scheduleId:command.scheduleId})
      if(!current())return
      if(checked.worldRevision!==page.worldRevision)throw Error('P7_SCHEDULE_WORLD_CHANGED')
      scheduleReviewItem.value=checked
      scheduleReviewed.value=true
      if(checked.worldRevision===command.worldRevision+1&&(command.type==='deleteActorSchedule'?!checked.present:
          checked.present&&checked.item.revision===command.scheduleRevision+1&&scheduleProof(checked.item)===pending.proof)){
        directoryUncertain.value=false;scheduleUncertainScope.value=null;scheduleReviewed.value=false
        status.value='已核实上次虚拟日程保存成功。';return
      }
    }else scheduleReviewed.value=!page.cursor
    status.value='已读取原角色日程，请核对全部相关日程，不会自动重试上次操作。'
  })
}
async function inspectReplyTiming(){
  if(!ready.value||!unlocked.value||busy.value||!['private','group'].includes(conversationKind.value)||uncertain.value
      ||directoryUncertain.value&&!(timingUncertainScope.value?.worldId===world.value&&timingUncertainScope.value?.conversationId===conversation.value))return
  const worldId=world.value,conversationId=conversation.value
  return perform(async current=>{
    const value=await nativeSession.execute('chat',{type:'inspectReplyTiming',worldId,conversationId})
    if(!current())return
    replyTiming.value=value;timingEnabled.value=value.enabled;timingWait.value=value.waitMs;timingError.value=''
    const pending=timingUncertainScope.value
    if(pending?.worldId===worldId&&pending.conversationId===conversationId){
      timingReviewed.value=true
      if(value.revision===pending.expectedRevision+1&&value.enabled===pending.enabled&&value.waitMs===pending.waitMs){
        directoryUncertain.value=false;timingUncertainScope.value=null;timingReviewed.value=false
        status.value='已核实上次活动等待设置保存成功。'
      }else status.value='已读取当前活动等待设置，请核对并确认，不会重试上次保存。'
    }
  })
}
async function saveReplyTiming(){
  const prior=replyTiming.value
  if(!prior||prior.worldId!==world.value||prior.conversationId!==conversation.value||busy.value||uncertain.value||directoryUncertain.value)return
  if(!validTimingWait.value){timingError.value='请输入 1000 至 30000 的整数毫秒。';return}
  const {worldId,conversationId,revision}=prior,enabled=timingEnabled.value,waitMs=timingWait.value
  // Like other policy writes, a missing response is not authority to retry.
  directoryUncertain.value=true;timingUncertainScope.value={worldId,conversationId,expectedRevision:revision,enabled,waitMs};timingReviewed.value=false
  // Use the existing record review fence instead of allowing a repeated CAS.
  await perform(async current=>{
    const receipt=await nativeSession.execute('chat',{type:'setReplyTiming',worldId,conversationId,expectedRevision:revision,enabled,waitMs})
    if(!current())return
    const checked=await nativeSession.execute('chat',{type:'inspectReplyTiming',worldId,conversationId})
    if(!current())return
    if(checked.revision!==receipt.revision||checked.enabled!==enabled||checked.waitMs!==waitMs)throw Error('P7_REPLY_TIMING_READBACK_REQUIRED')
    replyTiming.value=checked;timingEnabled.value=checked.enabled;timingWait.value=checked.waitMs;timingError.value=''
    await refreshDeferred(current,worldId,conversationId)
    if(!current())return
    directoryUncertain.value=false;timingUncertainScope.value=null;timingReviewed.value=false;status.value='活动等待设置已保存并读回。'
  })
}
async function saveDeferred(configured=false){
  if(!canDefer.value||!configured&&(!Number.isSafeInteger(deferredDelay.value)||deferredDelay.value<1000||deferredDelay.value>30000))return
  const worldId=world.value,conversationId=conversation.value,text=draft.value.trim(),delayMs=deferredDelay.value
  const group=conversationKind.value==='group'
  let readySource=''
  uncertain.value=true;uncertainScope={worldId,conversationId};uncertainMessageId=null;reviewed.value=false
  await perform(async current=>{
    const receipt=await nativeSession.execute('chat',configured?{type:'sendConfiguredMessage',worldId,conversationId,text}:{type:'sendDeferredMessage',worldId,conversationId,text,delayMs})
    if(!current())return
    uncertainMessageId=receipt.messageId
    const page=await nativeSession.execute('chat',{type:'readConversation',worldId,conversationId})
    if(!current())return
    messages.value=[...page.messages].reverse()
    await refreshDeferred(current,worldId,conversationId)
    if(!current())return
    const readyNow=configured&&receipt.status==='ready'
    if(!messages.value.some(row=>row.id===receipt.messageId&&row.role==='user')
        ||(readyNow?scopedDeferred.value?.status!=='none':scopedDeferred.value?.sourceId!==receipt.messageId
          ||scopedDeferred.value.status!=='pending'||scopedDeferred.value.checkAt!==receipt.checkAt)){
      status.value='等待任务保存结果未确认，请核对，不要重复发送。';return
    }
    draft.value='';uncertain.value=false;uncertainScope=null;uncertainMessageId=null;reviewed.value=false
    if(readyNow){readySource=receipt.messageId;status.value='活动条件无需等待，消息已保存并读回。'}
    else status.value='消息和等待任务已保存；仅当前台认证会话可用时执行离线回复。'
  })
  if(readySource&&world.value===worldId&&conversation.value===conversationId&&latestUserSource.value===readySource&&(conversationKind.value==='group')===group&&foreground.value&&unlocked.value&&!uncertain.value)
    await fullReply(group)
}
async function cancelDeferred(){
  const task=scopedDeferred.value
  if(!task||task.status!=='pending'||busy.value||uncertain.value||directoryUncertain.value)return
  const {worldId,conversationId,sourceId}=task
  uncertain.value=true;uncertainScope={worldId,conversationId};uncertainMessageId=null;reviewed.value=false
  await perform(async current=>{
    const checked=await nativeSession.execute('chat',{type:'cancelDeferredReply',worldId,conversationId,sourceId})
    if(!current())return
    deferredView.value=checked
    if(checked.status==='pending'&&checked.sourceId===sourceId){status.value='未确认取消，请核对。';return}
    uncertain.value=false;uncertainScope=null;reviewed.value=false
    status.value='已核对：原等待任务不再待执行。'
  })
}
async function completeDeferred(task,immediate=false){
  if(task!==scopedDeferred.value||task.status!=='pending'||task.sourceId!==latestUserSource.value||!foreground.value||!unlocked.value||busy.value
      ||uncertain.value||directoryUncertain.value)return
  const {worldId,conversationId,sourceId}=task
  await perform(async current=>{
    const controller=new AbortController();providerAbort=controller
    try{
      const group=conversationKind.value==='group'
      const outcome=await (group?runKanataP7NativeDeferredGroupReply:runKanataP7NativeDeferredReply)({execute:nativeSession.execute,complete:offlineCompletion,
        scope:{worldId,conversationId,sourceId},signal:controller.signal,current,
        beforeCommit:()=>{uncertain.value=true;uncertainScope={worldId,conversationId};uncertainMessageId=null;reviewed.value=false},
        onReceipt:()=>{}},immediate)
      if(!current())return
      if(outcome.state==='complete')messages.value=[...outcome.page.messages].reverse()
      else if(outcome.state==='failed'&&group){
        // Earlier speakers may already have durable exact read receipts.
        // Re-read after a confirmed terminal failure, never replay the prefix.
        const page=await nativeSession.execute('chat',{type:'readConversation',worldId,conversationId})
        if(!current())return
        messages.value=[...page.messages].reverse()
      }
      await refreshDeferred(current,worldId,conversationId)
      if(!current())return
      if(outcome.state==='not-ready')return
      if(outcome.state==='failed'){
        if(scopedDeferred.value?.status!==(immediate?'cancelled':'failed')||scopedDeferred.value.sourceId!==sourceId)throw Error('P7_DEFERRED_READBACK_REQUIRED')
        // Native terminal receipt proved no unresolved physical attempt, and
        // the current conversation was reread for a partial group response.
        if(group){uncertain.value=false;uncertainScope=null;uncertainMessageId=null;reviewed.value=false}
        status.value=immediate?'立即回复未完成；旧等待任务已取消，未自动重试。':'延迟回复已记录为失败，未自动重试。';return
      }
      if(!outcome.verified||scopedDeferred.value?.status!==(immediate?'cancelled':'succeeded')||scopedDeferred.value.sourceId!==sourceId){
        status.value='延迟回复结果未确认，请核对记录。';return
      }
      uncertain.value=false;uncertainScope=null;uncertainMessageId=null;reviewed.value=false
      status.value=immediate?'立即离线回复及用量已保存，旧等待任务已取消并读回。':'延迟离线回复、用量和任务终态已保存并读回。'
      await postReplyOrganizers(current,{worldId,conversationId,sourceId})
    }finally{if(providerAbort===controller)providerAbort=undefined;controller.abort()}
  })
}

// Explicitly synthetic debug-only rehearsal. Native owns the reply plan, ticket,
// response and all database changes; this page supplies no assistant bytes.
async function syntheticReply() {
  if (!canSyntheticReply.value) return
  const worldId = world.value, conversationId = conversation.value, sourceId = latestUserSource.value
  await perform(async current => {
    const prepared = await nativeSession.execute('chat', { type: 'prepareSyntheticReply', worldId, conversationId, sourceId })
    if (!current()) return
    if (prepared.sourceId !== sourceId) throw new Error('P7_NATIVE_REPLY_SCOPE')
    // After dispatch the write may have committed. Never resend on a missing
    // acknowledgement, including lifecycle changes between prepare and commit.
    uncertain.value = true
    uncertainScope = { worldId, conversationId }
    uncertainMessageId = null
    reviewed.value = false
    const receipt = await nativeSession.execute('chat', { type: 'commitSyntheticReply', worldId, conversationId, ticket: prepared.ticket })
    if (!current()) return
    if (receipt.sourceId !== sourceId) throw new Error('P7_NATIVE_REPLY_SCOPE')
    uncertainMessageId = receipt.messageId
    const page = await nativeSession.execute('chat', { type: 'readConversation', worldId, conversationId })
    if (!current()) return
    messages.value = [...page.messages].reverse()
    if (!messages.value.some(row => row.id === receipt.messageId && row.role === 'assistant')) {
      status.value = '合成回复结果未确认，请核对记录。'
      return
    }
    uncertain.value = false
    uncertainScope = null
    uncertainMessageId = null
    reviewed.value = false
    status.value = '合成回复已保存并读回（未调用 AI 模型）。'
  })
}

// This entry belongs exclusively to the signed disposable rehearsal. It runs
// the real provider protocol against an in-memory deterministic transport,
// with no network or user API key. The native worker authorizes each usage
// receipt and rechecks the exact full context before consuming the reply ticket.
const offlineCompletion = createDetailedCompletion(
  () => ({endpoint:'https://p7-provider.invalid/v1/chat/completions',apiKey:'synthetic-only',model:'p7-offline-rehearsal'}),
  async (url,options) => {
    if(url!=='https://p7-provider.invalid/v1/chat/completions'||options.signal?.aborted)throw new Error('ABORTED')
    const payload=JSON.parse(options.body)
    if(!Array.isArray(payload.messages)||!payload.messages.some(row=>row.role==='user'))throw new Error('INVALID_MESSAGES')
    return new Response([
      'data: '+JSON.stringify({choices:[{delta:{content:'完整上下文'}}]}),
      'data: '+JSON.stringify({choices:[{delta:{content:'离线模型回复'},finish_reason:'stop'}],usage:{prompt_tokens:12,completion_tokens:4}}),
      'data: [DONE]',
    ].join('\n\n')+'\n\n',{headers:{'content-type':'text/event-stream'}})
  },
)
// This fixture uses the actual detailed completion transport with an
// explicitly injected offline response. It never calls a real provider.
const offlineReminderCompletion=createDetailedCompletion(
  ()=>({endpoint:'https://p7-provider.invalid/v1/chat/completions',apiKey:'synthetic-only',model:'p7-offline-rehearsal'}),
  async(url,options)=>{
    if(url!=='https://p7-provider.invalid/v1/chat/completions'||options.signal?.aborted)throw Error('ABORTED')
    const payload=JSON.parse(options.body)
    if(payload.max_tokens!==64||payload.stream!==false||!Array.isArray(payload.messages)||payload.messages.length!==2)throw Error('INVALID_MESSAGES')
    return new Response(JSON.stringify({choices:[{message:{content:'2'},finish_reason:'stop'}],usage:{prompt_tokens:9,completion_tokens:1}}),{headers:{'content-type':'application/json'}})
  }
)
const nativeSocialConsumer=createKanataP7NativeSocialConsumer({execute:nativeSession.execute})
const nativeContactConsumer=createKanataP7NativeContactConsumer({execute:nativeSession.execute})
const nativeDueConsumer=createKanataP7NativeDueConsumer({execute:nativeSession.execute,complete:offlineCompletion,
  selected:scope=>scope.worldId===world.value&&scope.conversationId===conversation.value})

async function generateLifeReminder(){
  if(!ready.value||!isRoleReminderModule(lifeModule.value)||!unlocked.value||busy.value)return
  const moduleId=lifeModule.value
  lifeReminder.value=null;usageRecorded.value=null
  await perform(async current=>{
    const controller=new AbortController()
    providerAbort=controller
    try{
      const result=await runKanataP7NativeRoleReminder({execute:nativeSession.execute,complete:offlineReminderCompletion,moduleId,signal:controller.signal,current})
      if(!current()||moduleId!==lifeModule.value)return
      lifeReminder.value=result.recorded?result:{...result,body:ROLE_REMINDER_TEMPLATES[moduleId][0]}
    }finally{
      if(providerAbort===controller)providerAbort=undefined
      controller.abort()
    }
  })
}

// Explicit foreground rehearsal only: run the real protocol using a local
// synthetic response derived from the bounded records. Never network or log data.
const offlineWeightInsightCompletion=createDetailedCompletion(
  ()=>({endpoint:'https://p7-provider.invalid/v1/chat/completions',apiKey:'synthetic-only',model:'p7-offline-rehearsal'}),
  async(url,options)=>{
    if(url!=='https://p7-provider.invalid/v1/chat/completions'||options.signal?.aborted)throw Error('ABORTED')
    const payload=JSON.parse(options.body)
    if(payload.max_tokens!==512||payload.stream!==false||!Array.isArray(payload.messages)||payload.messages.length!==2)throw Error('INVALID_MESSAGES')
    const task=JSON.parse(payload.messages[1].content)
    const records=task.records
    if(!Array.isArray(records)||records.length>14||records.some(record=>!Number.isFinite(record.weight)))throw Error('INVALID_MESSAGES')
    const trend=records.length<2?'记录不足':records[0].weight>records[records.length-1].weight?'近期记录上升':
      records[0].weight<records[records.length-1].weight?'近期记录下降':'首尾记录相同'
    const body='离线体重分析：'+records.length+' 条授权记录，'+trend+'。'
    return new Response(JSON.stringify({choices:[{message:{content:body},finish_reason:'stop'}],usage:{prompt_tokens:17,completion_tokens:5}}),{headers:{'content-type':'application/json'}})
  }
)
async function generateWeightInsight(){
  if(!ready.value||lifeModule.value!=='weight'||!unlocked.value||busy.value)return
  weightInsight.value=null;usageRecorded.value=null
  await perform(async current=>{
    const controller=new AbortController()
    providerAbort=controller
    try{
      const result=await runKanataP7NativeWeightInsight({execute:nativeSession.execute,complete:offlineWeightInsightCompletion,signal:controller.signal,current})
      if(!current()||lifeModule.value!=='weight')return
      weightInsight.value=result
    }finally{
      if(providerAbort===controller)providerAbort=undefined
      controller.abort()
    }
  })
}

// A separate explicit elected module; the same detailed receipt ceremony
// uses only a deterministic local offline response. No real provider or
// real user data are used by this signed-only rehearsal route.
const offlineAdditionalInsightCompletion=createDetailedCompletion(
  ()=>({endpoint:'https://p7-provider.invalid/v1/chat/completions',apiKey:'synthetic-only',model:'p7-offline-rehearsal'}),
  async(url,options)=>{
    if(url!=='https://p7-provider.invalid/v1/chat/completions'||options.signal?.aborted)throw Error('ABORTED')
    const payload=JSON.parse(options.body)
    if(payload.max_tokens!==512||payload.stream!==false||!Array.isArray(payload.messages)||payload.messages.length!==2)throw Error('INVALID_MESSAGES')
    const task=JSON.parse(payload.messages[1].content),records=task.records
    if(!Array.isArray(records)||records.length>14)throw Error('INVALID_MESSAGES')
    const mood=task.scope==='最近最多14条已授权的主动心情记录；不包含自动填充。'
    const savings=task.scope==='最多14条已授权储蓄计划；未结清优先，随后按日期。'
    if(!mood&&!savings)throw Error('INVALID_MESSAGES')
    const label=mood?'离线心情分析：':'离线储蓄分析：'
    const body=label+records.length+' 条授权记录。'+(mood?'仅回顾主动记录。':
      records.filter(record=>record.isCleared===false).length+' 项仍在进行。')
    return new Response(JSON.stringify({choices:[{message:{content:body},finish_reason:'stop'}],usage:{prompt_tokens:23,completion_tokens:6}}),{headers:{'content-type':'application/json'}})
  }
)
async function generateAdditionalLifeInsight(){
  const moduleId=lifeModule.value
  if(!ready.value||(moduleId!=='mood'&&moduleId!=='savings')||!unlocked.value||busy.value)return
  weightInsight.value=null;usageRecorded.value=null
  await perform(async current=>{
    const controller=new AbortController()
    providerAbort=controller
    try{
      const result=await runKanataP7NativeAdditionalLifeInsight({execute:nativeSession.execute,complete:offlineAdditionalInsightCompletion,moduleId,signal:controller.signal,current})
      if(!current()||moduleId!==lifeModule.value)return
      weightInsight.value=result
    }finally{
      if(providerAbort===controller)providerAbort=undefined
      controller.abort()
    }
  })
}

// The native source was produced by the existing recurrence and completion
// rules, not by a separate synthetic scheduler. The local response is a
// deterministic rehearsal summary, not a real provider.
const offlineRecurringInsightCompletion=createDetailedCompletion(
  ()=>({endpoint:'https://p7-provider.invalid/v1/chat/completions',apiKey:'synthetic-only',model:'p7-offline-rehearsal'}),
  async(url,options)=>{
    if(url!=='https://p7-provider.invalid/v1/chat/completions'||options.signal?.aborted)throw Error('ABORTED')
    const payload=JSON.parse(options.body)
    if(payload.max_tokens!==512||payload.stream!==false||!Array.isArray(payload.messages)||payload.messages.length!==2)throw Error('INVALID_MESSAGES')
    const projection=JSON.parse(payload.messages[1].content).projection
    let body
    if(Array.isArray(projection?.upcoming)&&projection.upcoming.length<=14)
      body='离线日程分析：'+projection.upcoming.length+' 条近期实际日程。'
    else if(Array.isArray(projection?.todayItems)&&projection.todayItems.length<=14&&Array.isArray(projection?.planDefinitions)&&projection.planDefinitions.length<=14)
      body='离线待办分析：今日'+projection.todayItems.length+' 项，已完成'+projection.todayItems.filter(item=>item.completed===true).length+' 项。'
    else throw Error('INVALID_MESSAGES')
    return new Response(JSON.stringify({choices:[{message:{content:body},finish_reason:'stop'}],usage:{prompt_tokens:29,completion_tokens:8}}),{headers:{'content-type':'application/json'}})
  }
)
async function generateRecurringLifeInsight(){
  const moduleId=lifeModule.value
  if(!ready.value||(moduleId!=='schedule'&&moduleId!=='todo')||!unlocked.value||busy.value)return
  weightInsight.value=null;usageRecorded.value=null
  await perform(async current=>{
    const controller=new AbortController()
    providerAbort=controller
    try{
      const result=await runKanataP7NativeRecurringLifeInsight({execute:nativeSession.execute,complete:offlineRecurringInsightCompletion,moduleId,signal:controller.signal,current})
      if(!current()||moduleId!==lifeModule.value)return
      weightInsight.value=result
    }finally{
      if(providerAbort===controller)providerAbort=undefined
      controller.abort()
    }
  })
}

// Explicit home/report action; the native plan owns the one selected role
// and independently granted source list. The signed UI only sees the
// approved bounded prompt and uses an isolated deterministic transport.
const offlineAggregateInsightCompletion=createDetailedCompletion(
  ()=>({endpoint:'https://p7-provider.invalid/v1/chat/completions',apiKey:'synthetic-only',model:'p7-offline-rehearsal'}),
  async(url,options)=>{
    if(url!=='https://p7-provider.invalid/v1/chat/completions'||options.signal?.aborted)throw Error('ABORTED')
    const payload=JSON.parse(options.body)
    if(payload.max_tokens!==512||payload.stream!==false||!Array.isArray(payload.messages)||payload.messages.length!==2)throw Error('INVALID_MESSAGES')
    const entries=JSON.parse(payload.messages[1].content).entries
    if(!Array.isArray(entries)||entries.length<1||entries.length>5)throw Error('INVALID_MESSAGES')
    const body='离线综合分析：'+entries.length+' 个授权生活模块。仅回顾本次可见记录。'
    return new Response(JSON.stringify({choices:[{message:{content:body},finish_reason:'stop'}],usage:{prompt_tokens:31,completion_tokens:9}}),{headers:{'content-type':'application/json'}})
  }
)
async function generateAggregateLifeInsight(){
  const moduleId=lifeModule.value
  if(!ready.value||(moduleId!=='home'&&moduleId!=='reports')||!unlocked.value||busy.value)return
  weightInsight.value=null;usageRecorded.value=null
  await perform(async current=>{
    const controller=new AbortController()
    providerAbort=controller
    try{
      const result=await runKanataP7NativeAggregateLifeInsight({execute:nativeSession.execute,complete:offlineAggregateInsightCompletion,moduleId,signal:controller.signal,current})
      if(!current()||moduleId!==lifeModule.value)return
      weightInsight.value=result
    }finally{
      if(providerAbort===controller)providerAbort=undefined
      controller.abort()
    }
  })
}

async function fullReply(group=false,nativeFixture=false) {
  if(group?!canGroupReply.value:!canSyntheticReply.value)return
  const worldId=world.value,conversationId=conversation.value,sourceId=latestUserSource.value
  await perform(async current=>{
    const controller=new AbortController()
    providerAbort=controller
    try {
      const outcome=await (group?runKanataP7NativeGroupReply:runKanataP7NativeFullReply)({
        execute:nativeSession.execute,complete:offlineCompletion,
        ...(nativeFixture?{completeForPrepared:prepared=>createSignedNativeReplyFixtureCompletion({execute:nativeSession.execute,worldId,conversationId,ticket:prepared.ticket,current})}:{}),
        scope:{worldId,conversationId,sourceId},signal:controller.signal,current,
        beforeCommit:()=>{
          uncertain.value=true
          uncertainScope={worldId,conversationId}
          uncertainMessageId=null
          reviewed.value=false
        },
        // A full reply needs exact content readback, not ID-only reconciliation.
        // If interrupted, retain uncertainty without keeping response text on lock.
        onReceipt:()=>{},
      })
      if(!current())return
      messages.value=[...outcome.page.messages].reverse()
      if(!outcome.verified){
        status.value='完整回复结果未确认，请核对记录。'
        return
      }
      uncertain.value=false
      uncertainScope=null
      uncertainMessageId=null
      reviewed.value=false
      status.value=nativeFixture?'原生传输离线回复及用量已保存并读回。':group?'群聊离线模型回复及用量已保存并读回。':'完整上下文离线模型回复及用量已保存并读回。'
      await postReplyOrganizers(current,{worldId,conversationId,sourceId})
    }finally{
      if(providerAbort===controller)providerAbort=undefined
      controller.abort()
    }
  })
}

onMounted(() => {
  window.addEventListener('kanata-p7-native-chat-lifecycle', nativeLifecycleBoundary)
  stopActivity = observeKanataP7NativeChatActivity({ setForeground }, App)
})
onBeforeUnmount(() => {
  disposed = true
  if(cardImportBusy.value)void portableSettings.cancelCardImport({}).catch(()=>{})
  window.removeEventListener('kanata-p7-native-chat-lifecycle', nativeLifecycleBoundary)
  stopActivity?.()
  revokeNative()
  nativeSession.dispose()
})
</script>

<template>
  <section class="native-chat-rehearsal" data-test="p7-native-chat-rehearsal" :aria-busy="busy">
    <h2>彼方 · SQLite 原生会话验收</h2>
    <p role="status">{{ status }}</p>
    <p v-if="vaultStatus" data-test="p7-native-vault-status" role="status">{{ vaultStatus }}</p>
    <p v-if="cardImportStatus" data-test="p7-native-card-import-status" role="status">{{ cardImportStatus }}</p>
    <p v-if="portableStatus" data-test="p7-native-backup-status" role="status">{{ portableStatus }}</p>
    <p v-if="directoryUncertain" role="alert">上次目录写入结果未确认，重新解锁并核对实际世界、会话或配置，不会自动重试。 <button v-if="unlocked" data-test="p7-native-directory-review" :disabled="busy || (Boolean(groupPolicyUncertainScope) && !groupPolicyReviewed) || (Boolean(timingUncertainScope) && !timingReviewed) || (Boolean(activityUncertainScope) && !activityReviewed) || (Boolean(scheduleUncertainScope) && !scheduleReviewed) || (Boolean(policyUncertainScope) && !policyReviewed) || (Boolean(manualWindowPending) && !manualWindowReviewed) || (Boolean(eventReviewPending) && !eventReviewReviewed) || (Boolean(candidateReviewPending) && !candidateReviewReviewed)" @click="acknowledgeDirectory">已核对目录和配置</button></p>
    <p v-if="uncertain" role="alert">上次保存结果未确认，请先核对会话记录，勿重复提交。</p>
    <p v-if="memoryReviewUncertain" data-test="p7-native-memory-review-uncertain" role="alert">
      候选记忆处理结果未确认，请重新认证并返回相同世界、会话和角色核对，不会重复提交。
      <button v-if="unlocked && sameMemoryScope(memoryCandidateScope(),memoryReviewUncertain)" data-test="p7-native-memory-review-inspect" :disabled="busy" @click="inspectUncertainMemoryReview">核对上次候选处理</button>
      <template v-if="memoryReviewChecked && sameMemoryScope(memoryCandidateScope(),memoryReviewUncertain)">
        当前状态 {{ memoryReviewChecked.status }} · v{{ memoryReviewChecked.revision }} · {{ memoryReviewChecked.sourceCount }} 条来源
        <button data-test="p7-native-memory-review-ack" :disabled="busy" @click="acknowledgeMemoryReviewOutcome">已核对当前状态</button>
      </template>
    </p>

    <button
      v-if="unlocked" data-test="p7-native-due-foreground" type="button" :aria-pressed="dueEnabled"
      :disabled="busy || uncertain || directoryUncertain" @click="toggleDue"
    >
      {{ dueEnabled ? '停止跨会话前台验收' : '启动跨会话前台验收' }}
    </button>
    <button
      v-if="unlocked" data-test="p7-native-contact-foreground" type="button" :aria-pressed="contactEnabled"
      :disabled="busy || uncertain || directoryUncertain" @click="toggleContact"
    >
      {{ contactEnabled ? '停止主动联系前台验收' : '启动主动联系前台验收' }}
    </button>
    <button
      v-if="unlocked" data-test="p7-native-post-reply-organizer" type="button" :aria-pressed="postReplyOrganizerEnabled"
      :disabled="busy || uncertain || directoryUncertain" @click="togglePostReplyOrganizer"
    >
      {{ postReplyOrganizerEnabled ? '停止回复后自动整理验收' : '启动回复后自动整理验收' }}
    </button>
    <button
      v-if="unlocked" data-test="p7-native-social-foreground" type="button" :aria-pressed="socialEnabled"
      :disabled="busy || uncertain || directoryUncertain" @click="toggleSocial"
    >
      {{ socialEnabled ? '停止自主活动前台验收' : '启动自主活动前台验收' }}
    </button>
    <template v-if="!unlocked">
      <button v-if="recoveryState" data-test="p7-native-restore-recover" :disabled="busy || portableBusy || !foreground" @click="resolveRestore">恢复处理</button>
      <button v-else-if="rotationState" data-test="p7-native-rotation" :disabled="busy || portableBusy || !foreground" @click="rotatePassword">继续原生改密</button>
      <button v-else-if="legacyMigrationAvailable" data-test="p7-native-legacy-stage" :disabled="busy || portableBusy || !foreground" @click="runLegacyMigration(false)">原生认证封存迁移候选（验收）</button>
      <button v-else-if="legacyCandidatePresent" data-test="p7-native-legacy-publish" :disabled="busy || portableBusy || !foreground" @click="runLegacyMigration(true)">重新认证并确认迁移切换（验收）</button>
      <button v-else-if="legacyPublished" data-test="p7-native-legacy-activate" :disabled="busy || portableBusy || !foreground" @click="runLegacyMigration(false,true)">原生认证启用已迁移库（验收）</button>
      <button v-else-if="freshEnrollmentAvailable" data-test="p7-native-fresh-enroll" :disabled="busy || portableBusy || !foreground" @click="enrollFresh">创建本地 SQLite 库（验收）</button>
      <button v-else-if="freshEnrollmentSealed" data-test="p7-native-fresh-activate" :disabled="busy || portableBusy || !foreground" @click="activateFresh">原生认证启用空库（验收）</button>
      <button v-else-if="!ready" data-test="p7-native-chat-probe" :disabled="busy || portableBusy || !foreground" @click="retryProbe">重试检查</button>
      <button v-else data-test="p7-native-chat-unlock" :disabled="busy || portableBusy" @click="unlock">原生密码解锁</button>
      <button v-if="vaultReady && ready" data-test="p7-native-vault-editor" :disabled="busy || portableBusy || !foreground" @click="editVault(false)">新增密码记录（原生验收）</button>
      <button v-if="vaultReady && ready" data-test="p7-native-vault-manage" :disabled="busy || portableBusy || !foreground" @click="editVault(true)">管理已有密码记录（原生验收）</button>
      <button v-if="rotationReady && ready" data-test="p7-native-rotation" :disabled="busy || portableBusy || !foreground" @click="rotatePassword">修改主密码（验收）</button>
      <button v-if="portableAvailable && ready" data-test="p7-native-backup-export" :disabled="busy || portableBusy"
        @click="exportBackup">导出备份（验收）</button>
      <button v-if="portableAvailable && ready" data-test="p7-native-card-import" :disabled="busy || portableBusy || !foreground" @click="importNativeCard">导入角色卡（原生验收）</button>
      <button v-if="portableImportReady && ready" data-test="p7-native-backup-import" :disabled="busy || portableBusy"
        @click="importBackup">导入备份（验收）</button>
    </template>
    <template v-else>
      <button data-test="p7-native-chat-lock" @click="lock">锁定</button>
      <section aria-label="原生 SQLite 已记录 AI 用量">
        <button data-test="p7-native-usage-inspect" :disabled="busy" @click="inspectUsageTotals">核对已记录 AI 用量（只读）</button>
        <div v-if="usageRecorded" data-test="p7-native-usage-summary" :data-count="usageRecorded.total.count"
          :data-measured="usageRecorded.total.actualCount" :data-estimated="usageRecorded.total.estimatedCount"
          :data-pending="usageRecorded.total.pending" :data-installation-state="usageRecorded.installation?'available':'unavailable'">
          <p>当前角色数据库：{{ usageRecorded.total.count }} 次，成功 {{ usageRecorded.total.succeeded }}，失败 {{ usageRecorded.total.failed }}，未决 {{ usageRecorded.total.pending }}</p>
          <p>服务端 Token：{{ usageRecorded.total.actualInput }} / {{ usageRecorded.total.actualOutput }}；缺失估算：{{ usageRecorded.total.estimatedInput }} / {{ usageRecorded.total.estimatedOutput }}</p>
          <p>实际 Token 费用估算 {{ moneyRange(usageRecorded.total.actualCost) }}；缺失估算 {{ moneyRange(usageRecorded.total.estimatedCost) }}；未定价 {{ usageRecorded.total.unpriced }} 次，未决费用未知。</p>
          <p>价格快照：{{ usageRecorded.priceVersion }}，非供应商账单。</p>
          <ul><li v-for="row in usageRecorded.purposes" :key="row.purpose">{{ usageLabels[row.purpose] }}：{{ row.totals.count }} 次</li></ul>
          <section v-if="usageRecorded.installation" aria-label="本安装已记录非角色用量">
            <p>本安装非角色记录：{{ usageRecorded.installation.total.count }} 次（未决 {{ usageRecorded.installation.total.pending }} 次），旧历史未记录部分不会补算。</p>
            <ul><li v-for="row in usageRecorded.installation.sources" :key="row.source">{{ ({legacy:'旧入口',reminder:'提醒',connection:'连接测试'})[row.source] }}：{{ row.totals.count }} 次</li></ul>
          </section>
          <section v-if="usageRecorded.combined" aria-label="已记录全应用合计" data-test="p7-native-usage-combined" :data-count="usageRecorded.combined.count">
            <p>当前角色数据库 + 本安装非角色已记录：{{ usageRecorded.combined.count }} 次（未决 {{ usageRecorded.combined.pending }} 次）</p>
            <p>服务端 Token：{{ usageRecorded.combined.actualInput }} / {{ usageRecorded.combined.actualOutput }}；缺失估算：{{ usageRecorded.combined.estimatedInput }} / {{ usageRecorded.combined.estimatedOutput }}</p>
            <p>实际 Token 费用估算 {{ moneyRange(usageRecorded.combined.actualCost) }}；缺失估算 {{ moneyRange(usageRecorded.combined.estimatedCost) }}；未定价 {{ usageRecorded.combined.unpriced }} 次。</p>
          </section>
          <p v-else role="status">本安装非角色用量尚未通过当前原生会话核验或合计不可用，不显示全应用合计。</p>
        </div>
      </section>
      <section aria-label="生活模块角色绑定验收">
        <div role="group" aria-label="生活模块">
          <button v-for="[id,label] in lifeModules" :key="id" type="button" data-test="p7-native-life-module" :data-id="id"
            :aria-pressed="lifeModule===id" :disabled="busy" @click="chooseLifeModule(id)">{{ label }}</button>
        </div>
        <button data-test="p7-native-life-inspect" :disabled="busy" @click="inspectLifeBinding">核对角色与权限（只读）</button>
        <button v-if="ready&&isRoleReminderModule(lifeModule)" data-test="p7-native-life-reminder" :disabled="busy" @click="generateLifeReminder">生成角色安全提醒（离线验收）</button>
        <div v-if="lifeReminder" data-test="p7-native-life-reminder-result" :data-status="lifeReminder.status" :data-recorded="String(lifeReminder.recorded)">
          <p>{{ lifeReminder.body }}</p>
          <p>{{ lifeReminder.recorded?'角色离线模型及用量已核验，未发送实际通知。':'没有获得角色读取授权，保留普通默认提醒，未调用模型。' }}</p>
        </div>
        <button v-if="ready&&lifeModule==='weight'" data-test="p7-native-weight-insight" :disabled="busy" @click="generateWeightInsight">体重角色分析（离线验收）</button>
        <button v-if="ready&&(lifeModule==='mood'||lifeModule==='savings')" data-test="p7-native-additional-insight" :disabled="busy" @click="generateAdditionalLifeInsight">{{ lifeModule==='mood'?'心情':'储蓄' }}角色分析（离线验收）</button>
        <button v-if="ready&&(lifeModule==='schedule'||lifeModule==='todo')" data-test="p7-native-recurring-insight" :disabled="busy" @click="generateRecurringLifeInsight">{{ lifeModule==='schedule'?'日程':'待办' }}角色分析（离线验收）</button>
        <button v-if="ready&&(lifeModule==='home'||lifeModule==='reports')" data-test="p7-native-aggregate-insight" :disabled="busy" @click="generateAggregateLifeInsight">{{ lifeModule==='home'?'首页':'报告' }}角色综合分析（离线验收）</button>
        <div v-if="weightInsight" :data-test="lifeModule==='weight'?'p7-native-weight-insight-result':(lifeModule==='schedule'||lifeModule==='todo')?'p7-native-recurring-insight-result':(lifeModule==='home'||lifeModule==='reports')?'p7-native-aggregate-insight-result':'p7-native-additional-insight-result'" :data-status="weightInsight.status" :data-recorded="String(weightInsight.recorded)">
          <p>{{ weightInsight.body }}</p>
          <p>{{ weightInsight.recorded?'角色离线分析及用量已核验，未写入记忆或发送通知。':'没有获得所选生活模块角色读取授权，未调用模型。' }}</p>
        </div>
        <div v-if="lifeBinding" data-test="p7-native-life-binding" :data-status="lifeBinding.status"
          :data-world="lifeBinding.role?.worldId" :data-instance="lifeBinding.role?.instanceId"
          :data-source="lifeBinding.source" :data-revision="lifeBinding.bindingRevision">
          <p>{{ lifeBindingLabel }} · {{ lifeBinding.source==='module'?'模块设置':lifeBinding.source==='global'?'继承全局':'无绑定' }}</p>
          <p v-if="lifeBinding.role">{{ lifeBinding.role.name }} · 读取{{ lifeBinding.read?'允许':'拒绝' }} · 记忆{{ lifeBinding.remember?'允许':'拒绝' }} · 分享{{ lifeBinding.share?'允许':'拒绝' }}</p>
          <div v-if="ready" aria-label="原生角色设置">
            <button data-test="p7-native-role-inherit" :disabled="busy" @click="setLifeBinding('inherit')">继承全局</button>
            <button data-test="p7-native-role-none" :disabled="busy" @click="setLifeBinding('none')">不选择角色</button>
            <button data-test="p7-native-role-picker" :disabled="busy" @click="startLifeRolePicker">选择角色</button>
            <div v-if="lifeRolePicker">
              <button v-for="entry in worlds" :key="entry.id" data-test="p7-native-life-role-world" :data-id="entry.id" :aria-pressed="lifeRoleWorld===entry.id" :disabled="busy" @click="chooseLifeRoleWorld(entry.id)">{{ entry.title || entry.id }}</button>
              <button v-if="worldCursor" :disabled="busy" @click="moreWorlds">更多世界</button>
              <button v-for="entry in lifeRoleActors" :key="entry.id" data-test="p7-native-life-role-actor" :data-id="entry.id" :disabled="busy" @click="setLifeBinding('actor',entry.id)">{{ entry.title || entry.id }}</button>
              <button v-if="lifeRoleCursor" :disabled="busy" @click="moreLifeRoleActors">更多角色</button>
              <button :disabled="busy" @click="clearLifeRolePicker">取消</button>
            </div>
            <fieldset v-if="lifeGrantDraft" :disabled="busy">
              <label><input type="checkbox" v-model="lifeGrantDraft.read" data-test="p7-native-life-grant-read">读取资料</label>
              <label><input type="checkbox" v-model="lifeGrantDraft.remember" data-test="p7-native-life-grant-remember">记忆资料</label>
              <label><input type="checkbox" v-model="lifeGrantDraft.share" data-test="p7-native-life-grant-share">分享资料</label>
              <button data-test="p7-native-life-grant-save" :disabled="busy" @click="saveLifeGrant">保存角色授权</button>
            </fieldset>
          </div>
        </div>
      </section>
      <ul aria-label="世界列表">
        <li v-for="entry in worlds" :key="entry.id">
          <button data-test="p7-native-world" :data-id="entry.id" :disabled="busy"
            :aria-pressed="world === entry.id" @click="chooseWorld(entry.id)">{{ entry.title || entry.id }}</button>
        </li>
      </ul>
      <button v-if="worldCursor" :disabled="busy" @click="moreWorlds">更多世界</button>
      <ul v-if="world" aria-label="会话列表">
        <li v-for="entry in conversations" :key="entry.id">
          <button data-test="p7-native-conversation" :data-id="entry.id" :disabled="busy"
            :aria-pressed="conversation === entry.id" @click="chooseConversation(entry.id)">{{ entry.title || entry.id }}</button>
        </li>
      </ul>
      <button v-if="conversationCursor" :disabled="busy" @click="moreConversations">更多会话</button>
      <button v-if="freshLimited && presetAvailable && !worlds.length && !worldCursor" data-test="p7-native-preset-start"
        :disabled="busy || uncertain || directoryUncertain" @click="startPreset">
        初始化阿拜多斯五人预设（验收）
      </button>
      <div v-if="presetConfirm" data-test="p7-native-preset-confirmation" role="group" aria-label="确认首次初始化">
        <p>仅初始化已经认证且完全空白的 SQLite 库。不覆盖或清理历史资料，不调用模型。</p>
        <button data-test="p7-native-preset-confirm" :disabled="busy || uncertain || directoryUncertain" @click="confirmPreset">确认初始化五人预设</button>
        <button data-test="p7-native-preset-cancel" :disabled="busy" @click="presetConfirm=false">取消</button>
      </div>
      <button data-test="p7-native-world-create" :disabled="busy || uncertain || directoryUncertain" @click="startCreateWorld">创建空白世界</button>
      <button v-if="world" data-test="p7-native-world-rename" :disabled="busy || uncertain || directoryUncertain"
        @click="inspectTitle(true)">修改世界名称</button>
      <button v-if="conversation" data-test="p7-native-conversation-rename" :disabled="busy || uncertain || directoryUncertain"
        @click="inspectTitle(false)">修改会话名称</button>
      <button v-if="world && candidateReviewPending?.worldId===world" data-test="p7-native-candidate-review-outcome" :disabled="busy || uncertain" @click="reviewCandidateOutcome">核对上次候选确认</button>
      <p v-if="candidateReviewResult" data-test="p7-native-candidate-review-result" role="status" :data-status="candidateReviewResult.status">
        {{ candidateReviewResult.status==='confirmed'?'已核实候选确认为世界事实，并按规则重算效果。':'未找到这次候选确认的持久回执；不能认定成功或回滚，不自动重试。' }}
      </p>
      <button v-if="world && eventReviewPending?.worldId===world" data-test="p7-native-event-review-outcome" :disabled="busy || uncertain" @click="reviewEventOutcome">核对上次历史操作</button>
      <p v-if="eventReviewResult" data-test="p7-native-event-review-result" role="status" :data-status="eventReviewResult.status">
        {{ eventReviewResult.status==='confirmed'?'已核实历史操作成功。':'未找到这次操作的持久回执；不能认定成功或回滚，不会自动重试。' }}
        <span v-if="eventReviewResult.correction && eventReviewResult.status==='confirmed'">修正说明已保存为候选，尚未确认为事实。</span>
      </p>
      <button v-if="world && ready" data-test="p7-native-world-events" :disabled="busy || uncertain || directoryUncertain" @click="openWorldActivity()">世界动态</button>
      <section v-if="worldEvents" aria-label="当前世界动态" data-test="p7-native-world-events-panel" :data-mode="viewMode">
        <p>{{ viewMode==='god'?'上帝视角：仅供本人查看，不会把隐藏信息传给角色。':'普通视角：仅显示公开事件或本人参与的事件。' }}</p>
        <button v-if="viewMode==='ordinary'" data-test="p7-native-world-events-god" :disabled="busy || uncertain || directoryUncertain" @click="godConfirm=true">上帝视角</button>
        <div v-if="godConfirm" role="group" aria-label="确认查看隐藏事件">
          <p>确认后可查看本世界隐藏事件和符合条件的私密场景，不改变角色自身知情范围。</p>
          <button data-test="p7-native-world-events-god-confirm" :disabled="busy || directoryUncertain" @click="openWorldActivity('god')">确认查看</button>
          <button :disabled="busy" @click="godConfirm=false">取消</button>
        </div>
        <button v-if="viewMode==='god'" data-test="p7-native-world-events-ordinary" :disabled="busy || uncertain || directoryUncertain" @click="openWorldActivity()">返回普通视角</button>
        <p v-if="!worldEvents.entries.length">没有可见事件。</p>
        <article v-for="event in worldEvents.entries" :key="event.id" data-test="p7-native-world-event" :data-id="event.id">
          <p>{{ event.summary }}{{ event.truncated?'…':'' }}</p>
          <small>{{ event.status }} · {{ event.visibility }}</small>
          <button v-if="viewMode==='god' && event.privateScene" data-test="p7-native-activity-private-scene" :disabled="busy || uncertain || directoryUncertain" @click="inspectActivityEvent(event)">查看私密场景</button>
          <button v-if="viewMode==='god' && event.groupScene" data-test="p7-native-activity-group-link" :disabled="busy || uncertain || directoryUncertain" @click="inspectActivityEvent(event,true)">核验关联群聊</button>
          <button v-if="viewMode==='god' && event.status!=='revoked'" data-test="p7-native-event-review-start" :disabled="busy || uncertain || directoryUncertain" @click="startEventReview(event)">预览撤销</button>
          <button v-if="viewMode==='god' && event.status!=='revoked'" data-test="p7-native-event-correct-start" :disabled="busy || uncertain || directoryUncertain" @click="startEventReview(event,true)">修正事件说明</button>
          <button v-if="viewMode==='god' && event.status==='candidate'" data-test="p7-native-candidate-review-start" :disabled="busy || uncertain || directoryUncertain" @click="startCandidateReview(event)">预览确认候选</button>
        </article>
        <button v-if="worldEvents.before!==undefined" data-test="p7-native-world-events-more" :disabled="busy || uncertain || directoryUncertain" @click="openWorldActivity(viewMode,true)">更多事件</button>
        <div v-if="viewMode==='god' && activityDetail" data-test="p7-native-world-event-scene">
          <p v-for="entry in activityDetail.entries" :key="entry.id">{{ entry.senderName }}：{{ entry.content }}</p>
          <button @click="activityDetail=null">关闭场景</button>
        </div>
        <button v-if="viewMode==='god' && activityGroupLink" data-test="p7-native-world-event-enter-group" :disabled="busy || uncertain || directoryUncertain" @click="enterActivityGroup">进入已核验的群聊</button>
        <section v-if="viewMode==='god' && candidateReviewPage" data-test="p7-native-candidate-review-panel" aria-label="候选事件规则预览">
          <p>{{ candidateReviewPage.projection.summary }}</p>
          <p>类型 {{ candidateReviewPage.projection.kind }} · v{{ candidateReviewPage.projection.revision }}</p>
          <p v-if="candidateReviewPage.projection.action.location">目标地点：{{ candidateReviewPage.projection.action.location }}</p>
          <p v-if="candidateReviewPage.projection.action.instanceId">目标角色：{{ candidateReviewPage.projection.action.instanceId }}</p>
          <p v-if="candidateReviewPage.projection.action.relationshipId">目标关系：{{ candidateReviewPage.projection.action.relationshipId }}</p>
          <p>下列是本次规则操作；最终状态还由其他有效历史效果共同重算，不把当前值加减直接当作最终结果。</p>
          <ul><li v-for="effect in candidateReviewPage.projection.effects" :key="effect.targetId+effect.path">
            {{ effect.targetId }} · {{ effect.path }} · v{{ effect.targetRevision }} · 当前 {{ effect.current }} · {{ effect.operation==='increment'?'增量':'设置' }} {{ effect.value }}
          </li></ul>
          <p v-if="!candidateReviewPage.projection.effects.length">此候选没有自动状态效果。</p>
          <button v-if="!candidateReviewConfirm" data-test="p7-native-candidate-review-confirm-start" :disabled="busy || uncertain || directoryUncertain" @click="candidateReviewConfirm=true">核对并准备确认</button>
          <div v-if="candidateReviewConfirm" role="group" aria-label="确认候选为事实">
            <p>将当前版本候选确认为世界历史事实，按所列规则重算，保留更改前后的审计。仅在当前候选和目标仍与本次预览一致时提交。</p>
            <button data-test="p7-native-candidate-review-submit" :disabled="busy || uncertain || directoryUncertain" @click="submitCandidateReview">确认记入世界历史</button>
            <button :disabled="busy" @click="candidateReviewConfirm=false">返回预览</button>
          </div>
          <button data-test="p7-native-candidate-review-cancel" :disabled="busy" @click="cancelCandidateReview">取消候选确认</button>
        </section>
        <section v-if="viewMode==='god' && eventReviewPage" aria-label="历史影响预览" data-test="p7-native-event-review-panel"
          :data-reviewed="eventReviewPage.reviewedCount" :data-more="eventReviewPage.more">
          <p>明确撤销 {{ eventReviewPage.revokeCount }} 条事件；推断后续 {{ eventReviewPage.uncertainCount }} 条。已查看 {{ eventReviewPage.reviewedCount }} / {{ eventReviewPage.revokeCount+eventReviewPage.uncertainCount }}。</p>
          <p>确定影响：{{ eventReviewPage.impact.revokeMemories }} 条记忆标为过期，{{ eventReviewPage.impact.revokeRelationships }} 条关系重算。</p>
          <p v-if="eventReviewPage.uncertainCount">若将推断后续标为待复核，另外影响 {{ eventReviewPage.impact.additionalReviewMemories }} 条记忆、{{ eventReviewPage.impact.additionalReviewRelationships }} 条关系。</p>
          <ul><li v-for="row in eventReviewPage.entries" :key="row.id">{{ row.id }} · v{{ row.revision }} · {{ row.disposition==='revoke'?'撤销':'待决定' }} · {{ row.effectCount }} 项效果</li></ul>
          <button v-if="eventReviewPage.more" data-test="p7-native-event-review-more" :disabled="busy || directoryUncertain" @click="moreEventReview">下一页影响范围</button>
          <fieldset v-if="eventReviewPage.uncertainCount" :disabled="busy || eventReviewConfirm">
            <legend>如何处理不明确后续</legend>
            <label><input v-model="eventReviewDecision" data-test="p7-native-event-review-keep" type="radio" value="keep-independent" /> 保留独立效果</label>
            <label><input v-model="eventReviewDecision" data-test="p7-native-event-review-mark" type="radio" value="mark-needs-review" /> 标为待复核</label>
          </fieldset>
          <label v-if="eventReviewCorrection">修正后的说明（只保存候选）<textarea v-model="eventReviewSummary" data-test="p7-native-event-review-summary" maxlength="2000" :disabled="busy || eventReviewConfirm"></textarea></label>
          <button v-if="!eventReviewConfirm" data-test="p7-native-event-review-confirm-start" :disabled="busy || directoryUncertain || !validEventReview" @click="eventReviewConfirm=true">核对并确认范围</button>
          <div v-if="eventReviewConfirm" role="group" aria-label="确认历史修正或撤销">
            <p>将按此版本及因果范围撤销，并重新计算有效效果，保留历史审计。{{ eventReviewCorrection?'新说明仅保存为候选。':'' }}</p>
            <button data-test="p7-native-event-review-submit" :disabled="busy || directoryUncertain || !validEventReview" @click="submitEventReview">确认提交</button>
            <button :disabled="busy" @click="eventReviewConfirm=false">返回预览</button>
          </div>
          <button data-test="p7-native-event-review-cancel" :disabled="busy" @click="cancelEventReview">取消历史操作</button>
        </section>
      </section>
      <section v-if="world && ready && conversation && activityProjection?.world.worldId===world && activityProjection?.actor" aria-label="原生候选记忆">
        <button data-test="p7-native-memory-candidates" :disabled="busy || uncertain || directoryUncertain || Boolean(memoryReviewUncertain)" @click="loadMemoryCandidates()">查看当前角色候选记忆</button>
        <section v-if="memoryCandidatePage" data-test="p7-native-memory-candidate-list" aria-label="当前角色候选记忆">
          <p v-if="!memoryCandidatePage.entries.length">这页没有可管理的候选记忆。</p>
          <ul>
            <li v-for="entry in memoryCandidatePage.entries" :key="entry.id">
              <button data-test="p7-native-memory-candidate" :data-id="entry.id" :disabled="busy || directoryUncertain" @click="previewMemoryCandidate(entry)">{{ entry.key }} · {{ entry.sourceCount }} 条来源</button>
            </li>
          </ul>
          <button v-if="memoryCandidatePage.cursor" data-test="p7-native-memory-candidates-next" :disabled="busy || directoryUncertain" @click="loadMemoryCandidates(true)">下一页候选</button>
        </section>
        <section v-if="memoryReviewPage" data-test="p7-native-memory-review" aria-label="候选记忆与冲突核对">
          <p>{{ memoryReviewPage.root.key }} · v{{ memoryReviewPage.revision }} · {{ memoryReviewPage.root.sourceCount }} 条来源</p>
          <p data-test="p7-native-memory-review-content">{{ memoryReviewPage.root.content }}</p>
          <p>未解决关联 {{ memoryReviewPage.conflictCount }} 条；已查看 {{ memoryReviewPage.reviewedCount }} 条。采用将按核对版本处理冲突，原始消息不会被删除。</p>
          <ul><li v-for="item in memoryReviewPage.entries" :key="item.id">{{ item.id }} · {{ item.status }} · v{{ item.revision }}{{ item.resolved?' · 已处理':'' }}</li></ul>
          <button v-if="memoryReviewPage.more" data-test="p7-native-memory-review-next" :disabled="busy || directoryUncertain" @click="nextMemoryConflictPage">下一页冲突</button>
          <template v-else-if="!memoryReviewDecision">
            <button data-test="p7-native-memory-adopt" :disabled="busy || directoryUncertain" @click="chooseMemoryDecision('adopt')">采用候选</button>
            <button data-test="p7-native-memory-dismiss" :disabled="busy || directoryUncertain" @click="chooseMemoryDecision('dismiss')">舍弃候选</button>
          </template>
          <div v-if="memoryReviewDecision" role="group" aria-label="确认候选记忆处理">
            <p>{{ memoryReviewDecision==='adopt'?'确认采用候选，并按已核对冲突收敛。':'确认舍弃这条候选内容，保留原始消息和来源。' }}</p>
            <button data-test="p7-native-memory-review-confirm" :disabled="busy || directoryUncertain" @click="confirmMemoryCandidate">确认处理</button>
            <button :disabled="busy" @click="memoryReviewDecision=null">返回核对</button>
          </div>
          <button data-test="p7-native-memory-review-cancel" :disabled="busy" @click="cancelMemoryCandidate">取消核对</button>
        </section>
      </section>
      <section v-if="world && ready" aria-label="原生整理封闭验收">
        <p>仅专用签名验收：使用真实 SQLite 和离线合成模型，不访问外部供应商。主动联系按真实时间和开关检查。</p>
        <button data-test="p7-native-actual-contact" :disabled="busy || uncertain || directoryUncertain" @click="runActualOrganizer('contact')">检查主动联系</button>
        <template v-if="conversation && activityProjection?.world.worldId===world && activityProjection?.actor">
          <button data-test="p7-native-actual-summary" :disabled="busy || uncertain || directoryUncertain" @click="runActualOrganizer('summary')">整理当前角色摘要</button>
          <button data-test="p7-native-actual-memory" :disabled="busy || uncertain || directoryUncertain" @click="runActualOrganizer('memory')">检查当前角色候选记忆</button>
        </template>
      </section>
      <button v-if="world && ready" data-test="p7-native-activity-controls" :disabled="busy || uncertain || (directoryUncertain && activityUncertainScope?.command.worldId!==world)" @click="openActivityControls()">世界与角色活动开关</button>
      <section v-if="activityProjection && activityDraft" aria-label="自主活动开关" data-test="p7-native-activity-editor" :data-world-revision="activityProjection.world.worldRevision" :data-actor-id="activityProjection.actor?.id" :data-watermark="activityProjection.world.lastSimulatedAt">
        <p>三个世界开关相互独立；角色开关只影响当前世界的所选角色。本验收入口只保存配置，不调用模型或发送系统通知。</p>
        <button data-test="p7-native-activity-world" :disabled="busy || directoryUncertain" @click="openActivityControls()">世界设置</button>
        <ul>
          <li v-for="entry in activityActors" :key="entry.id">
            <button data-test="p7-native-activity-actor" :data-id="entry.id" :aria-pressed="activityProjection.actor?.id===entry.id" :disabled="busy || directoryUncertain" @click="openActivityControls(entry.id)">{{ entry.title || entry.id }}</button>
          </li>
        </ul>
        <button v-if="activityCursor" :disabled="busy || directoryUncertain" @click="moreActivityActors">更多角色</button>
        <label><input v-model="activityDraft.autonomyEnabled" data-test="p7-native-activity-autonomy" type="checkbox" :disabled="busy || directoryUncertain" /> {{ activityProjection.actor?'允许该角色自主活动':'自主世界发展' }}</label>
        <label><input v-model="activityDraft.proactiveEnabled" data-test="p7-native-activity-proactive" type="checkbox" :disabled="busy || directoryUncertain" /> {{ activityProjection.actor?'允许该角色主动联系':'角色主动联系' }}</label>
        <label v-if="!activityProjection.actor"><input v-model="activityDraft.notificationsEnabled" data-test="p7-native-activity-notifications" type="checkbox" :disabled="busy || directoryUncertain" /> 本地通知</label>
        <button data-test="p7-native-activity-save" :disabled="busy || uncertain || directoryUncertain || !activityDraftChanged" @click="saveActivityControls">确认保存开关</button>
        <button data-test="p7-native-activity-close" :disabled="busy || directoryUncertain" @click="clearActivityEditor">取消或关闭</button>
      </section>
      <button v-if="world && manualWindowPending?.worldId===world" data-test="p7-native-manual-window-review" :disabled="busy || uncertain" @click="reviewManualWindows">核对上次规则补算</button>
      <section v-if="activityProjection && !activityProjection.actor" aria-label="手动规则补算">
        <button data-test="p7-native-manual-window-start" :disabled="busy || uncertain || directoryUncertain || !activityProjection.world.autonomyEnabled" @click="startManualWindow">现在有限补算</button>
        <div v-if="manualWindowConfirm">
          <p>只补算当前世界最多六个已结束的半小时窗口；每个窗口单独保存。按现有虚拟日程生成规则移动或休息事件，不调用模型、生成对话、发送通知或伪造离线实时执行。</p>
          <button data-test="p7-native-manual-window-confirm" :disabled="busy || uncertain || directoryUncertain" @click="confirmManualWindows">确认有限补算</button>
          <button data-test="p7-native-manual-window-cancel" :disabled="busy" @click="manualWindowConfirm=false">取消</button>
        </div>
        <div v-if="manualWindowResult" data-test="p7-native-manual-window-result" :data-windows="manualWindowResult.windows" :data-events="manualWindowResult.events" :data-watermark="manualWindowResult.watermark" :data-skipped-ms="manualWindowResult.skippedMs">
          <p>已确认窗口 {{ manualWindowResult.windows }}，规则事件 {{ manualWindowResult.events }}；略过旧时间 {{ Math.round(manualWindowResult.skippedMs/60000) }} 分钟。</p>
          <p v-if="manualWindowResult.uncertain">最后一次回执未确认；已确认水位 {{ manualWindowResult.lastConfirmed }}，当前真实水位 {{ manualWindowResult.watermark }}。</p>
          <p v-else-if="manualWindowResult.more">本次达到六窗口上限；如需继续，请重新确认。</p>
        </div>
      </section>
      <button v-if="world && policyUncertainScope?.worldId===world" data-test="p7-native-policy-review" :disabled="busy || uncertain" @click="openWorldPolicy">核对上次世界活动策略</button>
      <section v-if="activityProjection && !activityProjection.actor" aria-label="世界自主活动策略">
        <button data-test="p7-native-policy-open" :disabled="busy || uncertain || directoryUncertain" @click="openWorldPolicy">读取世界活动策略</button>
        <div v-if="worldPolicy && policyDraft" data-test="p7-native-policy-editor" :data-world-revision="worldPolicy.world.worldRevision" :data-policy-revision="worldPolicy.policyRevision">
          <p>世界策略独立保存，不重写角色开关与虚拟日程。本入口不执行自主对话或发送通知。</p>
          <label>每日自主交流上限（0–4） <input v-model.number="policyDraft.dailyDialogueLimit" data-test="p7-native-policy-daily" type="number" min="0" max="4" step="1" :disabled="busy || directoryUncertain" /></label>
          <label>离线补算上限小时（1–24） <input v-model.number="policyDraft.maxCatchUpHours" data-test="p7-native-policy-catchup" type="number" min="1" max="24" step="1" :disabled="busy || directoryUncertain" /></label>
          <label>自主活动自由度
            <button v-for="opt in [['strict','严格'],['standard','标准'],['free','自由'],['unrestricted','充分自由']]" :key="opt[0]" data-test="p7-native-policy-freedom" :data-value="opt[0]" :aria-pressed="policyDraft.freedom===opt[0]" :disabled="busy || directoryUncertain" @click="policyDraft.freedom=opt[0]">{{ opt[1] }}</button>
          </label>
          <label>安静时段开始分钟 <input v-model.number="policyDraft.quietStartMinute" data-test="p7-native-policy-quiet-start" type="number" min="0" max="1439" step="1" :disabled="busy || directoryUncertain" /></label>
          <label>安静时段结束分钟 <input v-model.number="policyDraft.quietEndMinute" data-test="p7-native-policy-quiet-end" type="number" min="0" max="1439" step="1" :disabled="busy || directoryUncertain" /></label>
          <p>0 为 00:00，1320 为 22:00，允许跨午夜的安静时段。</p>
          <label>自主角色交流渠道
            <button v-for="opt in [['private','独立角色会话'],['group','现有群聊']]" :key="opt[0]" data-test="p7-native-policy-channel" :data-value="opt[0]" :aria-pressed="policyDraft.socialChannel===opt[0]" :disabled="busy || directoryUncertain" @click="policyDraft.socialChannel=opt[0]">{{ opt[1] }}</button>
          </label>
          <button data-test="p7-native-policy-save" :disabled="busy || uncertain || directoryUncertain || !validPolicyDraft || !policyChanged" @click="saveWorldPolicy">确认保存策略</button>
          <button data-test="p7-native-policy-cancel" :disabled="busy || directoryUncertain" @click="clearWorldPolicy">取消或关闭</button>
        </div>
      </section>
      <button v-if="world && scheduleUncertainScope?.command.worldId===world" data-test="p7-native-schedule-review" :disabled="busy || uncertain" @click="reviewActorSchedule">核对上次虚拟日程操作</button>
      <section v-if="activityProjection?.actor" aria-label="当前角色虚拟日程">
        <button data-test="p7-native-schedule-list" :disabled="busy || uncertain || directoryUncertain" @click="readActorSchedules">读取角色虚拟日程</button>
        <div v-if="schedulePage" data-test="p7-native-schedule-editor" :data-world-revision="schedulePage.worldRevision" :data-actor-id="schedulePage.actorId">
          <p>仅编辑当前世界的选定角色。日程决定新回复是否需要等待，不补发旧消息或调用模型。</p>
          <p v-if="!schedulePage.entries.length">尚无虚拟日程。</p>
          <p v-if="directoryUncertain && scheduleReviewItem" data-test="p7-native-schedule-reviewed-item">
            上次目标日程：{{ scheduleReviewItem.present ? scheduleReviewItem.item.activity + ' · ' + scheduleReviewItem.item.location + ' · ' + formatScheduleMinute(scheduleReviewItem.item.startMinute) + '–' + formatScheduleMinute(scheduleReviewItem.item.endMinute) : '当前不存在' }}
          </p>
          <ul>
            <li v-for="entry in schedulePage.entries" :key="entry.id" data-test="p7-native-schedule-row" :data-id="entry.id" :data-revision="entry.revision">
              {{ entry.activity }} · {{ entry.location }} · 周{{ scheduleDayLabel(entry.daysMask) }} {{ formatScheduleMinute(entry.startMinute) }}–{{ formatScheduleMinute(entry.endMinute) }}
              <button data-test="p7-native-schedule-edit" :disabled="busy || directoryUncertain" @click="startSchedule(entry)">编辑</button>
              <button data-test="p7-native-schedule-remove" :disabled="busy || directoryUncertain" @click="confirmScheduleDelete(entry)">删除</button>
            </li>
          </ul>
          <button v-if="schedulePage.cursor" data-test="p7-native-schedule-more" :disabled="busy || (directoryUncertain && !scheduleUncertainScope)" @click="moreActorSchedules">更多日程</button>
          <button data-test="p7-native-schedule-new" :disabled="busy || directoryUncertain" @click="startSchedule()">新增日程</button>
          <div v-if="scheduleDraft" aria-label="编辑角色虚拟日程">
            <div>
              重复日：
              <button v-for="(day,index) in scheduleDays" :key="day" data-test="p7-native-schedule-day" :data-day="index+1" :aria-pressed="Boolean(scheduleDraft.daysMask & (1<<index))" :disabled="busy || directoryUncertain" @click="toggleScheduleDay(index)">周{{ day }}</button>
            </div>
            <label>虚拟地点 <input v-model="scheduleDraft.location" data-test="p7-native-schedule-location" maxlength="200" :disabled="busy || directoryUncertain" /></label>
            <label>活动内容 <input v-model="scheduleDraft.activity" data-test="p7-native-schedule-activity" maxlength="200" :disabled="busy || directoryUncertain" /></label>
            <label>开始分钟 <input v-model.number="scheduleDraft.startMinute" data-test="p7-native-schedule-start" type="number" min="0" max="1439" step="1" :disabled="busy || directoryUncertain" /></label>
            <label>结束分钟 <input v-model.number="scheduleDraft.endMinute" data-test="p7-native-schedule-end" type="number" min="1" max="1440" step="1" :disabled="busy || directoryUncertain" /></label>
            <p>0 为 00:00，1440 为 24:00；开始必须早于结束，同一角色同日时段不得重叠。</p>
            <p v-if="localScheduleConflict" role="alert">与当前已读取的角色日程重叠，请调整时段。</p>
            <label><input v-model="scheduleDraft.resting" data-test="p7-native-schedule-resting" type="checkbox" :disabled="busy || directoryUncertain" /> 休息活动</label>
            <button data-test="p7-native-schedule-save" :disabled="busy || directoryUncertain || !validScheduleDraft" @click="saveActorSchedule()">确认保存日程</button>
            <button data-test="p7-native-schedule-cancel" :disabled="busy || directoryUncertain" @click="scheduleDraft=null">取消</button>
          </div>
          <div v-if="scheduleDelete" aria-label="确认删除角色日程">
            <p>确认删除这条日程：{{ scheduleDelete.activity }}？不会删除聊天或其他角色日程。</p>
            <button data-test="p7-native-schedule-delete-confirm" :disabled="busy || directoryUncertain" @click="saveActorSchedule(true)">确认删除日程</button>
            <button data-test="p7-native-schedule-delete-cancel" :disabled="busy || directoryUncertain" @click="scheduleDelete=null">取消</button>
          </div>
        </div>
      </section>
      <button v-if="world" data-test="p7-native-card-picker" :disabled="busy || uncertain || directoryUncertain" @click="openCardPicker">从全局库加入角色</button>
      <div v-if="cardPicker" aria-label="全局角色卡列表">
        <p>选择当前版本的角色卡，新世界不会继承其他世界的对话或记忆。</p>
        <p v-if="!cards.length">暂无可用角色卡</p>
        <ul>
          <li v-for="row in cards" :key="row.id">
            <button data-test="p7-native-card" :data-id="row.id" :data-version="row.versionId" :aria-pressed="selectedCard?.id===row.id"
              :disabled="busy" @click="selectCard(row)">{{ row.title }}</button>
          </li>
        </ul>
        <button v-if="cardCursor" :disabled="busy" @click="moreCards">更多角色卡</button>
        <button data-test="p7-native-card-confirm" :disabled="busy || !selectedCard || directoryUncertain"
          @click="attachSelectedCard">确认加入并创建私聊</button>
        <button :disabled="busy" @click="clearCardPicker">取消</button>
      </div>
      <button v-if="world" data-test="p7-native-group-picker" :disabled="busy || uncertain || directoryUncertain" @click="openGroupPicker">创建群聊</button>
      <div v-if="groupPicker" aria-label="当前世界角色">
        <label>群聊名称 <input v-model="groupTitle" data-test="p7-native-group-title" maxlength="200" :disabled="busy" /></label>
        <p>至少选择两名当前世界的角色。</p>
        <ul><li v-for="actor in actors" :key="actor.id">
          <button data-test="p7-native-group-actor" :data-id="actor.id" :aria-pressed="groupActors.includes(actor.id)" :disabled="busy" @click="toggleActor(actor.id)">{{ actor.title }}</button>
        </li></ul>
        <button v-if="actorCursor" :disabled="busy" @click="moreActors">更多当前世界角色</button>
        <button data-test="p7-native-group-confirm" :disabled="busy || !groupTitle.trim() || groupActors.length<2 || directoryUncertain" @click="createSelectedGroup">确认创建群聊</button>
        <button :disabled="busy" @click="clearGroupPicker">取消</button>
      </div>
      <div v-if="titleEdit">
        <label>新名称 <input v-model="titleDraft" data-test="p7-native-title-input" maxlength="200" :disabled="busy" /></label>
        <button data-test="p7-native-title-save" :disabled="busy || !titleDraft.trim() || titleDraft===titleEdit.original"
          @click="saveTitle">{{ titleEdit.create ? '确认创建' : '保存名称' }}</button>
        <button :disabled="busy" @click="clearTitleEdit">取消</button>
      </div>
      <template v-if="conversation">
        <section v-if="conversationKind==='group'" aria-label="群聊发言限额">
          <button data-test="p7-native-group-limits" :disabled="busy || uncertain" @click="inspectGroupLimits">读取群聊发言限额</button>
          <div v-if="groupLimits" data-test="p7-native-group-limits-editor" :data-revision="groupLimits.revision" :data-speakers="groupLimits.maxSpeakers" :data-messages="groupLimits.maxMessages">
            <label>每轮最多角色数 <input v-model.number="groupLimitSpeakers" data-test="p7-native-group-limits-speakers" type="number" min="1" max="8" step="1" :disabled="busy" /></label>
            <label>每轮最多回复数 <input v-model.number="groupLimitMessages" data-test="p7-native-group-limits-messages" type="number" min="1" max="32" step="1" :disabled="busy" /></label>
            <button data-test="p7-native-group-limits-save" :disabled="busy || uncertain || directoryUncertain || !validGroupLimitDraft || (groupLimits.maxSpeakers===groupLimitSpeakers && groupLimits.maxMessages===groupLimitMessages)" @click="saveGroupLimits">保存限额</button>
            <button :disabled="busy" @click="clearGroupLimits">关闭</button>
          </div>
        </section>
        <ol aria-label="最近消息" data-test="p7-native-messages">
          <li v-for="row in messages" :key="row.id" :data-id="row.id">{{ row.text }}</li>
        </ol>
        <div v-if="ready" aria-label="修订历史记录">
          <template v-for="row in messages" :key="row.id">
            <button v-if="row.role==='user' && !row.truncated && row.text.length<=4000 && row.text!=='（已删除的原始记录）'"
              data-test="p7-native-message-edit" :data-id="row.id" :disabled="busy || uncertain || directoryUncertain"
              @click="inspectMessage(row)">修订：{{ row.text.slice(0,48) }}</button>
          </template>
          <div v-if="messageEdit">
            <label>修订正文 <textarea v-model="messageDraft" data-test="p7-native-message-edit-text" maxlength="4000" :disabled="busy" /></label>
            <button data-test="p7-native-message-edit-save" :disabled="busy || !messageDraft.trim() || messageDraft===messageEdit.content"
              @click="saveMessageRevision(false)">确认修订</button>
            <button data-test="p7-native-message-delete" :disabled="busy" @click="saveMessageRevision(true)">确认删除这条记录</button>
            <button :disabled="busy" @click="clearMessageEdit">取消</button>
          </div>
        </div>
        <label>消息 <textarea v-model="draft" data-test="p7-native-draft" maxlength="4000" :disabled="busy || uncertain" /></label>
        <button data-test="p7-native-save" :disabled="!canSave" @click="save">保存消息</button>
        <div v-if="['private','group'].includes(conversationKind) && ready" aria-label="离线延迟回复">
          <div role="group" aria-label="等待时间">
            <button v-for="ms in [5000,10000,30000]" :key="ms" type="button" data-test="p7-native-deferred-delay"
              :data-id="String(ms)" :aria-pressed="deferredDelay===ms" :disabled="busy || uncertain"
              @click="deferredDelay=ms">
              {{ ms/1000 }} 秒
            </button>
          </div>
          <button data-test="p7-native-deferred-save" :disabled="!canDefer" @click="saveDeferred(false)">保存并等待离线回复（验收）</button>
          <button data-test="p7-native-configured-send" :disabled="!canDefer" @click="saveDeferred(true)">按活动设置发送离线回复（验收）</button>
          <button data-test="p7-native-reply-timing" :disabled="busy || uncertain || (directoryUncertain && !(timingUncertainScope?.worldId===world && timingUncertainScope?.conversationId===conversation))" @click="inspectReplyTiming">活动等待设置</button>
          <div v-if="replyTiming" data-test="p7-native-reply-timing-editor" :data-revision="replyTiming.revision">
            <label><input v-model="timingEnabled" data-test="p7-native-reply-timing-enabled" type="checkbox" :disabled="busy" />根据角色活动等待</label>
            <label>活动等待毫秒 <input v-model.number="timingWait" data-test="p7-native-reply-timing-wait" type="number" min="1000" max="30000" step="1" :aria-invalid="!validTimingWait" :disabled="busy" /></label>
            <p v-if="timingError" role="alert">{{ timingError }}</p>
            <button data-test="p7-native-reply-timing-save" :disabled="busy || uncertain || directoryUncertain" @click="saveReplyTiming">保存活动等待</button>
            <button :disabled="busy" @click="clearReplyTiming">关闭</button>
          </div>
          <p v-if="scopedDeferred && scopedDeferred.status!=='none'" data-test="p7-native-deferred-state" :data-state="scopedDeferred.status">
            {{ {pending:'已保存，正在等待',running:'已有执行记录；不会重复调用',succeeded:'回复任务已完成',failed:'回复任务未完成；不会自动重试',cancelled:'等待任务已取消'}[scopedDeferred.status] }}
          </p>
          <button v-if="scopedDeferred?.status==='pending'" data-test="p7-native-deferred-now"
            :disabled="busy || uncertain || directoryUncertain || scopedDeferred.sourceId!==latestUserSource"
            @click="completeDeferred(scopedDeferred,true)">立即回复最近一轮</button>
          <button v-if="scopedDeferred?.status==='pending'" data-test="p7-native-deferred-cancel" :disabled="busy || uncertain || directoryUncertain" @click="cancelDeferred">取消等待回复</button>
        </div>
        <p v-if="conversationKind==='group'" data-test="p7-native-group-reply-note">群聊多角色回复仅原生会话离线验收可用。</p>
        <button v-if="conversationKind==='private'" data-test="p7-native-synthetic-reply" :disabled="!canSyntheticReply" @click="syntheticReply">单角色合成回复（验收）</button>
        <button v-if="conversationKind==='private'" data-test="p7-native-full-reply" :disabled="!canSyntheticReply" @click="fullReply(false)">完整上下文离线回复（验收）</button>
        <button v-if="conversationKind==='group' && ready" data-test="p7-native-group-full-reply" :disabled="!canGroupReply" @click="fullReply(true)">群聊完整上下文离线回复（验收）</button>
        <button v-if="conversationKind==='private' && freshLimited" data-test="p7-native-provider-fixture" :disabled="!canSyntheticReply" @click="fullReply(false,true)">原生传输离线专项（验收）</button>
        <button v-if="conversationKind==='group' && freshLimited" data-test="p7-native-group-provider-fixture" :disabled="!canGroupReply" @click="fullReply(true,true)">群聊原生传输离线专项（验收）</button>
        <button v-if="uncertain" :disabled="busy" @click="chooseConversation(conversation)">核对记录</button>
        <button v-if="uncertain && reviewed && uncertainScope?.worldId === world && uncertainScope?.conversationId === conversation"
          :disabled="busy" @click="acknowledgeReview">确认已核对，不重发上一条</button>
      </template>
    </template>
  </section>
</template>

<style scoped>
.native-chat-rehearsal { padding: 1.25rem; max-width: 44rem; margin: auto; }
.native-chat-rehearsal button { margin: .25rem; padding: .5rem .8rem; }
.native-chat-rehearsal textarea { display: block; width: 100%; min-height: 5rem; }
.native-chat-rehearsal li { overflow-wrap: anywhere; white-space: pre-wrap; margin: .3rem 0; }
</style>
