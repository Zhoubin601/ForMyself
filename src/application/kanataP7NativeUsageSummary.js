// @ts-check
import {createKanataUsageTotals,KANATA_USAGE_PURPOSES,KANATA_PRICE_VERSION} from '../features/chat/domain/kanataUsage.js'
import {combineRecordedAiUsage,INSTALLATION_USAGE_SOURCES} from './installationAiUsage.js'

export const MAX_NATIVE_USAGE_GROUPS=7*3*3*2*2
const unavailable=()=>Error('P7_NATIVE_USAGE_GROUP_INVALID')
/** @param {unknown} value @param {string} keys @returns {value is Record<string,unknown>} */
function exact(value,keys){
  if(!value||typeof value!=='object'||Array.isArray(value))return false
  const actual=Object.keys(value).sort(),expected=keys.split(',')
  return actual.length===expected.length&&actual.every((key,i)=>key===expected[i])
}
/** @param {unknown} value @param {number} min @returns {value is number} */
const integer=(value,min=0)=>typeof value==='number'&&Number.isSafeInteger(value)&&value>=min
/** @param {unknown} row @param {Set<string>} seen @returns {import('../features/chat/domain/kanataUsage.js').UsageGroup} */
function decodeGroup(row,seen){
  if(!exact(row,'cacheHits,count,input,measured,output,purpose,status,tier')
    ||typeof row.purpose!=='string'||!KANATA_USAGE_PURPOSES.includes(/** @type {import('../features/chat/domain/kanataUsage.js').UsagePurpose} */(row.purpose))
    ||typeof row.status!=='string'||!['pending','succeeded','failed'].includes(row.status)
    ||typeof row.tier!=='string'||!['flash','pro','unpriced'].includes(row.tier)
    ||typeof row.measured!=='boolean'||!integer(row.count,1)||!integer(row.input)||!integer(row.output)
    ||!(row.cacheHits===null||row.measured&&integer(row.cacheHits)&&row.cacheHits<=row.input))throw unavailable()
  const key=[row.purpose,row.status,row.tier,row.measured,row.cacheHits!==null].join(':')
  if(seen.has(key))throw unavailable()
  seen.add(key)
  return {purpose:/** @type {import('../features/chat/domain/kanataUsage.js').UsagePurpose} */(row.purpose),
    status:/** @type {'pending'|'succeeded'|'failed'} */(row.status),tier:/** @type {'flash'|'pro'|'unpriced'} */(row.tier),
    measured:row.measured,count:row.count,input:row.input,output:row.output,cacheHits:row.cacheHits===null?null:Number(row.cacheHits)}
}
/** Native transport returns compact, anonymous, owner-checked categories,
 * never per-event records or monetary totals supplied by the renderer.
 * Compute displayed cost via the shared frozen price source.
 * @param {unknown} wire */
export function summarizeNativeRecordedUsage(wire){
  if(!exact(wire,'groups,priceVersion')||wire.priceVersion!==KANATA_PRICE_VERSION
    ||!Array.isArray(wire.groups)||wire.groups.length>MAX_NATIVE_USAGE_GROUPS)throw unavailable()
  const total=createKanataUsageTotals(),seen=new Set()
  for(const row of wire.groups)total.add(decodeGroup(row,seen))
  return total.result()
}
/** Installation groups validated under the same native session and writer
 * fence. A missing or refused probe is not a zero ledger.
 * @param {unknown} wire */
export function summarizeNativeInstallationUsage(wire){
  if(exact(wire,'state')&&wire.state==='UNAVAILABLE')return null
  // Use a fresh record rather than narrow a false branch of exact() to never.
  if(!wire||typeof wire!=='object'||Array.isArray(wire))throw unavailable()
  const payload=/** @type {Record<string,unknown>} */(wire)
  if(!exact(payload,'groups,priceVersion,state')||payload.state!=='AVAILABLE'
    ||payload.priceVersion!==KANATA_PRICE_VERSION||!Array.isArray(payload.groups)||payload.groups.length>81)throw unavailable()
  const total=createKanataUsageTotals()
  const sources=INSTALLATION_USAGE_SOURCES.map(source=>({source,seen:new Set(),accumulator:createKanataUsageTotals()}))
  for(const row of payload.groups){
    if(!exact(row,'cacheHits,count,input,measured,output,source,status,tier')||typeof row.source!=='string')throw unavailable()
    const source=sources.find(s=>s.source===row.source)
    if(!source)throw unavailable()
    const group=decodeGroup({purpose:'legacy',status:row.status,tier:row.tier,measured:row.measured,
      count:row.count,input:row.input,output:row.output,cacheHits:row.cacheHits},source.seen)
    if(group.status==='pending'&&(group.measured||group.output!==0||group.cacheHits!==null))throw unavailable()
    source.accumulator.add(group);total.add(group)
  }
  return {scope:/** @type {const} */('installation-unscoped'),...total.result(),sources:sources.map(({source,accumulator})=>({source,totals:accumulator.result().total}))}
}
/** @param {unknown} wire */
export function summarizeNativeAppUsage(wire){
  if(!exact(wire,'groups,installation,priceVersion'))throw unavailable()
  const dataset=summarizeNativeRecordedUsage({groups:wire.groups,priceVersion:wire.priceVersion})
  const installation=summarizeNativeInstallationUsage(wire.installation)
  return {...dataset,installation,combined:installation?combineRecordedAiUsage(dataset,installation):null}
}
