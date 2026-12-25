// @ts-check
// Local installation accounting for requests which have no role/world owner
// (connection checks, reminder personalization and legacy transport). This
// lives outside the protected Kanata dataset; no invented role, no prompt,
// credential, URL, response, error body or user data is stored. Android uses
// the existing native commit-backed preference fence. Historical unrecorded
// calls and other installations cannot be reconstructed.
import {Capacitor} from '@capacitor/core'
import {createPreferenceRepository} from '../platform/storage/preferenceRepository.js'
import {preferenceStorage} from '../platform/storage/preferences.js'
import {isNativeDurableWriterAvailable} from '../platform/storage/nativeDurableWriter.js'
import {STORAGE_KEYS} from '../platform/storage/keys.js'
import {restoreState} from '../platform/storage/restoreState.js'
import {createKanataUsageTotals,KANATA_PRICE_GROUPS,KANATA_PRICE_VERSION} from '../features/chat/domain/kanataUsage.js'

export const INSTALLATION_USAGE_SOURCES=Object.freeze(['legacy','reminder','connection'])
/** @typedef {'legacy'|'reminder'|'connection'} Source */
/** @typedef {'flash'|'pro'|'unpriced'} Tier */
/** @typedef {'succeeded'|'failed'} Terminal */
/** @typedef {{promptTokens:number,completionTokens:number,cacheHitTokens:number|null}} Usage */
/** @typedef {{source:Source,model:string,officialProvider:boolean,startedAt:number,transport:'stream'|'json',estimatedInputTokens:number}} Begin */
/** @typedef {{sequence:number,nonce:string}} Receipt */
/** @typedef {Begin & Receipt} Pending */
/** @typedef {{source:Source,status:Terminal,tier:Tier,measured:boolean,count:number,input:number,output:number,cacheHits:number|null}} Group */
/** @typedef {{version:1,priceVersion:string,sequence:number,pending:Pending[],groups:Group[]}} Ledger */
/** @typedef {{status:Terminal,finishedAt:number,estimatedOutputTokens:number,usage:Usage|null}} Finish */

const MAX_PENDING=512,MAX_GROUPS=72,MAX_SERIALIZED=512000
/** @param {unknown} ok */
function need(ok){if(!ok)throw Object.assign(Error('AI_USAGE_LEDGER_INVALID'),{code:'AI_USAGE_LEDGER_INVALID'})}
/** @param {unknown} n @returns {n is number} */
function integer(n){return typeof n==='number'&&Number.isSafeInteger(n)&&n>=0}
/** @param {unknown} value @param {string} keys */
function exact(value,keys){return Boolean(value&&typeof value==='object'&&!Array.isArray(value)&&Object.keys(value).sort().join(',')===keys)}
/** @param {number} a @param {number} b */
function add(a,b){need(integer(a)&&integer(b));const result=a+b;need(integer(result));return result}
/** @param {Begin} input */
function validateBegin(input){
  need(exact(input,'estimatedInputTokens,model,officialProvider,source,startedAt,transport')
    &&INSTALLATION_USAGE_SOURCES.includes(input.source)&&typeof input.model==='string'&&/^[a-zA-Z0-9._:/-]{1,100}$/.test(input.model)
    &&typeof input.officialProvider==='boolean'&&integer(input.startedAt)&&integer(input.estimatedInputTokens)
    &&['stream','json'].includes(input.transport))
}
/** @param {Finish} input */
function validateFinish(input){
  need(exact(input,'estimatedOutputTokens,finishedAt,status,usage')&&['succeeded','failed'].includes(input.status)
    &&integer(input.finishedAt)&&integer(input.estimatedOutputTokens))
  if(input.usage!==null)need(exact(input.usage,'cacheHitTokens,completionTokens,promptTokens')
    &&integer(input.usage.promptTokens)&&integer(input.usage.completionTokens)
    &&(input.usage.cacheHitTokens===null||integer(input.usage.cacheHitTokens)&&input.usage.cacheHitTokens<=input.usage.promptTokens))
}
/** @param {Begin} input @returns {Tier} */
function tier(input){
  if(input.officialProvider){if(KANATA_PRICE_GROUPS.flash.models.includes(input.model))return 'flash'
    if(KANATA_PRICE_GROUPS.pro.models.includes(input.model))return 'pro'}
  return 'unpriced'
}
/** @param {Group} group */
function groupKey(group){return [group.source,group.status,group.tier,group.measured,group.cacheHits!==null].join(':')}
/** @param {Ledger} state */
function validateLedger(state){
  need(exact(state,'groups,pending,priceVersion,sequence,version')&&state.version===1&&state.priceVersion===KANATA_PRICE_VERSION
    &&integer(state.sequence)&&Array.isArray(state.pending)&&state.pending.length<=MAX_PENDING
    &&Array.isArray(state.groups)&&state.groups.length<=MAX_GROUPS)
  const pendingIds=new Set(),tokens=new Set(),groups=new Set()
  for(const {sequence,nonce,...input} of state.pending){
    need(integer(sequence)&&sequence>0&&sequence<=state.sequence&&!pendingIds.has(sequence)
      &&typeof nonce==='string'&&/^[0-9a-f-]{36}$/.test(nonce)&&!tokens.has(nonce))
    validateBegin(input);pendingIds.add(sequence);tokens.add(nonce)
  }
  let count=state.pending.length
  for(const group of state.groups){
    need(exact(group,'cacheHits,count,input,measured,output,source,status,tier')
      &&INSTALLATION_USAGE_SOURCES.includes(group.source)&&['succeeded','failed'].includes(group.status)
      &&['flash','pro','unpriced'].includes(group.tier)&&typeof group.measured==='boolean'
      &&integer(group.count)&&group.count>0&&integer(group.input)&&integer(group.output)
      &&(group.cacheHits===null||group.measured&&integer(group.cacheHits)&&group.cacheHits<=group.input)
      &&!groups.has(groupKey(group)))
    groups.add(groupKey(group));count=add(count,group.count)
  }
  need(count===state.sequence)
  return state
}
/** @returns {Ledger} */
const empty=()=>({version:1,priceVersion:KANATA_PRICE_VERSION,sequence:0,pending:[],groups:[]})
/** @param {Ledger} state @param {Pending} p @param {Finish} terminal */
function settleGroup(state,p,terminal){
  const measured=terminal.usage!==null
  /** @type {Group} */
  const event={source:p.source,status:terminal.status,tier:tier(p),measured,count:1,
    input:terminal.usage?.promptTokens??p.estimatedInputTokens,
    output:terminal.usage?.completionTokens??terminal.estimatedOutputTokens,
    cacheHits:terminal.usage?.cacheHitTokens??null}
  const existing=state.groups.find(group=>groupKey(group)===groupKey(event))
  if(existing){
    existing.count=add(existing.count,1);existing.input=add(existing.input,event.input);existing.output=add(existing.output,event.output)
    if(existing.cacheHits!==null&&event.cacheHits!==null)existing.cacheHits=add(existing.cacheHits,event.cacheHits)
  }else state.groups.push(event)
}
/** @param {Ledger} state */
function summarize(state){
  const all=createKanataUsageTotals(),bySource=INSTALLATION_USAGE_SOURCES.map(source=>({source,accumulator:createKanataUsageTotals()}))
  for(const g of state.groups){
    const {source,...fields}=g
    const group={...fields,purpose:/** @type {const} */('legacy')}
    all.add(group);bySource.find(row=>row.source===source)?.accumulator.add(group)
  }
  for(const p of state.pending){
    const group={purpose:/** @type {const} */('legacy'),status:/** @type {const} */('pending'),tier:tier(p),
      measured:false,count:1,input:p.estimatedInputTokens,output:0,cacheHits:null}
    all.add(group);bySource.find(row=>row.source===p.source)?.accumulator.add(group)
  }
  return {scope:/** @type {const} */('installation-unscoped'),...all.result(),
    sources:bySource.map(({source,accumulator})=>({source,totals:accumulator.result().total}))}
}
/** @param {{storage?:import('./contracts').PreferenceDriver,assertReady?:()=>void,uuid?:()=>string}} [options] */
export function createInstallationAiUsageRepository({storage=preferenceStorage,assertReady=()=>{},uuid=()=>crypto.randomUUID()}={}){
  const key=STORAGE_KEYS.installationAiUsage
  const repository=createPreferenceRepository([key],storage)
  // The application has one JS transport owner per installed app. Serialize
  // read-modify-write even for concurrently launched reminder/settings calls.
  let tail=Promise.resolve()
  /** @template T @param {()=>Promise<T>} action */
  const enqueue=action=>{
    const result=tail.catch(()=>{}).then(action)
    tail=result.then(()=>undefined,()=>undefined)
    return result
  }
  const read=async()=>{
    assertReady()
    const stored=await repository.get({key})
    assertReady()
    if(stored.value===null)return empty()
    need(typeof stored.value==='string'&&stored.value.length<=MAX_SERIALIZED)
    let state
    try{state=JSON.parse(stored.value)}catch{need(false)}
    return validateLedger(state)
  }
  /** @param {Ledger} state */
  const write=async state=>{
    validateLedger(state);const value=JSON.stringify(state);need(value.length<=MAX_SERIALIZED)
    assertReady()
    // If either the write or independent byte readback is ambiguous, fail
    // closed. Do not replay a provider call or silently reset old totals.
    await repository.set({key,value})
    assertReady()
    const observed=await repository.get({key})
    assertReady();need(observed.value===value)
  }
  return Object.freeze({
    /** @param {Begin} input */
    begin(input){const snapshot={...input};return enqueue(async()=>{
      validateBegin(snapshot);const state=await read();need(state.pending.length<MAX_PENDING)
      const receipt={sequence:add(state.sequence,1),nonce:uuid()}
      state.sequence=receipt.sequence;state.pending.push({...snapshot,...receipt})
      await write(state)
      return Object.freeze(receipt)
    })},
    /** @param {Receipt} receipt @param {Finish} terminal */
    settle(receipt,terminal){const proof={...receipt},snapshot={...terminal,usage:terminal.usage===null?null:{...terminal.usage}};return enqueue(async()=>{
      validateFinish(snapshot);need(exact(proof,'nonce,sequence'))
      const state=await read()
      const index=state.pending.findIndex(p=>p.sequence===proof.sequence&&p.nonce===proof.nonce)
      need(index>=0) // No duplicate/ambiguous settlement can increase totals.
      const p=state.pending[index];need(snapshot.finishedAt>=p.startedAt)
      settleGroup(state,p,snapshot);state.pending.splice(index,1)
      await write(state)
    })},
    summary:()=>enqueue(async()=>summarize(await read())),
  })
}

export const installationAiUsageRepository=createInstallationAiUsageRepository({
  assertReady(){
    if(restoreState.blocked||restoreState.busy
      ||Capacitor.getPlatform()==='android'&&!isNativeDurableWriterAvailable())
      throw Object.assign(Error('AI_USAGE_LEDGER_UNAVAILABLE'),{code:'AI_USAGE_LEDGER_UNAVAILABLE'})
  },
})


/** Display-only sum of two disjoint recorded scopes. This is not a fabricated
 * per-world attribution or a supplier bill. Refuse mismatched price snapshots.
 * @typedef {ReturnType<ReturnType<typeof createKanataUsageTotals>['result']>} UsageSummary
 * @param {UsageSummary} dataset
 * @param {ReturnType<typeof summarize>} local
 * @returns {UsageSummary['total']|null}
 */
export function combineRecordedAiUsage(dataset,local){
  if(local?.scope!=='installation-unscoped'||dataset?.priceVersion!==KANATA_PRICE_VERSION
      ||local.priceVersion!==dataset.priceVersion||dataset.priceSource!==local.priceSource)return null
  try{
    const a=dataset.total,b=local.total
    const price=(/** @type {typeof a.actualCost} */ x,/** @type {typeof b.actualCost} */ y)=>{
      for(const bucket of [x,y])need(Number.isFinite(bucket.minimumCny)&&bucket.minimumCny>=0&&Number.isFinite(bucket.maximumCny)&&bucket.maximumCny>=bucket.minimumCny)
      const minimumCny=x.minimumCny+y.minimumCny,maximumCny=x.maximumCny+y.maximumCny
      need(Number.isFinite(minimumCny)&&minimumCny>=0&&Number.isFinite(maximumCny)&&maximumCny>=minimumCny)
      return {count:add(x.count,y.count),minimumCny,maximumCny}
    }
    return {count:add(a.count,b.count),succeeded:add(a.succeeded,b.succeeded),failed:add(a.failed,b.failed),
      pending:add(a.pending,b.pending),actualCount:add(a.actualCount,b.actualCount),estimatedCount:add(a.estimatedCount,b.estimatedCount),
      actualInput:add(a.actualInput,b.actualInput),actualOutput:add(a.actualOutput,b.actualOutput),
      estimatedInput:add(a.estimatedInput,b.estimatedInput),estimatedOutput:add(a.estimatedOutput,b.estimatedOutput),
      unpriced:add(a.unpriced,b.unpriced),actualCost:price(a.actualCost,b.actualCost),estimatedCost:price(a.estimatedCost,b.estimatedCost)}
  }catch{return null}
}
