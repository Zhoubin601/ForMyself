// Native-owned detached WebView candidate. This module has no native authority,
// password, path, fixture records, publication operation, or interruption hook.
// The same M5 importer owns its schema/migration transaction and source checks.
import {sha256Text} from '../../../../shared/crypto/sha256Text.js'
import {migrateKanataSchema} from './kanataSchemaMigrator.js'
import {createKanataSessionDataMigrator} from './kanataDataMigrator.js'
import {createKanataNativeMigrationSource} from './kanataNativeMigrationSource.js'

const pragmaQueries = new Map([
  ['PRAGMA user_version','SELECT user_version FROM pragma_user_version'],
  ['PRAGMA application_id','SELECT application_id FROM pragma_application_id'],
  ['PRAGMA foreign_keys','SELECT foreign_keys FROM pragma_foreign_keys'],
  ['PRAGMA foreign_key_check','SELECT * FROM pragma_foreign_key_check'],
  ['PRAGMA integrity_check','SELECT integrity_check FROM pragma_integrity_check'],
])
const failure=code=>Object.assign(Error(code),{code})

// Signed source limit is the existing native candidate bound, not a release
// profile. Chunk framing avoids escaping a valid bounded header into an
// oversized single JavascriptInterface JSON string and does not weaken Auth.
export const SIGNED_MIGRATION_SOURCE_BYTES=2*1024*1024
export const PRODUCT_MIGRATION_PRIMARY_BYTES=24*1024*1024
const SOURCE_CHUNK_BYTES=64*1024
const uuid=value=>typeof value==='string'&&/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(value)
const hex=value=>typeof value==='string'&&/^[a-f0-9]{64}$/.test(value)
const exact=(object,keys)=>object&&typeof object==='object'&&!Array.isArray(object)&&Object.keys(object).sort().join(',')===keys
function readFrame(call,receipt,bound,validate){
  const ticket=receipt?.ticket
  let bytes
  let completed=false
  try{
    if(!validate(receipt)||!uuid(ticket)||!hex(receipt.sha256)
       ||!Number.isSafeInteger(receipt.bytes)||receipt.bytes<=0||receipt.bytes>bound)
      throw failure('P7_MIGRATION_SOURCE_FRAME_INVALID')
    bytes=new Uint8Array(receipt.bytes)
    for(let offset=0;offset<bytes.length;){
      const length=Math.min(SOURCE_CHUNK_BYTES,bytes.length-offset)
      const chunk=call('source-chunk',{ticket,offset,length})
      if(!exact(chunk,'data,offset,ticket')||chunk.ticket!==ticket||chunk.offset!==offset
          ||typeof chunk.data!=='string'||chunk.data.length!==4*Math.ceil(length/3)
          ||!/^[A-Za-z0-9+/]*={0,2}$/.test(chunk.data))throw failure('P7_MIGRATION_SOURCE_FRAME_INVALID')
      let raw
      try{raw=atob(chunk.data)}catch{throw failure('P7_MIGRATION_SOURCE_FRAME_INVALID')}
      if(raw.length!==length||btoa(raw)!==chunk.data)throw failure('P7_MIGRATION_SOURCE_FRAME_INVALID')
      for(let i=0;i<length;i++)bytes[offset+i]=raw.charCodeAt(i)
      offset+=length
    }
    let json
    try{json=new TextDecoder('utf-8',{fatal:true,ignoreBOM:true}).decode(bytes)}catch{throw failure('P7_MIGRATION_SOURCE_FRAME_INVALID')}
    if(sha256Text(json)!==receipt.sha256)throw failure('P7_MIGRATION_SOURCE_FRAME_CHANGED')
    call('source-finish',{ticket})
    completed=true
    return json
  }finally{
    bytes?.fill(0)
    if(!completed&&uuid(ticket))try{call('source-cancel',{ticket})}catch{/* Native owner revokes/wipes on refusal. */}
  }
}
export function readKanataMigrationSourceChunks(call,op,fields={}){
  if(op!=='header-open'&&op!=='archive-open')throw failure('P7_MIGRATION_SOURCE_FRAME_INVALID')
  const receipt=call(op,fields),header=op==='header-open'
  // Only native product primary receipts carry this profile. Native already
  // pins and authenticates the source under its product authority. An archive
  // or ordinary signed receipt never receives a larger frame allowance.
  const product=header&&receipt?.primaryProfile==='product-primary-v1'
  const json=readFrame(call,receipt,product?PRODUCT_MIGRATION_PRIMARY_BYTES:SIGNED_MIGRATION_SOURCE_BYTES,r=>
    exact(r,header?(product?'archiveCount,bytes,dataset,primaryFingerprint,primaryProfile,sha256,ticket,version':
      'archiveCount,bytes,dataset,primaryFingerprint,sha256,ticket,version'):'bytes,key,primaryFingerprint,sha256,ticket')
      &&hex(r.primaryFingerprint)&&(header||(hex(r.key)&&r.key===fields.key)))
  return header?{primaryFingerprint:receipt.primaryFingerprint,dataset:receipt.dataset,version:receipt.version,archiveCount:receipt.archiveCount,json}
    :{primaryFingerprint:receipt.primaryFingerprint,key:receipt.key,json}
}

// A fixed-catalog verification query may span several individually bounded
// encrypted source pages. Keep old small-array fast path; frame large results
// into small row groups with an explicit per-group byte bound, not a new
// production source capacity. A single JSON row may contain escaped extensions.
const QUERY_GROUP_BYTES=4*1024*1024
const MAX_QUERY_ROWS=1025
export function readKanataMigrationQuery(call,id,args){
  const response=call('query',{id,args})
  const validRow=row=>row&&typeof row==='object'&&!Array.isArray(row)
  if(Array.isArray(response)){
    if(response.length>MAX_QUERY_ROWS||!response.every(validRow))throw failure('P7_MIGRATION_QUERY_FRAME_INVALID')
    return response
  }
  const ticket=response?.ticket
  const rows=[]
  let completed=false
  try{
    if(!exact(response,'count,framed,ticket')||response.framed!==true||!uuid(ticket)
       ||!Number.isSafeInteger(response.count)||response.count<=0||response.count>MAX_QUERY_ROWS)
      throw failure('P7_MIGRATION_QUERY_FRAME_INVALID')
    while(rows.length<response.count){
      const offset=rows.length
      const frame=call('query-next',{ticket,offset})
      const json=readFrame(call,frame,QUERY_GROUP_BYTES,r=>
        exact(r,'bytes,count,offset,queryTicket,sha256,ticket')&&r.queryTicket===ticket&&r.offset===offset
          &&Number.isSafeInteger(r.count)&&r.count>0&&r.count<=response.count-offset)
      let page
      try{page=JSON.parse(json)}catch{throw failure('P7_MIGRATION_QUERY_FRAME_INVALID')}
      if(!Array.isArray(page)||page.length!==frame.count||!page.every(validRow))
        throw failure('P7_MIGRATION_QUERY_FRAME_INVALID')
      rows.push(...page)
    }
    call('query-finish',{ticket})
    completed=true
    return rows
  }finally{
    if(!completed&&uuid(ticket))try{call('query-cancel',{ticket})}catch{/* Native owner revokes on refusal. */}
  }
}

// A normalized unknown extension can require a second JSON escape for a
// bound SQL parameter. Keep signed source caps unchanged; transport only
// oversized arguments for a single already catalog-bound write.
const EXECUTE_ARGUMENT_BYTES=4*1024*1024
const EXECUTE_FAST_BYTES=2*1024*1024
export function executeKanataMigrationCommand(call,id,args){
  if(!hex(id)||!Array.isArray(args))throw failure('P7_MIGRATION_EXECUTE_FRAME_INVALID')
  const json=JSON.stringify(args)
  // UTF-8 is at most three bytes per UTF-16 code unit; leave headroom for
  // operation and fixed catalog ID to avoid encoding normal small writes.
  if(json.length*3+128<=EXECUTE_FAST_BYTES)return call('execute',{id,args})
  const bytes=new TextEncoder().encode(json)
  let ticket,completed=false
  try{
    if(bytes.length+128<=EXECUTE_FAST_BYTES)return call('execute',{id,args})
    if(bytes.length<=0||bytes.length>EXECUTE_ARGUMENT_BYTES)throw failure('P7_MIGRATION_EXECUTE_FRAME_INVALID')
    const receipt=call('execute-open',{id,bytes:bytes.length,sha256:sha256Text(json)})
    ticket=receipt?.ticket
    if(!exact(receipt,'ticket')||!uuid(ticket))throw failure('P7_MIGRATION_EXECUTE_FRAME_INVALID')
    for(let offset=0;offset<bytes.length;){
      const length=Math.min(SOURCE_CHUNK_BYTES,bytes.length-offset)
      // Fixed bounded slices; avoid spreading a large array onto the JS stack.
      let raw=''
      for(let i=offset;i<offset+length;i++)raw+=String.fromCharCode(bytes[i])
      const acknowledgement=call('execute-chunk',{ticket,offset,length,data:btoa(raw)})
      if(!exact(acknowledgement,'offset,ticket')||acknowledgement.ticket!==ticket||acknowledgement.offset!==offset+length)
        throw failure('P7_MIGRATION_EXECUTE_FRAME_INVALID')
      offset+=length
    }
    const result=call('execute-finish',{ticket})
    completed=true
    return result
  }finally{
    bytes.fill(0)
    if(!completed&&uuid(ticket))try{call('execute-cancel',{ticket})}catch{/* Native owner revokes on refusal. */}
  }
}

export async function runKanataAppLegacyMigrationDriver(invoke){
  if(typeof invoke!=='function')throw failure('P7_MIGRATION_DRIVER_REFUSED')
  const call=(op,fields={})=>{
    const response=JSON.parse(invoke(JSON.stringify({op,...fields})))
    if(response?.ok!==true)throw failure(typeof response?.code==='string'&&/^[A-Z0-9_]{1,96}$/.test(response.code)?response.code:'P7_MIGRATION_DRIVER_REFUSED')
    return response.value
  }
  const current=()=>{call('current')}
  const nativeSession={
    async readHeader(){return readKanataMigrationSourceChunks(call,'header-open')},
    async readArchive(key){return readKanataMigrationSourceChunks(call,'archive-open',{key})},
    async verifyAll(){return call('verify-source')},
  }
  const operation={
    async transaction(action){
      call('begin')
      try{
        const result=await action({
          async query(sql,args=[]){return readKanataMigrationQuery(call,sha256Text(pragmaQueries.get(sql)??sql),args)},
          async execute(sql,args=[]){return executeKanataMigrationCommand(call,sha256Text(sql),args)},
        })
        call('commit')
        return result
      }catch(error){
        try{call('rollback')}catch{/* Native close also rolls back and revokes. */}
        throw error
      }
    },
  }
  try{
    current()
    const source=createKanataNativeMigrationSource({nativeSession,syntheticOnly:true,assertCurrent:current})
    const importer=createKanataSessionDataMigrator({operation,source,syntheticOnly:true,assertCurrent:current,batchSize:50})
    await migrateKanataSchema(operation)
    const completed=await importer.migrate()
    if(!['complete','already-complete'].includes(completed.status))throw failure('P7_MIGRATION_RESULT_MISMATCH')
    current()
    call('finish',{sourceFingerprint:completed.sourceFingerprint,counts:completed.counts,verifiedTableCount:completed.verifiedTableCount})
    return completed
  }catch(error){
    const code=typeof error?.code==='string'&&/^[A-Z0-9_]{1,96}$/.test(error.code)?error.code:'P7_MIGRATION_DEVICE_FAILED'
    try{call('fail',{code})}catch{/* Detached caller will revoke and refuse. */}
    throw failure(code)
  }
}
