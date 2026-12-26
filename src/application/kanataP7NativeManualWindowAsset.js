// Signed native-owned one-window deterministic rule asset. It cannot call a
// provider, system notification or arbitrary SQL; the native host fixes scope.
import {sha256Text} from '../shared/crypto/sha256Text.js'
import {runKanataP7NativeManualWindow} from './kanataP7NativeManualWindow.js'
const refused=()=>Error('P7_MANUAL_WINDOW_REFUSED')
function call(op,fields={}){
  const response=JSON.parse(window.P7ManualWindow.invoke(JSON.stringify({op,...fields})))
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
        async execute(sql,args=[]){return call('execute',{id:sha256Text(sql),args})}
      });current();return result
    }finally{active=false}
  }}
  const receipt=await runKanataP7NativeManualWindow({request:scope.request,operation,assertOwner:current,now:scope.now,
    id:()=>`manual-window-${scope.key}-${++seq}`})
  current();call('finish',{receipt})
}
void run().catch(()=>{try{call('fail')}catch{/* no source or credential details */}})
