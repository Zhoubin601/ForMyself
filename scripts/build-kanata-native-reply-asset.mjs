import { build } from 'esbuild'
import { mkdir, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { CARD_IMPORT_STATEMENT_IDS } from './kanata-native-card-statements.mjs'

const output = process.argv[2]
if (!output) throw new Error('Native reply asset output directory required')
const bundle = await build({
  entryPoints: ['src/application/kanataSqliteNativeReplyAsset.js'],
  bundle: true, platform: 'browser', format: 'iife', write: false, target: 'chrome100',
})
if (bundle.outputFiles.length !== 1) throw new Error('Expected one detached native reply asset')
await mkdir(output, { recursive: true })
await writeFile(join(output, 'kanata-sqlite-native-reply.js'), bundle.outputFiles[0].contents)

// Separate signed card import asset. It cannot use the reply host bridge.
const card = await build({
  entryPoints: ['src/application/kanataP7NativeCardImportAsset.js'],
  bundle: true, platform: 'browser', format: 'iife', write: false, target: 'chrome100',
})
if (card.outputFiles.length !== 1) throw new Error('Expected one detached native card import asset')
await writeFile(join(output, 'kanata-sqlite-native-card.js'), card.outputFiles[0].contents)
await writeFile(join(output, 'kanata-sqlite-native-card-statements.json'), JSON.stringify(CARD_IMPORT_STATEMENT_IDS))
