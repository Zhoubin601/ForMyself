// @ts-check
import {createKanataUsageTotals,KANATA_USAGE_PURPOSES,KANATA_PRICE_VERSION} from '../features/chat/domain/kanataUsage.js'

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
/** Native transport returns compact, anonymous, owner-checked categories,
 * never per-event records or monetary totals supplied by the renderer.
 * Compute displayed cost via the same frozen price source as candidate UI.
 * @param {unknown} wire */
export function summarizeNativeRecordedUsage(wire){
  if(!exact(wire,'groups,priceVersion')||wire.priceVersion!==KANATA_PRICE_VERSION
    ||!Array.isArray(wire.groups)||wire.groups.length>MAX_NATIVE_USAGE_GROUPS)throw unavailable()
  const total=createKanataUsageTotals(),seen=new Set()
  for(const row of wire.groups){
    if(!exact(row,'cacheHits,count,input,measured,output,purpose,status,tier')
      ||typeof row.purpose!=='string'||!KANATA_USAGE_PURPOSES.includes(/** @type {import('../features/chat/domain/kanataUsage.js').UsagePurpose} */(row.purpose))
      ||typeof row.status!=='string'||!['pending','succeeded','failed'].includes(row.status)
      ||typeof row.tier!=='string'||!['flash','pro','unpriced'].includes(row.tier)
      ||typeof row.measured!=='boolean'||!integer(row.count,1)||!integer(row.input)||!integer(row.output)
      ||!(row.cacheHits===null||row.measured&&integer(row.cacheHits)&&row.cacheHits<=row.input))throw unavailable()
    const key=[row.purpose,row.status,row.tier,row.measured,row.cacheHits!==null].join(':')
    if(seen.has(key))throw unavailable()
    seen.add(key)
    total.add({purpose:/** @type {import('../features/chat/domain/kanataUsage.js').UsagePurpose} */(row.purpose),
      status:/** @type {'pending'|'succeeded'|'failed'} */(row.status),tier:/** @type {'flash'|'pro'|'unpriced'} */(row.tier),
      measured:row.measured,count:row.count,input:row.input,output:row.output,cacheHits:row.cacheHits===null?null:Number(row.cacheHits)})
  }
  return total.result()
}
