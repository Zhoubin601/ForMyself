// Native signed one-use role controls. Fixed repository statements only.
import {sha256Text} from '../shared/crypto/sha256Text.js'
import {runKanataP7NativeRoleControls} from './kanataP7NativeRoleControls.js'
const refused=()=>Error('P7_ROLE_CONTROL_REFUSED')
function call(op,fields={}){
  const result=JSON.parse(window.P7RoleControls.invoke(JSON.stringify({op,...fields})))
  if(result?.ok!==true)throw refused()
  return result.value
}
async function run(){
  const scope=call('scope')
  if(!scope||Object.keys(scope).sort().join(',')!=='key,request'||typeof scope.key!=='string'||!/^[0-9a-f-]{36}$/.test(scope.key))throw refused()
  let active=false,seq=0
  const current=()=>call('current')
  const operation={async transaction(action){
    if(active)throw refused();active=true
    try{
      current();const value=await action({
        async query(sql,args=[]){return call('query',{id:sha256Text(sql),args})},
        async execute(sql,args=[]){return call('execute',{id:sha256Text(sql),args})}
      });current();return value
    }finally{active=false}
  }}
  const receipt=await runKanataP7NativeRoleControls({request:scope.request,operation,assertOwner:current,tools:{id:()=>`role-grant-${scope.key}-${++seq}`,clock:()=>0}})
  current();call('finish',{receipt})
}
void run().catch(()=>{try{call('fail')}catch{/* fail without source or credential details */}})
