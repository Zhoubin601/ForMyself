// Host-only generator bundling docs/qa/kanata-sqlite-m7/full-coverage-probe.mjs for androidTest.
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { readFile, writeFile } from 'node:fs/promises'
import path from 'node:path'
import { build } from 'esbuild'
import { parse, compileScript } from '@vue/compiler-sfc'
import { m2Fixture, m2FixtureCommands } from '../../../tests/helpers/kanataSqliteM2Fixture.js'
import { kanataFixtureCommands, kanataSqliteFixture } from '../../../tests/helpers/kanataSqliteFixture.js'
import { growthSeedSql } from '../kanata-sqlite-m4/fixture.mjs'

const [candidate, output, manifestPath] = process.argv.slice(2)
assert.match(candidate ?? '', /^[a-f0-9]{40}$/)
assert(output && manifestPath)
const hash = value => createHash('sha256').update(value).digest('hex')

const fixture = m2Fixture()
const commands = m2FixtureCommands(fixture)
const w1Scope = { worldId: fixture.messages[0].worldId, conversationId: fixture.messages[0].conversationId }
const w1Group = fixture.conversations.find(c => c.worldId === w1Scope.worldId && c.type === 'group')
const w1Sender = fixture.identities.find(i => i.worldId === w1Scope.worldId)
const w1Instances = fixture.instances.filter(i => i.worldId === w1Scope.worldId)
const rootInstId = fixture.effects.find(e => e.eventId === 'event-one').targetId
const w1Actor = w1Instances.find(i => i.id !== rootInstId)
const w1ActorPeer = w1Instances.find(i => i.id !== rootInstId && i.id !== w1Actor.id)
const w1Rel = fixture.relationships.find(r => r.worldId === w1Scope.worldId && r.fromId === w1Actor.id && r.toId === w1ActorPeer.id)

const w2World = fixture.worlds.find(w => w.id !== w1Scope.worldId)
const w2Priv = fixture.conversations.find(c => c.worldId === w2World.id && c.type === 'private')
const w2Sender = fixture.identities.find(i => i.worldId === w2World.id)
const w2Actor = fixture.instances.find(i => i.worldId === w2World.id)
assert(w1Group && w1Sender && w1Actor && w1Rel && w2World && w2Priv && w2Sender && w2Actor)

const w2InitMemories = fixture.memories.filter(m => m.worldId === w2World.id).length
const w2InitEvents = fixture.events.filter(e => e.worldId === w2World.id).length

const migratorBase = kanataSqliteFixture()
migratorBase.messages = []
migratorBase.memories = []
migratorBase.events = []
migratorBase.effects = []
migratorBase.effectBaselines = []
migratorBase.tasks = []
migratorBase.messageAudits = []
migratorBase.eventAudits = []

const recipes = { migratorBaseJson: JSON.stringify(migratorBase) }
const fingerprints = {}

for (const scale of [1000, 10000, 100000]) {
  const recipe = {
    generator: 'M2 fixture + M4 growthSeedSql',
    scale,
    commands,
    scope: w1Scope,
    groupScope: { worldId: w1Group.worldId, conversationId: w1Group.id },
    senderId: w1Sender.id,
    actorId: w1Actor.id,
    actorRootInstanceId: rootInstId,
    dependentRootMessageId: fixture.messages[0].id,
    relationshipId: w1Rel.id,
    relationshipParticipants: [w1Rel.fromId, w1Rel.toId],
    otherWorldId: w2World.id,
    otherWorldScope: { worldId: w2World.id, conversationId: w2Priv.id },
    otherWorldSenderId: w2Sender.id,
    otherWorldInstanceId: w2Actor.id,
    otherWorldInstanceJson: JSON.stringify(w2Actor),
    otherWorldInitialMemories: w2InitMemories,
    otherWorldInitialEvents: w2InitEvents,
    growthSeedSql,
    seedArgs: [scale, w1Scope.conversationId, w1Scope.worldId, w1Scope.conversationId, w1Sender.id],
  }
  const batch = Array.from({ length: 128 }, (_, i) => ({
    id: `m7-g2-batch-${scale}-${String(i).padStart(3, '0')}`,
    ...w1Scope,
    role: 'user',
    senderType: 'user',
    senderId: w1Sender.id,
    senderNameSnapshot: '合成用户',
    content: (`M7 Group2 batch ${i} `).padEnd(128, 'x'),
    createdAt: 1850000000000 + i,
    revision: 1,
    status: 'complete',
    turnId: `m7-g2-turn-${i}`,
    batchId: `m7-g2-batch`,
  }))
  const recipeJson = JSON.stringify(recipe)
  const batchJson = JSON.stringify(batch)
  recipes[scale] = { recipeJson, batchJson }
  fingerprints[scale] = {
    recipeSha256: hash(recipeJson),
    batchSha256: hash(batchJson),
    world1Id: w1Scope.worldId,
    world2Id: w2World.id,
  }
}

void kanataFixtureCommands

const result = await build({
  entryPoints: ['docs/qa/kanata-sqlite-m7/full-coverage-probe.mjs'],
  bundle: true,
  write: false,
  format: 'esm',
  platform: 'browser',
  target: 'chrome113',
  define: {
    'process.env.NODE_ENV': '"production"',
    __VUE_OPTIONS_API__: 'true',
    __VUE_PROD_DEVTOOLS__: 'false',
    __VUE_PROD_HYDRATION_MISMATCH_DETAILS__: 'false',
    __M7_FULL_CANDIDATE__: JSON.stringify(candidate),
    __M7_FULL_RECIPES__: JSON.stringify(JSON.stringify(recipes)),
  },
  loader: { '.css': 'text' },
  plugins: [{
    name: 'synthetic-vue-sfc',
    setup(api) {
      api.onLoad({ filter: /\.vue$/ }, async ({ path: file }) => {
        const source = await readFile(file, 'utf8')
        const { descriptor, errors } = parse(source, { filename: file })
        assert.equal(errors.length, 0)
        const script = compileScript(descriptor, { id: file, inlineTemplate: true, isProd: true })
        return { contents: script.content, loader: 'js', resolveDir: path.dirname(file) }
      })
    },
  }],
})

assert.equal(result.outputFiles.length, 1)
const bytes = result.outputFiles[0].contents
await writeFile(output, bytes, { flag: 'wx' })
await writeFile(manifestPath, JSON.stringify({
  candidate,
  bundleSha256: hash(bytes),
  migratorBaseSha256: hash(recipes.migratorBaseJson),
  fixtures: fingerprints,
}, null, 2) + '\n', { flag: 'wx' })
