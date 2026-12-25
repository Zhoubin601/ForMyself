// @ts-check
export const KANATA_PRICE_SOURCE = 'https://api-docs.deepseek.com/zh-cn/quick_start/pricing/'
export const KANATA_PRICE_VERSION = 'deepseek-cny-20261028-range-v1'
// A frozen pricing snapshot, shared by the per-attempt and aggregate views.
// Do not silently apply it to an unknown model or a non-official provider.
export const KANATA_PRICE_GROUPS=Object.freeze({
  flash:Object.freeze({models:Object.freeze(['deepseek-flash','deepseek-v4-flash','deepseek-v4-flash-vision-exp']),rates:Object.freeze([0.04,2,8])}),
  pro:Object.freeze({models:Object.freeze(['deepseek-v4-pro']),rates:Object.freeze([0.30,9,27])}),
})
/** Range covers peak/off-peak without guessing Chinese holiday calendars. Unknown legacy
 * model aliases/custom providers are deliberately unpriced. Estimated tokens are upper bounds.
 * @param {Pick<import('./kanataTypes').KanataUsageEvent,'model'|'officialProvider'|'status'|'usage'|'estimatedInputTokens'|'estimatedOutputTokens'>} event
 */
export function estimateKanataCost(event) {
  // An unresolved attempt may have been billed without any complete response.
  // Its pending output estimate is not a chargeable-token ceiling.
  if(event.status==='pending')return {minimumCny:null,maximumCny:null,version:KANATA_PRICE_VERSION,source:KANATA_PRICE_SOURCE,basis:'pending-unknown'}
  const rates = Object.values(KANATA_PRICE_GROUPS).find(group=>group.models.includes(event.model))?.rates
  if (!event.officialProvider || !rates) return { minimumCny:null,maximumCny:null,version:KANATA_PRICE_VERSION,source:KANATA_PRICE_SOURCE,basis:'unpriced' }
  const input = event.usage?.promptTokens ?? event.estimatedInputTokens, output = event.usage?.completionTokens ?? event.estimatedOutputTokens
  // Missing cache breakdown: min assumes all input cache hits, max assumes all misses.
  const hit = event.usage?.cacheHitTokens
  const lowInput = hit === null || hit === undefined ? input*rates[0] : hit*rates[0]+(input-hit)*rates[1]
  const highInput = hit === null || hit === undefined ? input*rates[1] : lowInput
  return {minimumCny:(lowInput+output*rates[2])/2e6,maximumCny:(highInput+output*rates[2])/1e6,
    version:KANATA_PRICE_VERSION,source:KANATA_PRICE_SOURCE,basis:event.usage?'provider-tokens':'estimated-upper-bound'}
}


/** @typedef {'chat'|'memory'|'summary'|'world'|'proactive'|'life'|'legacy'} UsagePurpose */
/** @typedef {{purpose:UsagePurpose,status:'pending'|'succeeded'|'failed',tier:'flash'|'pro'|'unpriced',
 * measured:boolean,count:number,input:number,output:number,cacheHits:number|null}} UsageGroup */
export const KANATA_USAGE_PURPOSES=Object.freeze(['chat','memory','summary','world','proactive','life','legacy'])

function emptyUsageTotal(){
  const price=()=>({count:0,minimumCny:0,maximumCny:0})
  return {count:0,succeeded:0,failed:0,pending:0,actualCount:0,estimatedCount:0,
    actualInput:0,actualOutput:0,estimatedInput:0,estimatedOutput:0,unpriced:0,
    actualCost:price(),estimatedCost:price()}
}
/** @param {number} value @param {number} delta */
function checkedAdd(value,delta){
  const sum=value+delta
  if(!Number.isSafeInteger(sum)||sum<0)throw new Error('KANATA_USAGE_TOTAL_OVERFLOW')
  return sum
}
/** @param {ReturnType<typeof emptyUsageTotal>} total @param {UsageGroup} g */
function addUsage(total,g){
  total.count=checkedAdd(total.count,g.count)
  total[g.status]=checkedAdd(total[g.status],g.count)
  if(g.measured){
    total.actualCount=checkedAdd(total.actualCount,g.count)
    total.actualInput=checkedAdd(total.actualInput,g.input);total.actualOutput=checkedAdd(total.actualOutput,g.output)
  }else{
    total.estimatedCount=checkedAdd(total.estimatedCount,g.count)
    total.estimatedInput=checkedAdd(total.estimatedInput,g.input);total.estimatedOutput=checkedAdd(total.estimatedOutput,g.output)
  }
  if(g.tier==='unpriced'){total.unpriced=checkedAdd(total.unpriced,g.count);return}
  if(g.status==='pending')return
  const cost=estimateKanataCost({model:KANATA_PRICE_GROUPS[g.tier].models[0],officialProvider:true,status:g.status,
    usage:g.measured?{promptTokens:g.input,completionTokens:g.output,cacheHitTokens:g.cacheHits}:null,
    estimatedInputTokens:g.input,estimatedOutputTokens:g.output})
  const bucket=g.measured?total.actualCost:total.estimatedCost
  if(cost.minimumCny===null||cost.maximumCny===null)throw new Error('KANATA_USAGE_PRICE_INVALID')
  bucket.count=checkedAdd(bucket.count,g.count)
  bucket.minimumCny+=cost.minimumCny;bucket.maximumCny+=cost.maximumCny
}
/** Incremental accumulation of database groups, not a sum of rendered pages.
 * Includes failed attempts and pending unknown results separately; no missing
 * provider measurement becomes actual zero, no unknown price becomes free.
 */
export function createKanataUsageTotals(){
  const total=emptyUsageTotal()
  const purposes=KANATA_USAGE_PURPOSES.map(purpose=>({purpose,totals:emptyUsageTotal()}))
  return {
    /** @param {UsageGroup} group */
    add(group){
      const purpose=purposes.find(row=>row.purpose===group.purpose)
      if(!purpose)throw new Error('KANATA_USAGE_PURPOSE_INVALID')
      for(const n of [group.count,group.input,group.output])if(!Number.isSafeInteger(n)||n<0)throw new Error('KANATA_USAGE_TOTAL_INVALID')
      if(group.count===0||!(group.cacheHits===null||group.measured&&Number.isSafeInteger(group.cacheHits)
           &&group.cacheHits>=0&&group.cacheHits<=group.input))throw new Error('KANATA_USAGE_TOTAL_INVALID')
      addUsage(total,group);addUsage(purpose.totals,group)
    },
    result:()=>({total,purposes,priceVersion:KANATA_PRICE_VERSION,priceSource:KANATA_PRICE_SOURCE}),
  }
}
