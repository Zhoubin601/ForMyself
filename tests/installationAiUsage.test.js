import assert from 'node:assert/strict'
import test from 'node:test'
import {createInstallationAiUsageRepository,combineRecordedAiUsage} from '../src/application/installationAiUsage.js'
import {createAIClient} from '../src/platform/ai/client.js'
import {createKanataUsageTotals} from '../src/features/chat/domain/kanataUsage.js'
import {STORAGE_KEYS} from '../src/platform/storage/keys.js'

function setup(){
  let data=null,fail=false,ambiguous=false
  const storage={
    async get({key}){assert.equal(key,STORAGE_KEYS.installationAiUsage);return{value:data}},
    async set({key,value}){assert.equal(key,STORAGE_KEYS.installationAiUsage);if(fail)throw Error('synthetic commit failed');data=ambiguous?'{}':value},
  }
  const make=()=>createInstallationAiUsageRepository({storage})
  return{storage,make,repo:make(),read:()=>data,fail:v=>fail=v,ambiguous:v=>ambiguous=v}
}
const begin=(source='connection',overrides={})=>({source,model:'deepseek-flash',officialProvider:true,
  startedAt:1000,transport:'json',estimatedInputTokens:70,...overrides})
const done=(overrides={})=>({status:'succeeded',finishedAt:2000,estimatedOutputTokens:13,
  usage:{promptTokens:21,completionTokens:7,cacheHitTokens:4},...overrides})
const config=()=>({aiProviderUrl:'https://api.deepseek.com',aiApiKey:'synthetic-secret-key',aiModel:'deepseek-flash'})

test('installation ledger durable begin/cold pending/settle and replay refusal; measured and unknown costs remain separate',async()=>{
  const x=setup()
  const a=await x.repo.begin(begin())
  const b=await x.repo.begin(begin('reminder',{model:'custom-model',officialProvider:false}))
  const pending=await x.make().summary()
  assert.equal(pending.total.pending,2);assert.equal(pending.total.actualCount,0)
  assert.equal(pending.total.actualCost.count,0);assert.equal(pending.total.estimatedCost.count,0)
  await x.make().settle(a,done())
  await x.repo.settle(b,done({status:'failed',usage:null}))
  const after=await x.make().summary()
  assert.equal(after.scope,'installation-unscoped')
  assert.deepEqual([after.total.count,after.total.succeeded,after.total.failed,after.total.pending],[2,1,1,0])
  assert.equal(after.total.actualInput,21);assert.equal(after.total.actualOutput,7)
  assert.equal(after.total.estimatedInput,70);assert.equal(after.total.estimatedOutput,13)
  assert.equal(after.total.unpriced,1);assert.equal(after.total.actualCost.count,1)
  assert.equal(after.sources.find(row=>row.source==='connection').totals.count,1)
  const persisted=x.read()
  await assert.rejects(x.repo.settle(a,done()),/AI_USAGE_LEDGER_INVALID/)
  await assert.rejects(x.repo.begin({...begin(),prompt:'private prompt'}),/AI_USAGE_LEDGER_INVALID/)
  assert.equal(x.read(),persisted);assert(!persisted.includes('private prompt'))
  assert.equal(JSON.parse(persisted).pending.length,0)
  const roles=createKanataUsageTotals()
  roles.add({purpose:'chat',status:'succeeded',tier:'flash',measured:true,count:1,input:20,output:4,cacheHits:1})
  const combined=combineRecordedAiUsage(roles.result(),after)
  assert.equal(combined.count,3);assert.equal(combined.actualInput,41);assert.equal(combined.estimatedInput,70)
  assert.equal(combineRecordedAiUsage({...roles.result(),priceVersion:'different'},after),null)
})

test('concurrent admissions and finalization remain exact and the settled ledger remains bounded',async()=>{
  const x=setup(),total=1200,batchSize=40
  for(let i=0;i<total;i+=batchSize){
    const batch=await Promise.all(Array.from({length:batchSize},()=>x.repo.begin(begin('legacy'))))
    assert.equal(new Set(batch.map(row=>row.sequence)).size,batchSize)
    await Promise.all(batch.map(receipt=>x.repo.settle(receipt,done())))
  }
  const data=JSON.parse(x.read()),summary=await x.make().summary()
  assert.equal(data.sequence,total);assert.equal(data.groups.length,1);assert.equal(data.pending.length,0)
  assert.equal(summary.total.actualInput,total*21);assert.equal(summary.total.count,total)
  assert(x.read().length<1000)
})

test('a 100k-attempt compact recorded ledger needs no per-attempt transfer',async()=>{
  const x=setup(),key=STORAGE_KEYS.installationAiUsage
  const priceVersion=createKanataUsageTotals().result().priceVersion
  const serialized=JSON.stringify({version:1,priceVersion,sequence:100000,pending:[],
    groups:[{source:'legacy',status:'succeeded',tier:'flash',measured:true,count:100000,input:2100000,output:700000,cacheHits:400000}]})
  await x.storage.set({key,value:serialized})
  const summary=await x.repo.summary()
  assert.equal(summary.total.count,100000);assert.equal(summary.total.actualInput,2100000)
  assert(serialized.length<400)
})

test('production-compatible transport persists before each HTTP call, counts fallback separately, and scoped completion not doubled',async t=>{
  const x=setup(),client=createAIClient(config,{legacyAccounting:x.repo})
  const original=globalThis.fetch;t.after(()=>{globalThis.fetch=original})
  let calls=0
  globalThis.fetch=async(_url,options)=>{
    calls++
    const pending=await x.make().summary()
    assert.equal(pending.total.pending,1)
    assert(!x.read().includes('synthetic-secret-key'));assert(!x.read().includes('synthetic private prompt'))
    const request=JSON.parse(options.body)
    if(calls===1){assert.equal(request.stream,true);assert.equal(request.stream_options.include_usage,true)
      throw new TypeError('synthetic connection error')}
    assert(!request.stream)
    return new Response(JSON.stringify({choices:[{message:{content:'synthetic private reply'}}],usage:{prompt_tokens:23,completion_tokens:9,prompt_cache_hit_tokens:2}}))
  }
  assert.equal(await client.streamAIChat({source:'reminder',messages:[{role:'user',content:'synthetic private prompt'}]}),'synthetic private reply')
  assert.equal(calls,2)
  const summary=await x.repo.summary()
  assert.deepEqual([summary.total.count,summary.total.failed,summary.total.succeeded,summary.total.actualInput],[2,1,1,23])
  assert.equal(summary.total.estimatedCount,1)
  const before=x.read()
  assert(!before.includes('synthetic private reply'))
  const scoped=[]
  globalThis.fetch=async()=>new Response(JSON.stringify({choices:[{message:{content:'role reply'}}],usage:{prompt_tokens:5,completion_tokens:2}}))
  await client.completeChat({messages:[{role:'user',content:'scoped'}],stream:false,onAttempt:async a=>scoped.push({...a})})
  assert.equal(scoped.length,2);assert.equal(x.read(),before)
})

test('SSE measured usage-only event and missing JSON usage are not confused',async t=>{
  const x=setup(),client=createAIClient(config,{legacyAccounting:x.repo})
  const original=globalThis.fetch;t.after(()=>{globalThis.fetch=original})
  globalThis.fetch=async()=>new Response([
    'data: {"choices":[{"delta":{"content":"synthetic"}}]}',
    'data: {"choices":[],"usage":{"prompt_tokens":17,"completion_tokens":4}}',
    'data: [DONE]',
  ].join('\n\n')+'\n\n',{headers:{'content-type':'text/event-stream'}})
  await client.streamAIChat({messages:[{role:'user',content:'synthetic'}]})
  globalThis.fetch=async()=>new Response(JSON.stringify({choices:[{message:{content:'synthetic'}}]}))
  await client.askAI('synthetic',{source:'connection'})
  const summary=await x.repo.summary()
  assert.equal(summary.total.count,2);assert.equal(summary.total.actualCount,1)
  assert.equal(summary.total.actualInput,17);assert.equal(summary.total.estimatedCount,1)
  assert.equal(summary.total.actualCost.count,1);assert.equal(summary.total.estimatedCost.count,1)
})

test('failed pending commit prevents chargeable network; uncertain final commit never triggers fallback',async t=>{
  const x=setup(),client=createAIClient(config,{legacyAccounting:x.repo})
  const original=globalThis.fetch;t.after(()=>{globalThis.fetch=original})
  let calls=0
  globalThis.fetch=async()=>{calls++;x.fail(true);return new Response(JSON.stringify({choices:[{message:{content:'synthetic'}}]}))}
  x.fail(true)
  await assert.rejects(client.askAI('synthetic',{source:'connection'}),/AI_USAGE_LEDGER_UNAVAILABLE/)
  assert.equal(calls,0)
  x.fail(false)
  await assert.rejects(client.streamAIChat({messages:[{role:'user',content:'synthetic'}]}),/AI_USAGE_LEDGER_UNAVAILABLE/)
  assert.equal(calls,1)
  x.fail(false)
  const summary=await x.make().summary()
  assert.equal(summary.total.count,1);assert.equal(summary.total.pending,1)
  assert.equal(summary.total.actualCost.count,0)
  x.ambiguous(true)
  await assert.rejects(client.askAI('synthetic'),/AI_USAGE_LEDGER_UNAVAILABLE/)
  assert.equal(calls,1)
  await assert.rejects(x.repo.summary(),/AI_USAGE_LEDGER_INVALID/) // never reset corrupt data
})
