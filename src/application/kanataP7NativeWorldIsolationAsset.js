// Dedicated detached signed same-card world isolation fixture.
import { sha256Text } from '../shared/crypto/sha256Text.js'
import { runKanataP7NativeWorldIsolationFixture } from './kanataP7NativeWorldIsolationFixture.js'
function requireInput(ok){if(!ok)throw Error('P7_WORLD_ISOLATION_SCOPE_REFUSED')}
function call(op,fields={}){
  const response=JSON.parse(window.P7WorldIsolationFixture.invoke(JSON.stringify({op,...fields})))
  if(response?.ok!==true)throw Error('P7_WORLD_ISOLATION_NATIVE_REFUSED')
  return response.value
}
async function run(){
  const scope=call('scope')
  requireInput(scope&&Object.keys(scope).sort().join(',')==='mode,now,operationKey,request'
    &&scope.mode==='world-isolation-fixture'&&Number.isSafeInteger(scope.now)&&scope.now>=0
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
  const tools={id:()=>`isolation-${scope.operationKey}-${++seq}`,clock:()=>scope.now}
  const receipt=await runKanataP7NativeWorldIsolationFixture({request:scope.request,operation,assertOwner:current,tools})
  current();call('finish',{receipt})
}
void run().catch(error=>{
  const codes=['P7_WORLD_ISOLATION_SCOPE_REFUSED','P7_WORLD_ISOLATION_NATIVE_REFUSED','P7_WORLD_ISOLATION_REFUSED','P7_WORLD_ISOLATION_EXPECTED_DENIAL']
  try{call('fail',{code:codes.includes(error?.message)?error.message:'P7_WORLD_ISOLATION_FIXTURE_FAILED'})}catch{/* native rolls back */}
})
