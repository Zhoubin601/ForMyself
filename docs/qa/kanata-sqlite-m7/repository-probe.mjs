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
export async function close() {
  try { if (candidate) await candidate.dispose() }
  finally { auth.lockApp(); stage = 'closed'; recipe = undefined; batch = undefined }
  return { ok:true }
}
