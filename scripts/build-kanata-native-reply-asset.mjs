import { build } from 'esbuild'
import { mkdir, writeFile } from 'node:fs/promises'
import { join } from 'node:path'

const output = process.argv[2]
if (!output) throw new Error('Native reply asset output directory required')
const bundle = await build({
  entryPoints: ['src/application/kanataSqliteNativeReplyAsset.js'],
  bundle: true, platform: 'browser', format: 'iife', write: false, target: 'chrome100',
})
if (bundle.outputFiles.length !== 1) throw new Error('Expected one detached native reply asset')
await mkdir(output, { recursive: true })
await writeFile(join(output, 'kanata-sqlite-native-reply.js'), bundle.outputFiles[0].contents)
