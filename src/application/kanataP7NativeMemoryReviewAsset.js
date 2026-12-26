// Signed native-owned actual protected L3 candidate review. No renderer registration,
// provider credentials, transport or arbitrary SQL.
import {sha256Text} from '../shared/crypto/sha256Text.js'
import {runKanataP7NativeMemoryReview} from './kanataP7NativeMemoryReview.js'
const refused=()=>Error('P7_NATIVE_MEMORY_REVIEW_REFUSED')
function call(op,fields={}){
  const response=JSON.parse(window.P7MemoryReview.invoke(JSON.stringify({op,...fields})))
  if(response?.ok!==true)throw refused()
  return response.value
}
async function run(){
  const scope=call('scope')
  if(!scope||Object.keys(scope).sort().join(',')!=='key,now,request'||typeof scope.key!=='string'
    ||!/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(scope.key))throw refused()
  let active=false,seq=0
  const current=()=>call('current')
  const operation={async transaction(fn){
    if(active)throw refused();active=true
    try{
      current();const result=await fn({
        async query(sql,args=[]){return call('query',{id:sha256Text(sql),args})},
        async execute(sql,args=[]){return call('execute',{id:sha256Text(sql),args})},
      });current();return result
    }finally{active=false}
  }}
  const receipt=await runKanataP7NativeMemoryReview({request:scope.request,operation,assertOwner:current,now:scope.now,
    id:()=>`native-memory-review-actual-${scope.key}-${++seq}`})
  current();call('finish',{receipt})
}
void run().catch(()=>{try{call('fail',{code:'P7_NATIVE_MEMORY_REVIEW_REFUSED'})}catch{/* no context details */}})
