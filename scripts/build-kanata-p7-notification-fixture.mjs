// This asset is packaged only in the signed ordinary instrumentation APK.
import {build} from 'esbuild'
import {mkdir,writeFile} from 'node:fs/promises'
import {join} from 'node:path'
const output=process.argv[2]
if(!output)throw Error('P7 notification test asset output required')
const result=await build({
  entryPoints:['docs/qa/kanata-continuous/p7/ordinary-notification-platform-device.js'],
  bundle:true,platform:'browser',format:'iife',target:'chrome100',minify:true,write:false,
})
if(result.outputFiles.length!==1||result.outputFiles[0].contents.length>262144)
  throw Error('Unexpected P7 notification test asset size')
await mkdir(output,{recursive:true})
await writeFile(join(output,'kanata-p7-notification-platform-test.js'),result.outputFiles[0].contents)
