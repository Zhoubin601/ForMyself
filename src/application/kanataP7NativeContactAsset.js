// Detached signed contact lifecycle fixture. No OS notification call here:
// every phase must return to its native owner and commit before dispatch.
import {sha256Text} from '../shared/crypto/sha256Text.js'
import {runKanataP7NativeContactFixture} from './kanataP7NativeContactFixture.js'
function need(x){if(!x)throw Error('P7_CONTACT_SCOPE_REFUSED')}
function call(op,fields={}){
  const answer=JSON.parse(window.P7ContactFixture.invoke(JSON.stringify({op,...fields})))
  if(answer?.ok!==true)throw Error('P7_CONTACT_NATIVE_REFUSED')
  return answer.value
}
async function run(){
  const scope=call('scope')
  need(scope&&Object.keys(scope).sort().join(',')==='mode,operationKey,request'
    &&scope.mode==='contact-lifecycle-fixture'
    &&typeof scope.operationKey==='string'&&/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(scope.operationKey))
  let active=false,seq=0
  const current=()=>call('current')
  const operation={async transaction(work){
    need(!active);active=true
    try{
      current()
      const result=await work({
        async query(sql,args=[]){return call('query',{id:sha256Text(sql),args})},
        async execute(sql,args=[]){return call('execute',{id:sha256Text(sql),args})},
      })
      current();return result
    }finally{active=false}
  }}
  const receipt=await runKanataP7NativeContactFixture({request:scope.request,operation,assertOwner:current,
    tools:{id:()=>`contact-${scope.operationKey}-${++seq}`,clock:()=>scope.request.now}})
  current();call('finish',{receipt})
}
void run().catch(error=>{
  const codes=['P7_CONTACT_SCOPE_REFUSED','P7_CONTACT_NATIVE_REFUSED','P7_CONTACT_FIXTURE_REFUSED','CONTACT_NOTIFICATION_DISABLED','CONTACT_NOTIFICATION_TRANSITION_REFUSED']
  try{call('fail',{code:codes.includes(error?.message)?error.message:'P7_CONTACT_FIXTURE_FAILED'})}catch{/* native rolls back */}
})
