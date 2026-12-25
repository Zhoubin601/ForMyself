// Signed, detached recurring life projection. No SQL, provider, credentials,
// native storage or DOM; the one-method bridge exposes only a pinned source
// as ordered bounded chunks, current lease and a single bounded result.
import {projectKanataP7NativeRecurringLife} from './kanataP7NativeRecurringLifeProjection.js'
const refused=()=>Error('P7_RECURRING_LIFE_SOURCE_REFUSED')
const need=condition=>{if(!condition)throw refused()}
function call(op,fields={}){
  const result=JSON.parse(window.P7RecurringLifeSource.invoke(JSON.stringify({op,...fields})))
  if(result?.ok!==true)throw refused()
  return result.value
}
async function run(){
  const scope=call('scope')
  need(scope&&Object.keys(scope).sort().join(',')==='absent,length,moduleId,referenceMs,token'
    &&['schedule','todo'].includes(scope.moduleId)&&typeof scope.absent==='boolean'
    &&Number.isSafeInteger(scope.length)&&scope.length>=0&&scope.length<=12*1024*1024
    &&(!scope.absent||scope.length===0)&&Number.isSafeInteger(scope.referenceMs)&&scope.referenceMs>=0
    &&typeof scope.token==='string'&&/^[0-9a-f-]{36}$/.test(scope.token))
  const current=()=>call('current',{token:scope.token})
  let offset=0
  const chunks=[]
  while(offset<scope.length){
    current()
    const length=Math.min(32768,scope.length-offset)
    const chunk=call('chunk',{token:scope.token,offset,length})
    need(typeof chunk==='string'&&chunk.length===length)
    chunks.push(chunk);offset+=length
  }
  current()
  const projection=await projectKanataP7NativeRecurringLife({moduleId:scope.moduleId,raw:scope.absent?null:chunks.join(''),
    referenceMs:scope.referenceMs,assertCurrent:current})
  current()
  need(JSON.stringify(projection).length<=12000)
  call('finish',{token:scope.token,moduleId:scope.moduleId,projection})
}
void run().catch(()=>{try{call('fail')}catch{/* owner refuses without logging source */}})
