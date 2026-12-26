// Detached fixed candidate-event operation asset. Only native-owned preview
// state may authorize confirmation; no provider or renderer-generated SQL.
import {sha256Text} from '../shared/crypto/sha256Text.js'
import {runKanataP7NativeCandidateEvent} from './kanataP7NativeCandidateEvent.js'
const refused=()=>Error('P7_CANDIDATE_EVENT_REFUSED')
function call(op,fields={}){
  const value=JSON.parse(window.P7CandidateEvent.invoke(JSON.stringify({op,...fields})))
  if(value?.ok!==true)throw refused()
  return value.value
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
      current();const value=await fn({
        async query(sql,args=[]){return call('query',{id:sha256Text(sql),args})},
        async execute(sql,args=[]){return call('execute',{id:sha256Text(sql),args})}
      });current();return value
    }finally{active=false}
  }}
  const result=await runKanataP7NativeCandidateEvent({request:scope.request,operation,assertOwner:current,now:scope.now,id:()=>`candidate-event-${scope.key}-${++sequence}`})
  current();call('finish',{receipt:result})
}
void run().catch(()=>{try{call('fail')}catch{/* redacted */}})
