// Host-only generator for the existing isolated M2 candidate page. No production entry changes.
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { readFile, writeFile } from 'node:fs/promises'
import path from 'node:path'
import { build } from 'esbuild'
import { parse, compileScript } from '@vue/compiler-sfc'
import { m2Fixture, m2FixtureCommands } from '../../../tests/helpers/kanataSqliteM2Fixture.js'
import { growthSeedSql } from '../kanata-sqlite-m4/fixture.mjs'

const [candidate, output, manifestPath] = process.argv.slice(2)
assert.match(candidate ?? '', /^[a-f0-9]{40}$/)
assert(output && manifestPath)
const hash = value => createHash('sha256').update(value).digest('hex')
const fixture = m2Fixture(), commands = m2FixtureCommands(fixture)
const sample = fixture.messages[0]
const original = fixture.conversations.find(c => c.id === sample.conversationId && c.worldId === sample.worldId)
const sender = fixture.identities.find(i => i.worldId === sample.worldId)
assert(original && sender && original.participantIds.includes(sender.id))
assert(original.type !== 'character')
const alternate = fixture.conversations.find(c => c.worldId !== sample.worldId)
assert(alternate)
// Same synthetic worlds/instances as the R4 fixture. No new fixture commands.
const actor = fixture.instances.find(i => i.worldId === original.worldId)
const otherActor = fixture.instances.find(i => i.worldId === alternate.worldId)
assert(actor && otherActor && actor.id !== otherActor.id)
const recipes = {}, fingerprints = {}
for (const scale of [1000, 10000, 100000]) {
  const conversation = { ...original, id: `m7-repository-${scale}`, revision: 1, lastReadAt: 0 }
  const scope = { worldId: conversation.worldId, conversationId: conversation.id }
  const originalScope = { worldId: original.worldId, conversationId: original.id }
  const alternateScope = { worldId: alternate.worldId, conversationId: alternate.id }
  const batch = Array.from({ length: 128 }, (_, i) => ({
    id: `m7-repository-${scale}-write-${String(i).padStart(3, '0')}`,
    ...scope, role: 'user', senderType: 'user', senderId: sender.id, senderNameSnapshot: '合成用户',
    content: (`R4 synthetic batch ${i} `).padEnd(128, 'x'), createdAt: 1800000000000 + i,
    revision: 1, status: 'complete', turnId: `m7-repository-${scale}-turn-${i}`,
    batchId: `m7-repository-${scale}-batch`,
  }))
  const recipe = { generator: 'M2 fixture + M4 growthSeedSql', scale, commands, conversation, scope,
    originalScope, alternateScope, originalCount: fixture.messages.filter(m => m.worldId === original.worldId && m.conversationId === original.id).length,
    alternateCount: fixture.messages.filter(m => m.worldId === alternate.worldId && m.conversationId === alternate.id).length,
    growthSeedSql, seedArgs: [scale, conversation.id, scope.worldId, scope.conversationId, sender.id],
    worlds: fixture.worlds.length, conversations: fixture.conversations.length + 1, fixtureMessages: fixture.messages.length }
  // String form embedded in bundle so host and device hash the same bytes, not a reserialized object.
  const recipeJson = JSON.stringify(recipe), batchJson = JSON.stringify(batch)
  // Separate recipe: R4 fixture and batch fingerprints remain byte-for-byte unchanged.
  const eventLocation = `M7 R5 synthetic location ${scale}`
  assert.notEqual(actor.state.location, eventLocation)
  const eventJson = JSON.stringify({ fields: { worldId: scope.worldId, participantIds: [actor.id],
    sourceRefs: [], causedByEventIds: [], visibility: 'private', summary: 'M7 R5 synthetic move',
    effectiveAt: 1500, kind: 'move', causality: 'explicit',
    action: { instanceId: actor.id, location: eventLocation } },
    alternateWorldId: alternate.worldId, alternateInstanceId: otherActor.id })
  recipes[scale] = { recipeJson, batchJson, eventJson }
  fingerprints[scale] = { fixtureFingerprint: hash(recipeJson), batchFingerprint: hash(batchJson),
    worlds: recipe.worlds, conversations: recipe.conversations, fixtureMessages: recipe.fixtureMessages,
    eventFingerprint: hash(eventJson), eventWorldId: scope.worldId, eventInstanceId: actor.id,
    alternateWorldId: alternate.worldId, alternateInstanceId: otherActor.id, eventLocation }
}
const result = await build({
  entryPoints: ['docs/qa/kanata-sqlite-m7/repository-probe.mjs'], bundle: true, write: false,
  format: 'esm', platform: 'browser', target: 'chrome113',
  define: { 'process.env.NODE_ENV': '"production"', __VUE_OPTIONS_API__: 'true', __VUE_PROD_DEVTOOLS__: 'false',
    __VUE_PROD_HYDRATION_MISMATCH_DETAILS__: 'false', __M7_REPOSITORY_CANDIDATE__: JSON.stringify(candidate),
    __M7_REPOSITORY_RECIPES__: JSON.stringify(JSON.stringify(recipes)) },
  loader: { '.css': 'text' },
  // Same SFC handling as the existing M2 Windows candidate harness; no Windows/CDP dependency.
  plugins: [{ name: 'synthetic-vue-sfc', setup(api) {
    api.onLoad({ filter: /\.vue$/ }, async ({ path: file }) => {
      const source = await readFile(file, 'utf8')
      const { descriptor, errors } = parse(source, { filename: file })
      assert.equal(errors.length, 0)
      const script = compileScript(descriptor, { id: file, inlineTemplate: true, isProd: true })
      return { contents: script.content, loader: 'js', resolveDir: path.dirname(file) }
    })
  } }],
})
assert.equal(result.outputFiles.length, 1)
const bytes = result.outputFiles[0].contents
await writeFile(output, bytes, { flag: 'wx' })
await writeFile(manifestPath, JSON.stringify({ candidate, bundleSha256: hash(bytes), fixtures: fingerprints }, null, 2) + '\n', { flag: 'wx' })
