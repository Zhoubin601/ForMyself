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
const SOURCE_CHUNK_BYTES=64*1024
const uuid=value=>typeof value==='string'&&/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(value)
const hex=value=>typeof value==='string'&&/^[a-f0-9]{64}$/.test(value)
const exact=(object,keys)=>object&&typeof object==='object'&&!Array.isArray(object)&&Object.keys(object).sort().join(',')===keys
export function readKanataMigrationSourceChunks(call,op,fields={}){
  if(op!=='header-open'&&op!=='archive-open')throw failure('P7_MIGRATION_SOURCE_FRAME_INVALID')
  const receipt=call(op,fields)
  const ticket=receipt?.ticket
  let bytes
  let completed=false
  try{
    const header=op==='header-open'
    if(!exact(receipt,header?'archiveCount,bytes,dataset,primaryFingerprint,sha256,ticket,version':'bytes,key,primaryFingerprint,sha256,ticket')
       ||!uuid(ticket)||!hex(receipt.sha256)||!hex(receipt.primaryFingerprint)
       ||!Number.isSafeInteger(receipt.bytes)||receipt.bytes<=0||receipt.bytes>SIGNED_MIGRATION_SOURCE_BYTES
       ||(!header&&(!hex(receipt.key)||receipt.key!==fields.key)))throw failure('P7_MIGRATION_SOURCE_FRAME_INVALID')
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
    return header?{primaryFingerprint:receipt.primaryFingerprint,dataset:receipt.dataset,version:receipt.version,archiveCount:receipt.archiveCount,json}
      :{primaryFingerprint:receipt.primaryFingerprint,key:receipt.key,json}
  }finally{
    bytes?.fill(0)
    if(!completed&&uuid(ticket))try{call('source-cancel',{ticket})}catch{/* Native owner revokes/wipes on refusal. */}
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
          async query(sql,args=[]){return call('query',{id:sha256Text(pragmaQueries.get(sql)??sql),args})},
          async execute(sql,args=[]){return call('execute',{id:sha256Text(sql),args})},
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
