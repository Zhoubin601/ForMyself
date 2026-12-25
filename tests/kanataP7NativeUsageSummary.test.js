import test from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {recordedUsageSql,usageQueries,usageWrites} from '../src/features/chat/storage/sqlite/kanataUsageRepository.js'
import {KANATA_PRICE_VERSION} from '../src/features/chat/domain/kanataUsage.js'
import {summarizeNativeRecordedUsage,MAX_NATIVE_USAGE_GROUPS} from '../src/application/kanataP7NativeUsageSummary.js'
const measured={purpose:'chat',status:'succeeded',tier:'flash',measured:true,count:2,input:100,output:20,cacheHits:10}
const estimated={purpose:'life',status:'failed',tier:'pro',measured:false,count:1,input:5,output:0,cacheHits:null}
const pending={purpose:'chat',status:'pending',tier:'flash',measured:false,count:1,input:10,output:0,cacheHits:null}
const unpriced={purpose:'legacy',status:'succeeded',tier:'unpriced',measured:true,count:1,input:0,output:0,cacheHits:null}
const wire=groups=>({groups,priceVersion:KANATA_PRICE_VERSION})

test('native owner SQL is byte-identical with the fixed shared catalog and frozen pricing',()=>{
  const java=readFileSync(new URL('../android/app/src/main/java/com/yubin/formyself/KanataP7NativeUsageQuery.java',import.meta.url),'utf8')
  for(const [constant,key] of [['OWNER','ownerDataset'],['OWNER_MISMATCH','aggregateOwnerMismatch'],['GROUPS','ownerAggregate']]){
    const literal=new RegExp('static final String '+constant+' = ("(?:[^"\\\\]|\\\\.)*");').exec(java)
    assert(literal)
    assert.equal(JSON.parse(literal[1]),recordedUsageSql[key])
    assert(usageQueries.includes(recordedUsageSql[key]))
    assert(!usageWrites.includes(recordedUsageSql[key]))
  }
  assert.equal(JSON.parse(/static final String PRICE_VERSION = ("[^"]+");/.exec(java)[1]),KANATA_PRICE_VERSION)
  assert.equal(MAX_NATIVE_USAGE_GROUPS,252)
})

test('native compact usage counts distinct measured, missing, pending and unpriced without inventing cost',()=>{
  const result=summarizeNativeRecordedUsage(wire([measured,estimated,pending,unpriced]))
  assert.equal(result.total.count,5);assert.equal(result.total.actualCount,3);assert.equal(result.total.estimatedCount,2)
  assert.equal(result.total.actualInput,100);assert.equal(result.total.estimatedInput,15)
  assert.equal(result.total.pending,1);assert.equal(result.total.unpriced,1)
  assert.equal(result.total.actualCost.count,2);assert.equal(result.total.estimatedCost.count,1)
  assert.equal(result.total.failed,1);assert.equal(result.purposes.reduce((n,p)=>n+p.totals.count,0),5)
  assert.equal(summarizeNativeRecordedUsage(wire([])).total.count,0)
})
test('reject leaked fields, duplicate dimensional groups, unsafe number, price mismatch and false cache measurements',()=>{
  for(const value of [wire([measured,measured]),wire([{...measured,rawModel:'private'}]),
    wire([{...measured,count:Number.MAX_SAFE_INTEGER+1}]),wire([{...measured,cacheHits:101}]),
    wire([{...estimated,cacheHits:0}]),wire([{...pending,purpose:'unknown'}]),wire([{...pending,status:'other'}]),
    {...wire([]),priceVersion:'old'}, {...wire([]),ownerId:'private'},wire(Array(253).fill(measured))])
    assert.throws(()=>summarizeNativeRecordedUsage(value),/INVALID|OVERFLOW/)
})

test('anonymous installation groups keep separate source totals and combine only with verified matching price version',async()=>{
  const {summarizeNativeAppUsage}=await import('../src/application/kanataP7NativeUsageSummary.js')
  const installGroups=[
    {source:'legacy',status:'succeeded',tier:'flash',measured:true,count:2,input:10,output:4,cacheHits:1},
    {source:'connection',status:'succeeded',tier:'flash',measured:true,count:1,input:2,output:1,cacheHits:0},
    {source:'reminder',status:'pending',tier:'unpriced',measured:false,count:1,input:5,output:0,cacheHits:null}
  ]
  const summary=summarizeNativeAppUsage({...wire([measured]),installation:{state:'AVAILABLE',priceVersion:KANATA_PRICE_VERSION,groups:installGroups}})
  assert.equal(summary.total.count,2);assert.equal(summary.installation.scope,'installation-unscoped')
  assert.equal(summary.installation.total.count,4)
  assert.deepEqual(summary.installation.sources.map(row=>row.totals.count),[2,1,1])
  assert.equal(summary.combined.count,6);assert.equal(summary.combined.pending,1)
  assert.equal(summary.combined.actualInput,112);assert.equal(summary.combined.unpriced,1)
  const unknown=summarizeNativeAppUsage({...wire([measured]),installation:{state:'UNAVAILABLE'}})
  assert.equal(unknown.installation,null);assert.equal(unknown.combined,null)
  for(const groups of [[installGroups[0],installGroups[0]],[{...installGroups[2],output:1}],[{...installGroups[2],nonce:'private'}]]){
    assert.throws(()=>summarizeNativeAppUsage({...wire([measured]),installation:{state:'AVAILABLE',priceVersion:KANATA_PRICE_VERSION,groups}}),/INVALID/)
  }
})

test('native CE reader admits only six fixed keys via typed entrypoints; installation totals remain ledger-only and frozen-price',async()=>{
  const {STORAGE_KEYS}=await import('../src/platform/storage/keys.js')
  const {KANATA_PRICE_GROUPS}=await import('../src/features/chat/domain/kanataUsage.js')
  const source=readFileSync(new URL('../android/app/src/main/java/com/yubin/formyself/KanataP7NativeInstallationUsage.java',import.meta.url),'utf8')
  const enumBody=/private enum Source\{([\s\S]+?)final String key;/.exec(source)[1]
  const entries=[...enumBody.matchAll(/([A-Z]+)\(("[^"]+"),[^)]+\)/g)].map(match=>[match[1],JSON.parse(match[2])])
  assert.deepEqual(entries,[['LEDGER',STORAGE_KEYS.installationAiUsage],['WEIGHT',STORAGE_KEYS.weightRecords],
    ['MOOD',STORAGE_KEYS.moodRecords],['SAVINGS',STORAGE_KEYS.debtRecords],['SCHEDULE',STORAGE_KEYS.scheduleData],['TODO','my_todo_data_v1']])
  assert.match(source,/String raw=readPinnedXml\(new File\(data.getCanonicalFile\(\),"shared_prefs"\)\);/)
  assert.match(source,/private static String readPinnedXml\(File dir,Source source\)/)
  assert.match(source,/private static String extract\(InputStream stream,Source source\)/)
  for(const [entry,kind] of [['readPinnedXml','LEDGER'],['readPinnedWeightXml','WEIGHT'],['readPinnedMoodXml','MOOD'],['readPinnedSavingsXml','SAVINGS'],['readPinnedScheduleXml','SCHEDULE'],['readPinnedTodoXml','TODO']]){
    assert.match(source,new RegExp('static String '+entry+'\\(File dir\\)throws Exception\\{return readPinnedXml\\(dir,Source\\.'+kind+'\\);\\}'))
  }
  // No public/arbitrary key path can select protected records.
  assert.doesNotMatch(source,/public static String (?:readPinned|extract)/)
  assert.doesNotMatch(source,/static String (?:readPinned|extract)\w*\([^)]*String key/)
  for(const [java,js] of [['FLASH','flash'],['PRO','pro']]){
    const models=new RegExp('Set<String> '+java+'=Set\\.of\\(([^)]+)\\);').exec(source)[1]
    assert.deepEqual(JSON.parse('['+models+']'),KANATA_PRICE_GROUPS[js].models)
  }
})
