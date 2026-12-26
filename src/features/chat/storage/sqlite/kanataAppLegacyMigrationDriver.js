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

export async function runKanataAppLegacyMigrationDriver(invoke){
  if(typeof invoke!=='function')throw failure('P7_MIGRATION_DRIVER_REFUSED')
  const call=(op,fields={})=>{
    const response=JSON.parse(invoke(JSON.stringify({op,...fields})))
    if(response?.ok!==true)throw failure(typeof response?.code==='string'&&/^[A-Z0-9_]{1,96}$/.test(response.code)?response.code:'P7_MIGRATION_DRIVER_REFUSED')
    return response.value
  }
  const current=()=>{call('current')}
  const nativeSession={
    async readHeader(){return call('header')},
    async readArchive(key){return call('archive',{key})},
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
