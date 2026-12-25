// Dedicated detached signed fixture asset. Not registered as a renderer API.
import { sha256Text } from '../shared/crypto/sha256Text.js'
import { prepareKanataP7NativeSummaryFixture } from './kanataP7NativeSummaryFixture.js'
import { settleKanataP7NativeSummary } from './kanataP7NativeSummarySettlement.js'
function requireInput(ok){if(!ok)throw Error('P7_SUMMARY_SCOPE_REFUSED')}
function call(op,fields={}){
  const result=JSON.parse(window.P7SummaryFixture.invoke(JSON.stringify({op,...fields})))
  if(result?.ok!==true)throw Error('P7_SUMMARY_NATIVE_REFUSED')
  return result.value
}
async function run(){
  const scope=call('scope')
  const seed=scope?.mode==='summary-fixture-prepare'
  requireInput(scope&&(seed||scope.mode==='summary-fixture-settle')
    &&Object.keys(scope).sort().join(',')===(seed?'binding,mode,now,operationKey,seed':'mode,now,operationKey,pin,response')
    &&Number.isSafeInteger(scope.now)&&scope.now>=0
    &&typeof scope.operationKey==='string'&&/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(scope.operationKey))
  let seq=0,active=false
  const current=()=>call('current')
  const operation={async transaction(action){
    requireInput(!active);active=true
    try{
      current()
      const result=await action({
        async query(sql,args=[]){return call('query',{id:sha256Text(sql),args})},
        async execute(sql,args=[]){return call('execute',{id:sha256Text(sql),args})},
      })
      current();return result
    }finally{active=false}
  }}
  const tools={id:()=>`summary-${scope.operationKey}-${++seq}`,clock:()=>scope.now}
  const result=seed?await prepareKanataP7NativeSummaryFixture({binding:scope.binding,seed:scope.seed,operation,assertOwner:current,tools}):
    await settleKanataP7NativeSummary({pin:scope.pin,response:scope.response,operation,assertOwner:current,tools})
  current();call('finish',{receipt:result})
}
void run().catch(error=>{
  const codes=['P7_SUMMARY_SCOPE_REFUSED','P7_SUMMARY_NATIVE_REFUSED','P7_SUMMARY_FIXTURE_REFUSED','P7_SUMMARY_SETTLEMENT_REFUSED',
    'KANATA_TASK_LEASE_CONFLICT','KANATA_TASK_SOURCE_SCOPE','KANATA_SOURCE_STALE']
  try{call('fail',{code:codes.includes(error?.message)?error.message:'P7_SUMMARY_FIXTURE_FAILED'})}catch{/* native rolls back */}
})
