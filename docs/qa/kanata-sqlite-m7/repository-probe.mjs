// Loaded only from the test APK by instrumentation, on the existing M2 synthetic page.
import { createPinia, setActivePinia } from 'pinia'
import { Capacitor, registerPlugin } from '@capacitor/core'
import { useAuthStore } from '../../../src/stores/auth.js'
import { createProtectedAccessStore } from '../../../src/stores/protectedAccess.js'
import { createProtectedModuleRegistry } from '../../../src/application/protectedModules.js'
import { createKanataSqliteCandidate } from '../../../src/application/kanataSqliteCandidate.js'
import { sha256Text } from '../../../src/shared/crypto/sha256Text.js'

const check = (value, code) => { if (!value) throw new Error('M7_REPO_' + code) }
check(location.origin === 'https://localhost' && document.title === 'M2_SQLCIPHER_SYNTHETIC'
  && !document.querySelector('#app') && Capacitor.getPlatform() === 'android'
  && Capacitor.isPluginAvailable('KanataSqlite'), 'SYNTHETIC_PAGE_REQUIRED')
const recipes = JSON.parse(__M7_REPOSITORY_RECIPES__)
const pinia = createPinia()
setActivePinia(pinia)
const auth = useAuthStore()
// Reuse the M2 isolated candidate composition's readiness sentinel; it owns no data.
// Actual auth, lease queue, candidate, Repository, native bridge and DB remain real.
const target = { isDataLoaded: false, loadError: '', release() { this.isDataLoaded = false },
  suspendPersistence() {}, reencrypt() {}, flush() {} }
const registry = createProtectedModuleRegistry([{ id: 'chat', resolve: async () => target,
  load: async store => { store.isDataLoaded = true } }])
const access = createProtectedAccessStore(registry, 'm7RepositoryQaAccess')()
const bridge = registerPlugin('KanataSqlite')
let trace = null
// Observe acknowledgements of the real plugin, without replacing results or modifying commands.
const observedBridge = Object.fromEntries(['prepare','unlock','begin','query','execute','commit','rollback','close','health','completeOpen']
  .map(name => [name, async (...args) => {
    const value = await bridge[name](...args)
    if (trace) trace[name] = (trace[name] ?? 0) + 1
    return value
  }]))
let candidate, recipe, batch, fixtureFingerprint, batchFingerprint, stage = 'new'
let eventRecipe, eventFingerprint, eventId, eventAck, eventBefore, otherBefore, eventRound

function healthOk(health) {
  check(typeof health.cipher === 'string' && health.cipher.startsWith('4.17.0')
    && health.journalMode === 'wal' && health.synchronous === 2 && health.foreignKeys === 1
    && health.cacheSize === -2048 && health.checkpoint === 1000 && health.busyTimeout === 5000, 'NATIVE_HEALTH')
}
function exact(actual, expected) {
  check(actual && Object.keys(actual).length === Object.keys(expected).length
    && Object.entries(expected).every(([k,v]) => actual[k] === v), 'EXACT_ROW')
}
async function anchor(messages, n) {
  const id = `${recipe.conversation.id}-history-${n}`
  exact(await messages.get(recipe.scope,id), { id, ...recipe.scope, role: 'user', senderType: 'user',
    senderId: recipe.seedArgs[4], senderNameSnapshot: '合成用户', content: '合成历史消息', createdAt: n+2000,
    revision: 1, status: 'complete', turnId: 'm4-seed-turn', batchId: 'm4-seed-batch' })
}
async function scopeChecks(messages, expected) {
  check(await messages.count(recipe.scope) === expected, 'SCOPE_COUNT')
  check(await messages.count(recipe.originalScope) === recipe.originalCount, 'ORIGINAL_SCOPE_COUNT')
  check(await messages.count(recipe.alternateScope) === recipe.alternateCount, 'OTHER_WORLD_COUNT')
  check(await messages.get(recipe.originalScope, batch[0].id) === null, 'OTHER_CONVERSATION')
  check(await messages.get(recipe.alternateScope, batch[0].id) === null, 'OTHER_WORLD')
  await anchor(messages,1); await anchor(messages,recipe.scale)
}
export async function prepare(token, scale, round) {
  check(stage === 'new' && [1000,10000,100000].includes(scale) && Number.isInteger(round) && round >= 1 && round <= 5
    && new RegExp(`^${__M7_REPOSITORY_CANDIDATE__}:repository-${scale}-${round}:[a-f0-9]{32}$`).test(token), 'IDENTITY')
  eventRound = round
  const data = recipes[scale]
  recipe = JSON.parse(data.recipeJson); batch = JSON.parse(data.batchJson)
  fixtureFingerprint = sha256Text(data.recipeJson); batchFingerprint = sha256Text(data.batchJson)
  check(recipe.scale === scale && batch.length === 128, 'FIXTURE')
  // Ordinary credential creation and unlock on a fresh synthetic installation only.
  await auth.loadAuthData({ checkBiometric: false })
  check(auth.isDataLoaded && !auth.loadError && !auth.hasMasterPassword && !auth.hasPendingRotation, 'FRESH_AUTH_REQUIRED')
  const password = `M7-R4-synthetic-${crypto.randomUUID()}`
  check(await auth.setMasterPassword(password), 'AUTH_SETUP')
  auth.lockApp()
  check(await auth.unlockWithPassword(password), 'NORMAL_UNLOCK')
  candidate = createKanataSqliteCandidate({ syntheticOnly: true, auth, access, bridge: observedBridge })
  // Untimed fixture setup only: original M2 structural commands and M4 growth seed.
  await candidate.run({ create: true }, operation => operation.transaction(async tx => {
    for (const {sql,parameters} of recipe.commands) await tx.execute(sql,parameters)
  }))
  await candidate.withRepositories({}, (_messages, conversations) => conversations.create(recipe.conversation))
  await candidate.run({}, async operation => {
    const seeded = await operation.transaction(tx => tx.execute(recipe.growthSeedSql, recipe.seedArgs))
    check(seeded.affectedRows === scale, 'SEED_COUNT')
    healthOk(await operation.health())
  })
  await candidate.withRepositories({}, async messages => {
    await scopeChecks(messages, scale)
    check(await messages.get(recipe.scope,batch[0].id) === null, 'BATCH_ALREADY_PRESENT')
  })
  stage = 'prepared'
  return { ok:true, fixtureFingerprint, batchFingerprint, beforeCount:scale, worlds:recipe.worlds,
    conversations:recipe.conversations, fixtureMessages:recipe.fixtureMessages }
}
export async function write() {
  check(stage === 'prepared', 'WRITE_STAGE')
  stage = 'writing'
  const result = await candidate.withRepositories({}, async messages => {
    trace = {}
    const start = performance.now()
    let inserted, totalMs, counts
    try {
      inserted = await messages.insertBatch(batch)
      totalMs = performance.now() - start
      counts = { ...trace }
    } finally { trace = null }
    check(inserted.length === 128 && inserted.every(v => v === 'inserted'), 'INSERT_ACKNOWLEDGEMENT')
    check(counts.begin === 1 && counts.commit === 1 && counts.execute === 128 && counts.query >= 384
      && !counts.rollback && !counts.prepare && !counts.unlock, 'REAL_BRIDGE_ACKNOWLEDGEMENTS')
    return { totalMs, commits: counts.commit, bridgeBegins: counts.begin, bridgeExecutes: counts.execute,
      bridgeQueries: counts.query, rowsWritten: inserted.length }
  })
  stage = 'written'
  return { ok:true, ...result }
}
export async function verify() {
  check(stage === 'written', 'VERIFY_STAGE')
  const start = performance.now(), generation = candidate.generation.value
  await candidate.release()
  check(candidate.generation.value > generation, 'CONNECTION_RELEASE')
  let pages = 0, verifiedRows = 0
  trace = {}
  try {
    await candidate.withRepositories({}, async messages => {
      await scopeChecks(messages, recipe.scale + batch.length)
      let page = await messages.recent(recipe.scope, 50)
      while (verifiedRows < batch.length) {
        pages++
        check(page.messages.length > 0 && page.messages.length <= 50 && pages <= 3, 'READBACK_BOUND')
        for (const row of page.messages) {
          if (verifiedRows === batch.length) break
          exact(row, batch[batch.length - 1 - verifiedRows++])
        }
        if (verifiedRows < batch.length) {
          check(page.hasMore && page.cursor, 'READBACK_CURSOR')
          page = await messages.older(recipe.scope,page.cursor,50)
        }
      }
    })
    await candidate.run({},async operation => healthOk(await operation.health()))
    check(trace.prepare === 1 && trace.unlock === 1 && trace.completeOpen === 1, 'REAL_REOPEN')
  } finally { trace = null }
  stage = 'verified'
  return { ok:true, verified:true, afterCount:recipe.scale+batch.length, verifiedRows, readbackPages:pages,
    reopenVerified:true, readbackMs:performance.now()-start }
}
// R5 runs only after the unchanged R4 method and reopened readback have finished.
// Proposal is ordinary, untimed setup; no event SQL, mock, fault or revocation path.
export async function prepareEvent(round) {
  check(stage === 'verified' && round === eventRound, 'EVENT_SETUP_STAGE')
  stage = 'event-preparing'
  const raw = recipes[recipe.scale].eventJson
  eventRecipe = JSON.parse(raw); eventFingerprint = sha256Text(raw)
  const { fields, alternateWorldId, alternateInstanceId } = eventRecipe
  const { worldId, action } = fields
  check(worldId === recipe.scope.worldId && alternateWorldId === recipe.alternateScope.worldId
    && alternateWorldId !== worldId && fields.kind === 'move', 'EVENT_SCOPE')
  await candidate.withDomains({}, async ({events, characters}) => {
    eventBefore = await characters.getInstance(worldId, action.instanceId)
    otherBefore = await characters.getInstance(alternateWorldId, alternateInstanceId)
    check(eventBefore?.worldId === worldId && otherBefore?.worldId === alternateWorldId
      && eventBefore.state.location !== action.location, 'EVENT_BASELINE')
    const proposed = await events.proposeAcknowledged(fields, `m7-r5-move-${recipe.scale}-${round}`)
    eventId = proposed.id
    check(typeof eventId === 'string' && eventId.length > 0, 'EVENT_PROPOSAL_ACK')
    const prior = await events.managedEvent(worldId, eventId)
    check(prior?.id === eventId && prior.status === 'candidate' && prior.revision === 1
      && prior.kind === fields.kind && prior.summary === fields.summary && prior.effectiveAt === fields.effectiveAt,
      'EVENT_PROPOSAL_READBACK')
    const effects = await events.effects(worldId, eventId), audits = await events.audits(worldId, eventId)
    check(effects.entries.length === 0 && effects.cursor === null && audits.entries.length === 0 && audits.cursor === null,
      'EVENT_PROPOSAL_NO_EFFECTS')
    check(JSON.stringify(await characters.getInstance(worldId, action.instanceId)) === JSON.stringify(eventBefore),
      'EVENT_PROPOSAL_STATE_UNCHANGED')
  })
  stage = 'event-prepared'
  return { ok:true, eventFingerprint, eventId, eventWorldId:worldId, eventInstanceId:action.instanceId,
    alternateWorldId, alternateInstanceId, beforeStatus:'candidate', beforeRevision:1,
    beforeLocation:eventBefore.state.location, beforeActorRevision:eventBefore.revision }
}
export async function commitEvent() {
  check(stage === 'event-prepared', 'EVENT_COMMIT_STAGE')
  stage = 'event-committing'
  const result = await candidate.withDomains({}, async ({events}) => {
    trace = {}
    const start = performance.now()
    let ack, totalMs, counts
    try {
      ack = await events.commitAcknowledged(eventRecipe.fields.worldId, eventId, 1)
      totalMs = performance.now() - start
      counts = { ...trace }
    } finally { trace = null }
    check(ack?.id === eventId && counts.begin === 1 && counts.commit === 1
      && counts.execute > 0 && counts.query > 0 && !counts.rollback && !counts.prepare && !counts.unlock
      && !counts.close && !counts.completeOpen, 'EVENT_REAL_COMMIT_ACK')
    eventAck = ack.id
    return { totalMs, acknowledgedEventId:eventAck, commits:counts.commit, bridgeBegins:counts.begin,
      bridgeExecutes:counts.execute, bridgeQueries:counts.query }
  })
  stage = 'event-committed'
  return { ok:true, ...result }
}
export async function verifyEvent() {
  check(stage === 'event-committed' && eventAck === eventId, 'EVENT_VERIFY_STAGE')
  const {fields, alternateWorldId, alternateInstanceId} = eventRecipe
  const {worldId, action} = fields
  const start = performance.now(), generation = candidate.generation.value
  await candidate.release()
  check(candidate.generation.value > generation, 'EVENT_CONNECTION_RELEASE')
  let proof, historyCount
  trace = {}
  try {
    proof = await candidate.withDomains({}, async ({events, characters}) => {
      const row = await events.managedEvent(worldId, eventId)
      check(row?.id === eventId && row.status === 'committed' && row.revision === 2
        && row.kind === fields.kind && row.summary === fields.summary && row.effectiveAt === fields.effectiveAt,
        'EVENT_COMMITTED_READBACK')
      const effects = await events.effects(worldId, eventId), audits = await events.audits(worldId, eventId)
      check(effects.entries.length === 1 && effects.cursor === null && audits.entries.length === 1 && audits.cursor === null,
        'EVENT_BOUNDED_EFFECT_AUDIT')
      const [effect] = effects.entries, [audit] = audits.entries
      check(effect.worldId === worldId && effect.eventId === eventId && effect.targetType === 'instance'
        && effect.targetId === action.instanceId && effect.path === 'state.location' && effect.operation === 'set'
        && effect.value === action.location && effect.ruleVersion === 1, 'EVENT_EFFECT_READBACK')
      check(audit.previousRevision === 1 && audit.nextRevision === 2 && audit.status === 'committed', 'EVENT_AUDIT_READBACK')
      for (const [side, revision, status] of [['previous',1,'candidate'],['next',2,'committed']]) {
        const chunk = await events.jsonChunk(worldId,eventId,{kind:'audit',auditId:audit.id,side,snapshotRevision:revision},null)
        check(typeof chunk.part === 'string' && Array.from(chunk.part).length <= 4096 && chunk.cursor === null,
          'EVENT_AUDIT_CHUNK_BOUND')
        const snapshot = JSON.parse(chunk.part)
        check(snapshot.id === eventId && snapshot.worldId === worldId && snapshot.revision === revision
          && snapshot.status === status && snapshot.kind === fields.kind && snapshot.summary === fields.summary
          && snapshot.effectiveAt === fields.effectiveAt && snapshot.action?.instanceId === action.instanceId
          && snapshot.action?.location === action.location, 'EVENT_AUDIT_SNAPSHOT')
      }
      const actor = await characters.getInstance(worldId, action.instanceId)
      check(actor?.id === action.instanceId && actor.worldId === worldId && actor.state.location === action.location
        && actor.revision === eventBefore.revision + 1
        && actor.state.mood === eventBefore.state.mood && actor.state.energy === eventBefore.state.energy, 'EVENT_APPLIED_LOCATION')
      check(await events.managedEvent(alternateWorldId,eventId) === null
        && await characters.getInstance(alternateWorldId,action.instanceId) === null
        && JSON.stringify(await characters.getInstance(alternateWorldId,alternateInstanceId)) === JSON.stringify(otherBefore),
        'EVENT_OTHER_WORLD_UNCHANGED')
      return { readbackEventId:row.id, afterStatus:row.status, afterRevision:row.revision, effectId:effect.id,
        auditId:audit.id, effectCount:effects.entries.length, auditCount:audits.entries.length,
        effectPath:effect.path, effectOperation:effect.operation, effectRuleVersion:effect.ruleVersion,
        effectLocation:effect.value, afterLocation:actor.state.location, afterActorRevision:actor.revision,
        auditSnapshotsVerified:2, otherWorldVerified:true }
    })
    // Check the R4 history counts/anchors after the ordinary event; no message writes here.
    historyCount = await candidate.withRepositories({}, async messages => {
      await scopeChecks(messages, recipe.scale + batch.length)
      return messages.count(recipe.scope)
    })
    check(historyCount === recipe.scale + batch.length, 'EVENT_HISTORY_COUNT')
    await candidate.run({},async operation => healthOk(await operation.health()))
    check(trace.prepare === 1 && trace.unlock === 1 && trace.completeOpen === 1 && trace.health === 1, 'EVENT_REAL_REOPEN')
  } finally { trace = null }
  stage = 'event-verified'
  return { ok:true, ...proof, historyCount, reopenVerified:true, verified:true, readbackMs:performance.now()-start }
}
export async function close() {
  try { if (candidate) await candidate.dispose() }
  finally { auth.lockApp(); stage = 'closed'; recipe = undefined; batch = undefined;
    eventRecipe = eventBefore = otherBefore = eventId = eventAck = eventRound = undefined }
  return { ok:true }
}
