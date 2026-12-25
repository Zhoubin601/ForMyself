import { createHash } from 'node:crypto'
import { fileURLToPath } from 'node:url'
import { resolve, join } from 'node:path'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { kanataSqliteFixture, kanataFixtureCommands } from '../tests/helpers/kanataSqliteFixture.js'

import { buildPresetSeedPlan } from './build-kanata-p7-preset-fixture.mjs'

import { growthSeedSql } from '../docs/qa/kanata-sqlite-m4/fixture.mjs'

export function createP7SendFixture() {
  const data = kanataSqliteFixture()
  const conversation = data.conversations.find(item => item.type === 'private')
  if (!conversation) throw new Error('A deterministic private fixture conversation is required')
  const world = data.worlds.find(item => item.id === conversation.worldId)
  const tables = new Set(['worlds','character_cards','card_versions','world_identities','character_instances','conversations','conversation_participants'])
  const commands = []
  for (const command of kanataFixtureCommands(data)) {
    const match = /^INSERT INTO ([a-z_]+)\(([a-z_,]+)\)/.exec(command.sql)
    if (!match || !tables.has(match[1])) continue
    const [, table, rawCols] = match
    const cols = rawCols.split(',')
    const index = col => cols.indexOf(col)
    const params = [...command.parameters]
    if (index('world_id') >= 0 && params[index('world_id')] !== world.id) continue
    if (table === 'worlds') {
      if (params[index('id')] !== world.id) continue
      params[index('name')] = 'P7 Send QA World'
    }
    if (table === 'conversations') {
      if (params[index('id')] !== conversation.id) continue
      params[index('title')] = 'P7 Send QA Conversation'
    }
    if (table === 'conversation_participants' && params[index('conversation_id')] !== conversation.id) continue
    if (table === 'world_identities') params[index('user_id')] = '__P7_ACTIVE_DATASET_OWNER__'
    commands.push({ sql: command.sql, params })
  }
  const sender = data.identities.find(item => item.worldId === world.id && conversation.participantIds.includes(item.id))
  if (!sender) throw new Error('A scoped fixture sender is required')
  return { worldId: world.id, conversationId: conversation.id, conversationRevision: conversation.revision,
    senderId: sender.id, senderName: sender.displayName, commands, readQuery100k: {
    sql: growthSeedSql, seedArgs: [100000, conversation.id, world.id, conversation.id, sender.id],
  } }
}
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const output = process.argv[2]
  if (!output) throw new Error('Test APK asset directory required')
  await mkdir(output, { recursive: true })
  await writeFile(join(output, 'kanata-p7-send-fixture.json'), JSON.stringify(createP7SendFixture()) + '\n', 'utf8')
  await writeFile(join(output, 'kanata-p7-default-preset-v1.json'), JSON.stringify(buildPresetSeedPlan()) + '\n', 'utf8')
  // Only the fixed synthetic ciphertext, never its metadata or fixture credentials.
  const kpb1 = await readFile(new URL('../docs/qa/kanata-sqlite-m6/portable/node_interop_populated.kpb1', import.meta.url))
  if (kpb1.length !== 4292 || createHash('sha256').update(kpb1).digest('hex') !==
      'e2c53f578a5bb5e60f949b7983eefab11becb6433604ca73a8f75af30ce61dcb') {
    throw new Error('Unexpected P7 synthetic KPB1 fixture identity')
  }
  await writeFile(join(output, 'kanata-p7-interop-ciphertext.kpb1'), kpb1)
}
