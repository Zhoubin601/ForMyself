// Generate only the app-owned canonical code asset. No fixture inputs.
import {build} from 'esbuild'
import {mkdir,writeFile} from 'node:fs/promises'
import {join} from 'node:path'
import {createHash} from 'node:crypto'

if(!process.argv[2])throw Error('P7_MIGRATION_DRIVER_OUTPUT_REQUIRED')
const result=await build({stdin:{contents:
  "import {runKanataAppLegacyMigrationDriver} from './src/features/chat/storage/sqlite/kanataAppLegacyMigrationDriver.js'; runKanataAppLegacyMigrationDriver(request=>window.KanataAppLegacyMigration.invoke(request)).catch(()=>{});",
  resolveDir:process.cwd(),sourcefile:'kanata-app-legacy-migration-entry.js'},bundle:true,write:false,format:'iife',platform:'browser',target:'es2020',legalComments:'none'})
const bytes=result.outputFiles[0].contents
if(bytes.length<1||bytes.length>2*1024*1024)throw Error('P7_MIGRATION_DRIVER_ASSET_LIMIT')
await mkdir(process.argv[2],{recursive:true})
await writeFile(join(process.argv[2],'kanata-app-legacy-migration-driver.js'),bytes)
const hash=createHash('sha256').update(bytes).digest('hex')
await writeFile(join(process.argv[2],'kanata-app-legacy-migration-driver.sha256'),hash+'\n','ascii')
console.log('P7_APP_MIGRATION_DRIVER_SHA256='+hash)
