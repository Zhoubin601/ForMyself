// Dedicated detached signed rules-only fixture. No production scheduling or AI.
import { sha256Text } from '../shared/crypto/sha256Text.js'
import { runKanataP7NativeAutonomyFixture } from './kanataP7NativeAutonomyFixture.js'
function requireInput(ok){if(!ok)throw Error('P7_AUTONOMY_SCOPE_REFUSED')}
function call(op,fields={}){
  const response=JSON.parse(window.P7AutonomyFixture.invoke(JSON.stringify({op,...fields})))
  if(response?.ok!==true)throw Error('P7_AUTONOMY_NATIVE_REFUSED')
  return response.value
}
async function run(){
  const scope=call('scope')
  requireInput(scope&&Object.keys(scope).sort().join(',')==='mode,operationKey,request'
    &&scope.mode==='autonomy-rule-fixture'
    &&typeof scope.operationKey==='string'&&/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(scope.operationKey))
  let active=false,seq=0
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
  const tools={id:()=>`autonomy-${scope.operationKey}-${++seq}`,clock:()=>scope.request.watermark}
  const receipt=await runKanataP7NativeAutonomyFixture({request:scope.request,operation,assertOwner:current,tools})
  current();call('finish',{receipt})
}
void run().catch(error=>{
  const codes=['P7_AUTONOMY_SCOPE_REFUSED','P7_AUTONOMY_NATIVE_REFUSED','P7_AUTONOMY_FIXTURE_REFUSED','WORLD_ACTIVITY_CONFLICT','SIMULATION_PLAN_STALE']
  try{call('fail',{code:codes.includes(error?.message)?error.message:'P7_AUTONOMY_FIXTURE_FAILED'})}catch{/* native rolls back */}
})
