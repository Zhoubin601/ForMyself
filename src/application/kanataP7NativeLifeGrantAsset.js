// Dedicated detached signed permission-only fixture. No actual life-data readers or AI.
import { sha256Text } from '../shared/crypto/sha256Text.js'
import { runKanataP7NativeLifeGrantFixture } from './kanataP7NativeLifeGrantFixture.js'
function requireInput(ok){if(!ok)throw Error('P7_LIFE_GRANT_SCOPE_REFUSED')}
function call(op,fields={}){
  const response=JSON.parse(window.P7LifeGrantFixture.invoke(JSON.stringify({op,...fields})))
  if(response?.ok!==true)throw Error('P7_LIFE_GRANT_NATIVE_REFUSED')
  return response.value
}
async function run(){
  const scope=call('scope')
  requireInput(scope&&Object.keys(scope).sort().join(',')==='mode,operationKey,request'
    &&scope.mode==='life-grant-fixture'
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
  const tools={id:()=>`life-grant-${scope.operationKey}-${++seq}`,clock:()=>0}
  const receipt=await runKanataP7NativeLifeGrantFixture({request:scope.request,operation,assertOwner:current,tools})
  current();call('finish',{receipt})
}
void run().catch(error=>{
  const codes=['P7_LIFE_GRANT_SCOPE_REFUSED','P7_LIFE_GRANT_NATIVE_REFUSED','P7_LIFE_GRANT_REFUSED','KANATA_CONTEXT_SCOPE_DENIED','KANATA_LIFE_PERMISSION_DENIED']
  try{call('fail',{code:codes.includes(error?.message)?error.message:'P7_LIFE_GRANT_FIXTURE_FAILED'})}catch{/* native rolls back */}
})
