// Detached, exact bounded message revision protocol. No native registration.
import { reviseKanataP7NativeMessage } from './kanataP7NativeMessageRevision.js'
import { sha256Text } from '../shared/crypto/sha256Text.js'

function requireInput(ok){if(!ok)throw Error('P7_MESSAGE_REVISION_SCOPE_REFUSED')}
function call(op,fields={}){
  const response=JSON.parse(window.P7MessageRevisionFixture.invoke(JSON.stringify({op,...fields})))
  if(response?.ok!==true)throw Error('P7_MESSAGE_REVISION_NATIVE_REFUSED')
  return response.value
}
async function run(){
  const scope=call('scope')
  requireInput(scope&&Object.keys(scope).sort().join(',')==='mode,now,operationKey,request,scope'
    &&scope.mode==='message-revision-rehearsal'
    &&scope.scope&&Object.keys(scope.scope).sort().join(',')==='conversationId,worldId'
    &&Number.isSafeInteger(scope.now)&&scope.now>=0
    &&typeof scope.operationKey==='string'&&/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(scope.operationKey))
  let seq=0,active=false
  const current=()=>call('current')
  const operation={
    async transaction(action){
      requireInput(!active);active=true
      try{
        current()
        const result=await action({
          async query(sql,args=[]){return call('query',{id:sha256Text(sql),args})},
          async execute(sql,args=[]){return call('execute',{id:sha256Text(sql),args})},
        })
        current();return result
      }finally{active=false}
    },
  }
  const receipt=await reviseKanataP7NativeMessage({request:scope.request,pinnedScope:scope.scope,operation,assertOwner:current,
    tools:{id:()=>`revision-${scope.operationKey}-${++seq}`,clock:()=>scope.now}})
  current();call('finish',{receipt})
}
void run().catch(error=>{
  const codes=['P7_MESSAGE_REVISION_SCOPE_REFUSED','P7_MESSAGE_REVISION_NATIVE_REFUSED','P7_MESSAGE_REVISION_REFUSED',
    'KANATA_MESSAGE_REVISION_CONFLICT','EVENT_DEPENDENCY_UNCERTAIN']
  try{call('fail',{code:codes.includes(error?.message)?error.message:'P7_MESSAGE_REVISION_FAILED'})}catch{/* native owner rolls back */}
})
