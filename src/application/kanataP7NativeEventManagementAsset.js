// Detached signed owner-scoped event management asset; no provider or writable
// renderer session. The native caller owns the exact plan, cursor and command.
import {sha256Text} from '../shared/crypto/sha256Text.js'
import {runKanataP7NativeEventManagement} from './kanataP7NativeEventManagement.js'
const refused=()=>Error('P7_EVENT_MANAGEMENT_REFUSED')
function call(op,fields={}){
  const response=JSON.parse(window.P7EventManagement.invoke(JSON.stringify({op,...fields})))
  if(response?.ok!==true)throw refused()
  return response.value
}
async function run(){
  const scope=call('scope')
  if(!scope||Object.keys(scope).sort().join(',')!=='key,now,request'||typeof scope.key!=='string'
    ||!/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(scope.key))throw refused()
  let active=false,sequence=0
  const current=()=>call('current')
  const operation={async transaction(fn){
    if(active)throw refused();active=true
    try{
      current()
      const value=await fn({
        async query(sql,args=[]){return call('query',{id:sha256Text(sql),args})},
        async execute(sql,args=[]){return call('execute',{id:sha256Text(sql),args})}
      })
      current();return value
    }finally{active=false}
  }}
  const receipt=await runKanataP7NativeEventManagement({request:scope.request,operation,assertOwner:current,now:scope.now,
    id:()=>`event-management-${scope.key}-${++sequence}`,commandId:`event-management-${scope.key}`})
  current();call('finish',{receipt})
}
void run().catch(()=>{try{call('fail')}catch{/* no event body, account, or credential in logs */}})
