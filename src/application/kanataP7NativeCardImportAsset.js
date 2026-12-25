// Dedicated detached asset; not a renderer/native registration or a general
// database bridge. Signed native host must authenticate and provide this exact
// mode, own the SQLite transaction, accept only its fixed card statement IDs
// and supply bytes from an authorized source. Initial rehearsal is bounded.
import { decodeCardBase64 } from '../features/chat/cards/characterCardImport.js'
import { importKanataP7NativeCard } from './kanataP7NativeCardImport.js'
import { sha256Text } from '../shared/crypto/sha256Text.js'

const CHUNK=196608, MAX_REHEARSAL_BYTES=8*1024*1024
const LARGE_VERSION='accb231ee0d1bdd5b63045696be79007922891e27b39880a9953fad68a916ffb'
const EXTENDED_VERSION='776261b5b8702878ca9cfb4aff275644de36f6b66a3bf82acac191a4b47bb212'
function requireInput(ok){if(!ok)throw Object.assign(Error('P7_CARD_IMPORT_SCOPE_REFUSED'),{code:'P7_CARD_IMPORT_SCOPE_REFUSED'})}
function call(op, fields={}){
  const reply=JSON.parse(window.P7CardImportFixture.invoke(JSON.stringify({op,...fields})))
  if(reply?.ok!==true)throw Object.assign(Error('P7_CARD_IMPORT_NATIVE_REFUSED'),{code:'P7_CARD_IMPORT_NATIVE_REFUSED'})
  return reply.value
}
async function run(){
  const scope=call('scope')
  const keys=['byteLength','fileName','mimeType','mode','now','operationKey','sourceDigest']
  requireInput(scope&&Object.keys(scope).sort().join(',')===keys.join(',')
    &&scope.mode==='card-import-rehearsal'&&Number.isSafeInteger(scope.byteLength)
    &&scope.byteLength>0&&scope.byteLength<=MAX_REHEARSAL_BYTES
    &&typeof scope.fileName==='string'&&scope.fileName.length<=200
    &&typeof scope.mimeType==='string'&&scope.mimeType.length<=80
    &&typeof scope.operationKey==='string'&&/^[0-9a-f-]{36}$/.test(scope.operationKey)
    &&Number.isSafeInteger(scope.now)&&scope.now>=0
    &&typeof scope.sourceDigest==='string'&&/^[0-9a-f]{64}$/.test(scope.sourceDigest))
  const current=()=>call('current')
  const length=Math.ceil(scope.byteLength/3)*4,parts=[]
  // Every sourceChunk is checked before and after on the pinned native
  // worker. Avoid a second round-trip per chunk; keep explicit boundary checks.
  current()
  for(let offset=0;offset<length;offset+=CHUNK){
    const count=Math.min(CHUNK,length-offset)
    const part=call('sourceChunk',{offset,count})
    requireInput(typeof part==='string'&&part.length===count&&/^[A-Za-z0-9+/]*={0,2}$/.test(part)
      &&(offset+count===length||!part.includes('=')))
    parts.push(part)
  }
  current()
  const bytes=decodeCardBase64(parts.join(''))
  requireInput(bytes.length===scope.byteLength)
  let seq=0,inTransaction=false
  const operation={
    async transaction(action){
      requireInput(!inTransaction);inTransaction=true
      try{
        current()
        const result=await action({
          async query(sql,args=[]){return call('query',{id:sha256Text(sql),args})},
          async execute(sql,args=[]){
            const id=sha256Text(sql)
            if(id!==LARGE_VERSION&&id!==EXTENDED_VERSION)return call('execute',{id,args})
            requireInput(args.length===(id===EXTENDED_VERSION?124:82))
            call('beginLarge',{id})
            for(let index=0;index<args.length;index++)call('largeArg',{index,value:args[index]})
            return call('finishLarge')
          },
        })
        current();return result
      }finally{inTransaction=false}
    },
  }
  const receipt=await importKanataP7NativeCard({bytes,fileName:scope.fileName,mimeType:scope.mimeType,
    sourceDigest:scope.sourceDigest,operation,assertOwner:current,nativeStatementGuards:true,
    options:{key:scope.operationKey,now:scope.now,timeZone:'UTC',idFactory:kind=>kind+'-'+scope.operationKey+'-'+(++seq)}})
  current();call('finish',{receipt})
}
void run().catch(error=>{
  const allowed=['P7_CARD_IMPORT_SCOPE_REFUSED','P7_CARD_IMPORT_NATIVE_REFUSED','P7_CARD_IMPORT_REFUSED']
  try{call('fail',{code:allowed.includes(error?.code)?error.code:'P7_CARD_IMPORT_FAILED'})}catch{/* Native host must roll back. */}
})
