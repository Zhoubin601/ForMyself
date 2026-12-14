// Synthesized QA harness loaded only in isolated androidTest builds (com.yubin.formyself.m2qa).
// Exercises actual production JS Repositories, ChatRuntime, DataMigrator, and Vue App Coordinators
// over the real Capacitor KanataSqlite / KanataM6RestoreBridge / KanataM6SyntheticPortable plugins.
import { createPinia, setActivePinia } from 'pinia'
import { Capacitor, registerPlugin } from '@capacitor/core'
import { useAuthStore } from '../../../src/stores/auth.js'
import { createProtectedAccessStore } from '../../../src/stores/protectedAccess.js'
import { createProtectedModuleRegistry } from '../../../src/application/protectedModules.js'
import { createKanataSqliteCandidate } from '../../../src/application/kanataSqliteCandidate.js'
import { createKanataSqliteChatRuntime } from '../../../src/application/kanataSqliteChatRuntime.js'
import { createFullBackupRuntime } from '../../../src/application/fullBackupRuntime.js'
import { createKanataDataMigrator } from '../../../src/features/chat/storage/sqlite/kanataDataMigrator.js'
import { sha256Text } from '../../../src/shared/crypto/sha256Text.js'

const check = (value, code) => { if (!value) throw new Error('M7_FULL_' + code) }
check(location.origin === 'https://localhost' && Capacitor.getPlatform() === 'android'
  && Capacitor.isPluginAvailable('KanataSqlite'), 'SYNTHETIC_ANDROID_REQUIRED')

const recipes = JSON.parse(__M7_FULL_RECIPES__)
const bridge = registerPlugin('KanataSqlite')
let trace = null
let migrationTxnTiming = null

const observedBridge = Object.fromEntries(
  ['prepare', 'unlock', 'begin', 'query', 'execute', 'executeBatch', 'commit', 'rollback', 'close', 'health', 'completeOpen']
    .map(name => [name, async (...args) => {
      const timings = name === 'commit' ? migrationTxnTiming : null
      const started = timings ? performance.now() : 0
      try {
        const value = await bridge[name](...args)
        if (trace) trace[name] = (trace[name] ?? 0) + 1
        return value
      } finally {
        if (timings) timings.commitMs += performance.now() - started
      }
    }]),
)

function healthOk(health) {
  check(typeof health.cipher === 'string' && health.cipher.startsWith('4.17.0')
    && health.journalMode === 'wal' && health.synchronous === 2 && health.foreignKeys === 1
    && health.cacheSize === -2048 && health.checkpoint === 1000 && health.busyTimeout === 5000, 'NATIVE_HEALTH')
}

function resetTrace() {
  trace = {}
  return () => {
    const out = { ...trace }
    trace = null
    return out
  }
}

function expectedUniformIds(startInclusive, limit) {
  const out = []
  for (let n = startInclusive; n >= 0 && out.length < limit; n--) {
    if (n % 10 !== 0) out.push(`msg-${String(n).padStart(6, '0')}`)
  }
  return out
}

function buildMountedCandidateAccess(auth) {
  const target = {
    isDataLoaded: false,
    loadError: '',
    release() { this.isDataLoaded = false },
    suspendPersistence() {},
    reencrypt() {},
    flush() {},
  }
  const registry = createProtectedModuleRegistry([{
    id: 'chat',
    resolve: async () => target,
    load: async store => { store.isDataLoaded = true },
  }])
  return createProtectedAccessStore(registry, 'm7FullQaAccess_' + Math.random().toString(36).slice(2, 8))()
}

let appAuth = null
let activeAuth = null
let activeAccess = null
let activeCandidate = null
let group2State = null

export async function vueColdOrWarmVerify(password, scale, isWarmResume) {
  check([1000, 10000, 100000].includes(scale), 'INVALID_SCALE')
  const app = document.querySelector('#app')?.__vue_app__
  check(Boolean(app), 'VUE_APP_REQUIRED')
  const hostPinia = app.config.globalProperties.$pinia
  const hostAuth = hostPinia?._s?.get('auth')
  check(Boolean(hostAuth), 'AUTH_STORE_REQUIRED')
  appAuth = hostAuth

  const t0 = performance.now()
  const nativeBridge = Capacitor.Plugins?.KanataM6RestoreBridge
  if (appAuth.isLocked || isWarmResume) {
    const appUnlocked = await appAuth.unlockWithPassword(password, { unlockApp: true, nativeBridge })
    check(appUnlocked === true && !appAuth.isLocked, 'VUE_UNLOCK_FAILED')
  }
  if (!activeAuth) {
    const probePinia = createPinia()
    setActivePinia(probePinia)
    activeAuth = useAuthStore()
    await activeAuth.loadAuthData({ checkBiometric: false })
  }
  if (activeAuth.isLocked || isWarmResume) {
    const unlocked = await activeAuth.unlockWithPassword(password, { unlockApp: true, nativeBridge })
    check(unlocked === true && !activeAuth.isLocked, 'PROBE_AUTH_UNLOCK_FAILED')
  }
  if (!activeAccess) activeAccess = buildMountedCandidateAccess(activeAuth)
  if (!activeCandidate) {
    activeCandidate = createKanataSqliteCandidate({
      syntheticOnly: true, auth: activeAuth, access: activeAccess, bridge: observedBridge,
    })
  }
  const scope = { worldId: 'w1', conversationId: 'c1' }
  const stopTrace = resetTrace()
  let recent, totalCount, health
  try {
    await activeCandidate.withRepositories({}, async messages => {
      recent = await messages.recent(scope, 50)
      totalCount = await messages.count(scope)
    })
    await activeCandidate.run({}, async op => {
      health = await op.health()
    })
    check(Boolean(recent && recent.messages), 'COLD_READ_EMPTY')
  } finally {
    const counts = stopTrace()
    trace = null
    void counts
  }
  const readMs = performance.now() - t0
  healthOk(health)
  const expectedIds = expectedUniformIds(scale - 1, 50)
  const actualIds = recent.messages.map(m => m.id)
  check(actualIds.length === 50 && actualIds.every((id, idx) => id === expectedIds[idx]), 'RECENT50_IDS_MISMATCH')
  check(totalCount === (scale * 9) / 10, 'C1_COUNT_MISMATCH')
  return {
    ok: true,
    readMs,
    firstId: actualIds[0],
    lastId: actualIds[actualIds.length - 1],
    returnedCount: actualIds.length,
    c1Count: totalCount,
    hasMore: Boolean(recent.hasMore),
    cursorId: recent.cursor?.id ?? null,
    sampleIds: actualIds.slice(0, 5),
  }
}

export async function vueLockForWarmResume() {
  check(Boolean(activeAuth && activeCandidate), 'WARM_SETUP_MISSING')
  const prevGen = activeCandidate.generation.value
  appAuth?.lockApp?.()
  activeAuth.lockApp()
  await new Promise(r => setTimeout(r, 80))
  check(activeAuth.isLocked === true && (!appAuth || appAuth.isLocked === true), 'LOCK_FAILED')
  check(activeCandidate.generation.value > prevGen, 'CANDIDATE_NOT_RELEASED_ON_LOCK')
  return { ok: true, locked: true, prevGen, afterLockGen: activeCandidate.generation.value }
}

export async function runGroup1DiskReads(scale) {
  check(Boolean(activeCandidate && [1000, 10000, 100000].includes(scale)), 'G1_NOT_READY')
  const scope = { worldId: 'w1', conversationId: 'c1' }
  const c2Scope = { worldId: 'w1', conversationId: 'c2' }
  const missingWorld = { worldId: 'missing-world', conversationId: 'c1' }
  const results = {}

  const measureOp = async (name, releaseFirst, fn) => {
    let genBefore = activeCandidate.generation.value
    if (releaseFirst) {
      await activeCandidate.release()
      check(activeCandidate.generation.value > genBefore, name + '_RELEASE_BUMP')
    }
    const stopTrace = resetTrace()
    const t0 = performance.now()
    let val
    try {
      val = await fn()
    } finally {
      var counts = stopTrace()
    }
    const ms = performance.now() - t0
    if (releaseFirst) {
      check(counts.prepare === 1 && counts.unlock === 1 && counts.completeOpen === 1, name + '_REOPEN_BRIDGE')
    } else {
      check(!counts.prepare && !counts.unlock, name + '_WARM_NO_REOPEN')
    }
    return { ms, counts, value: val }
  }

  // Ensure connection is warm before reopen test, then measure recent50 reopen + warm
  await activeCandidate.withRepositories({}, messages => messages.count(scope))
  results.recent50Reopen = await measureOp('recent50Reopen', true, () =>
    activeCandidate.withRepositories({}, async messages => {
      const page = await messages.recent(scope, 50)
      const exp = expectedUniformIds(scale - 1, 50)
      const ids = page.messages.map(m => m.id)
      check(ids.length === 50 && ids.every((id, idx) => id === exp[idx]), 'RECENT50_REOPEN_IDS')
      return {
        returnedRows: ids.length,
        firstId: ids[0],
        lastId: ids[ids.length - 1],
        firstCreatedAt: page.messages[0].createdAt,
        lastCreatedAt: page.messages[page.messages.length - 1].createdAt,
        hasMore: page.hasMore,
        cursor: page.cursor,
      }
    }),
  )
  const firstCursor = results.recent50Reopen.value.cursor
  check(Boolean(firstCursor && firstCursor.id), 'FIRST_CURSOR_MISSING')

  results.recent50Warm = await measureOp('recent50Warm', false, () =>
    activeCandidate.withRepositories({}, async messages => {
      const page = await messages.recent(scope, 50)
      check(page.messages.length === 50 && page.messages[0].id === results.recent50Reopen.value.firstId, 'RECENT50_WARM')
      return { returnedRows: page.messages.length, firstId: page.messages[0].id, lastId: page.messages[49].id }
    }),
  )

  const olderAnchor = Number(firstCursor.id.slice(4)) - 1
  const expectedOlder = expectedUniformIds(olderAnchor, 50)
  results.older50Reopen = await measureOp('older50Reopen', true, () =>
    activeCandidate.withRepositories({}, async messages => {
      const page = await messages.older(scope, firstCursor, 50)
      const ids = page.messages.map(m => m.id)
      check(ids.length === 50 && ids.every((id, idx) => id === expectedOlder[idx]), 'OLDER50_REOPEN_IDS')
      return {
        returnedRows: ids.length,
        firstId: ids[0],
        lastId: ids[ids.length - 1],
        firstCreatedAt: page.messages[0].createdAt,
        lastCreatedAt: page.messages[49].createdAt,
        cursorUsed: firstCursor.id,
        nextCursorId: page.cursor?.id ?? null,
      }
    }),
  )

  results.older50Warm = await measureOp('older50Warm', false, () =>
    activeCandidate.withRepositories({}, async messages => {
      const page = await messages.older(scope, firstCursor, 50)
      check(page.messages.length === 50 && page.messages[0].id === expectedOlder[0], 'OLDER50_WARM')
      return { returnedRows: page.messages.length, firstId: page.messages[0].id, lastId: page.messages[49].id }
    }),
  )

  const locateTargetId = 'msg-000777'
  const expectedLocate = expectedUniformIds(777, 50)
  results.locate50Reopen = await measureOp('locate50Reopen', true, () =>
    activeCandidate.withRepositories({}, async messages => {
      const page = await messages.locate(scope, locateTargetId, 50)
      check(Boolean(page), 'LOCATE_NULL')
      const ids = page.messages.map(m => m.id)
      check(ids.length === 50 && ids.every((id, idx) => id === expectedLocate[idx]), 'LOCATE50_IDS')
      return {
        anchorId: locateTargetId,
        returnedRows: ids.length,
        firstId: ids[0],
        lastId: ids[49],
        firstCreatedAt: page.messages[0].createdAt,
        lastCreatedAt: page.messages[49].createdAt,
      }
    }),
  )

  results.locate50Warm = await measureOp('locate50Warm', false, () =>
    activeCandidate.withRepositories({}, async messages => {
      const page = await messages.locate(scope, locateTargetId, 50)
      check(page && page.messages.length === 50 && page.messages[0].id === locateTargetId, 'LOCATE50_WARM')
      return { returnedRows: page.messages.length, firstId: page.messages[0].id, lastId: page.messages[49].id }
    }),
  )

  results.scopeCountAndIsolation = await measureOp('scopeCountAndIsolation', false, () =>
    activeCandidate.withRepositories({}, async messages => {
      const c1 = await messages.count(scope)
      const c2 = await messages.count(c2Scope)
      const missingCount = await messages.count(missingWorld)
      const missingRecent = await messages.recent(missingWorld, 50)
      check(c1 === (scale * 9) / 10 && c2 === scale / 10 && missingCount === 0 && missingRecent.messages.length === 0, 'SCOPE_ISOLATION')
      return { c1, c2, missingCount, missingRecentRows: missingRecent.messages.length }
    }),
  )

  // Memory source lookup on KanataM6SyntheticDataset ('mem-1' -> 'msg-000000' has rev 1 vs msg rev 2 -> verifies stale revision detection + readback)
  results.memorySourceLookup = await measureOp('memorySourceLookup', false, () =>
    activeCandidate.withRepositories({}, async (messages, _c, _d, domains) => {
      const managed = await domains.memories.listManaged('w1', '', 50)
      check(managed.entries.some(e => e.id === 'mem-1'), 'MEM1_MANAGED_MISSING')
      let staleErrorCode = ''
      try {
        await domains.memories.sourcePage({ worldId: 'w1', instanceId: 'inst-1', conversationId: 'c1' }, 'mem-1', undefined, true)
      } catch (e) {
        staleErrorCode = String(e?.code || e?.message || '')
      }
      check(staleErrorCode.includes('KANATA_SOURCE_STALE'), 'MEM1_STALE_DETECTION')
      const sourceMsg = await messages.get(c2Scope, 'msg-000000')
      check(Boolean(sourceMsg && sourceMsg.id === 'msg-000000' && sourceMsg.revision === 2), 'MEM1_SOURCE_MSG_READBACK')
      return {
        managedMemoryIds: managed.entries.map(e => e.id),
        staleDetectionCode: staleErrorCode,
        sourceMessageId: sourceMsg.id,
        sourceCurrentRevision: sourceMsg.revision,
      }
    }),
  )

  // Indexed search (searchHistory) on messages_scope_time index: recent match AND deep ~700-row scan match
  const recentIdx = scale - 3 // c1 row because ends in 7 or !=0: wait ensure %10 != 0
  const adjustedRecentIdx = recentIdx % 10 === 0 ? recentIdx - 1 : recentIdx
  const recentQuery = '#' + adjustedRecentIdx + ' 你好'
  const recentTargetId = `msg-${String(adjustedRecentIdx).padStart(6, '0')}`

  results.indexedSearchRecent = await measureOp('indexedSearchRecent', false, () =>
    activeCandidate.withRepositories({}, async messages => {
      const found = await messages.searchHistory(scope, recentQuery)
      check(found.messages.length === 1 && found.messages[0].id === recentTargetId, 'SEARCH_RECENT_HIT')
      return {
        query: recentQuery,
        matchedIds: found.messages.map(m => m.id),
        returnedRows: found.messages.length,
        nextCursorId: found.cursor?.id ?? null,
      }
    }),
  )

  const deepBase = scale - 773 // 1000->227, 10000->9227, 100000->99227 (always ends in 7 -> c1)
  const deepQuery = '#' + deepBase + ' 你好'
  const deepTargetId = `msg-${String(deepBase).padStart(6, '0')}`
  results.indexedSearchDeep = await measureOp('indexedSearchDeep', false, () =>
    activeCandidate.withRepositories({}, async messages => {
      const found = await messages.searchHistory(scope, deepQuery)
      check(found.messages.length === 1 && found.messages[0].id === deepTargetId, 'SEARCH_DEEP_HIT')
      return {
        query: deepQuery,
        matchedIds: found.messages.map(m => m.id),
        returnedRows: found.messages.length,
        scannedApproxRows: 700,
        nextCursorId: found.cursor?.id ?? null,
      }
    }),
  )

  return { ok: true, results }
}

// ---------- Group 2: Real Repository + Bridge Writes & Two-World Isolation ----------

export async function group2Prepare(scale, round) {
  check([1000, 10000, 100000].includes(scale), 'G2_SCALE')
  const recipe = JSON.parse(recipes[scale].recipeJson)
  const pinia = createPinia()
  setActivePinia(pinia)
  const auth = useAuthStore()
  await auth.loadAuthData({ checkBiometric: false })
  check(auth.isDataLoaded && !auth.loadError && !auth.hasMasterPassword, 'G2_FRESH_AUTH')
  const password = `M7-G2-synthetic-${scale}-${round}-${crypto.randomUUID()}`
  check(await auth.setMasterPassword(password), 'G2_SET_PW')
  auth.lockApp()
  check(await auth.unlockWithPassword(password), 'G2_UNLOCK')
  const access = buildMountedCandidateAccess(auth)
  const candidate = createKanataSqliteCandidate({ syntheticOnly: true, auth, access, bridge: observedBridge })

  await candidate.run({ create: true }, op => op.transaction(async tx => {
    for (const { sql, parameters } of recipe.commands) {
      await tx.execute(sql, parameters)
    }
  }))
  await candidate.run({}, async op => {
    const seeded = await op.transaction(tx => tx.execute(recipe.growthSeedSql, recipe.seedArgs))
    check(seeded.affectedRows === scale, 'G2_SEED_COUNT')
    healthOk(await op.health())
  })
  // Configure World 1 group conversation for multi-speaker turn (maxSpeakers=2, maxMessages=4) & private mode='daily'
  await candidate.withRepositories({}, async (_messages, conversations) => {
    const priv = await conversations.get(recipe.scope)
    check(Boolean(priv), 'G2_PRIV_MISSING')
    if (priv.mode !== 'daily') {
      await conversations.updateChatSettings(recipe.scope, priv.revision, { mode: 'daily' }, 1500)
    }
    const grp = await conversations.get(recipe.groupScope)
    check(Boolean(grp), 'G2_GRP_MISSING')
    await conversations.updateChatSettings(recipe.groupScope, grp.revision, {
      mode: 'daily',
      replyLimits: { maxSpeakers: 2, maxMessages: 4 },
    }, 1500)
  })
  const counts = await candidate.withRepositories({}, async messages => ({
    w1Priv: await messages.count(recipe.scope),
    w1Grp: await messages.count(recipe.groupScope),
    w2Priv: await messages.count(recipe.otherWorldScope),
  }))
  check(counts.w1Priv === scale + 2 && counts.w1Grp === 0 && counts.w2Priv === 0, 'G2_INIT_COUNTS')
  const w2BaselineActor = await candidate.withDomains({}, ({ characters }) =>
    characters.getInstance(recipe.otherWorldId, recipe.otherWorldInstanceId))
  check(Boolean(w2BaselineActor), 'W2_ACTOR_INIT_MISSING')
  group2State = { auth, access, candidate, recipe, password, scale, round, w2BaselineActorJson: JSON.stringify(w2BaselineActor) }
  return {
    ok: true,
    fixtureFingerprint: sha256Text(recipes[scale].recipeJson),
    batchFingerprint: sha256Text(recipes[scale].batchJson),
    initialCounts: counts,
  }
}

async function assertWorld2Untouched(candidate, recipe, expectedW2Count) {
  const w2MsgCount = await candidate.withRepositories({}, m => m.count(recipe.otherWorldScope))
  check(w2MsgCount === expectedW2Count, 'W2_MSG_CHANGED')
  await candidate.withDomains({}, async ({ events, memories, characters }) => {
    const w2Mem = await memories.listManaged(recipe.otherWorldId, '', 50)
    check(w2Mem.entries.length === recipe.otherWorldInitialMemories, 'W2_MEM_CHANGED')
    const w2Evt = await events.list(recipe.otherWorldId, '', 50)
    check(w2Evt.events.length === recipe.otherWorldInitialEvents, 'W2_EVT_CHANGED')
    const w2Actor = await characters.getInstance(recipe.otherWorldId, recipe.otherWorldInstanceId)
    check(JSON.stringify(w2Actor) === group2State.w2BaselineActorJson, 'W2_ACTOR_CHANGED')
  })
}

export async function group2SingleInsert() {
  const { candidate, recipe, scale, round } = group2State
  const msg = {
    id: `g2-single-${scale}-${round}`,
    worldId: recipe.scope.worldId,
    conversationId: recipe.scope.conversationId,
    role: 'user',
    senderType: 'user',
    senderId: recipe.senderId,
    senderNameSnapshot: '合成用户',
    content: `M7 Group2 single insert ${scale} round ${round}`,
    createdAt: 1800000000000 + round * 100,
    revision: 1,
    status: 'complete',
    turnId: `g2-single-turn-${round}`,
    batchId: `g2-single-batch-${round}`,
  }
  const beforeCount = await candidate.withRepositories({}, m => m.count(recipe.scope))
  const stopTrace = resetTrace()
  const t0 = performance.now()
  let res
  try {
    res = await candidate.withRepositories({}, m => m.insert(msg))
  } finally {
    var counts = stopTrace()
  }
  const totalMs = performance.now() - t0
  check(res === 'inserted' && counts.begin === 1 && counts.commit === 1 && counts.execute === 1 && !counts.rollback, 'SINGLE_INSERT_COMMIT')

  const tRead0 = performance.now()
  await candidate.release()
  await candidate.withRepositories({}, async m => {
    const row = await m.get(recipe.scope, msg.id)
    check(row && row.id === msg.id && row.content === msg.content && row.revision === 1, 'SINGLE_READBACK')
    check((await m.count(recipe.scope)) === beforeCount + 1, 'SINGLE_COUNT_AFTER')
  })
  await assertWorld2Untouched(candidate, recipe, 0)
  return {
    ok: true,
    scenario: 'singleInsertRepo',
    totalMs,
    reopenReadbackMs: performance.now() - tRead0,
    rowsWritten: 1,
    commits: counts.commit,
    bridgeExecutes: counts.execute,
    bridgeQueries: counts.query ?? 0,
    verifiedId: msg.id,
    otherWorldVerified: true,
  }
}

export async function group2StreamSegmented() {
  const { candidate, auth, recipe, scale, round } = group2State
  let seq = 0
  let clockVal = 1800000100000 + round * 1000
  const deltas = []
  const attempts = []
  const runtime = createKanataSqliteChatRuntime({
    candidate,
    auth,
    releaseOnDispose: false,
    clock: () => ++clockVal,
    id: () => `g2-stream-${scale}-${round}-${++seq}`,
    onAttempt: async attempt => {
      attempts.push(attempt.status)
      await candidate.withDomains({}, domains => domains.usage.record(attempt))
    },
    completion: async opts => {
      for (const part of ['第一段流式回复正文', '\n\n第二段流式回复正文', '\n\n第三段流式回复正文']) {
        opts.onDelta?.(part)
        await new Promise(r => setTimeout(r, 15))
      }
      return { content: '第一段流式回复正文\n\n第二段流式回复正文\n\n第三段流式回复正文', finishReason: 'stop' }
    },
  })
  runtime.activate(recipe.scope)
  const beforeCount = await candidate.withRepositories({}, m => m.count(recipe.scope))
  const stopTrace = resetTrace()
  const t0 = performance.now()
  let sent
  try {
    sent = await runtime.send(recipe.scope.conversationId, {
      text: `请回复三段内容 R${round}`,
      stream: true,
      timing: 'immediate',
      onDelta: d => deltas.push(d.content),
    })
  } finally {
    var counts = stopTrace()
    await runtime.dispose()
  }
  const totalMs = performance.now() - t0
  check(Boolean(sent?.messageId) && deltas.length >= 3 && counts.commit >= 2 && !counts.rollback, 'STREAM_COMMIT')

  const tRead0 = performance.now()
  await candidate.release()
  let replyIds = []
  await candidate.withRepositories({}, async m => {
    const src = await m.get(recipe.scope, sent.messageId)
    const reps = await m.replies(recipe.scope, sent.messageId)
    check(src && src.role === 'user' && reps.messages.length === 3, 'STREAM_3_BUBBLES')
    check(reps.messages.every(r => r.replyToMessageId === sent.messageId && r.turnId === sent.turnId && r.status === 'complete'), 'STREAM_LINKED')
    check((await m.count(recipe.scope)) === beforeCount + 4, 'STREAM_COUNT_AFTER')
    replyIds = reps.messages.map(r => r.id)
  })
  await assertWorld2Untouched(candidate, recipe, 0)
  return {
    ok: true,
    scenario: 'streamSegmentedRepo',
    totalMs,
    reopenReadbackMs: performance.now() - tRead0,
    sourceMessageId: sent.messageId,
    replyIds,
    bubblesCount: 3,
    deltaCount: deltas.length,
    commits: counts.commit,
    otherWorldVerified: true,
  }
}

export async function group2GroupMultiSpeaker() {
  const { candidate, auth, recipe, scale, round } = group2State
  let seq = 0
  let clockVal = 1900000200000 + round * 1000
  const calledSpeakers = []
  const runtime = createKanataSqliteChatRuntime({
    candidate,
    auth,
    releaseOnDispose: false,
    clock: () => ++clockVal,
    id: () => `g2-grp-${scale}-${round}-${++seq}`,
    completion: async opts => {
      calledSpeakers.push(opts.messages[0].content.slice(0, 120))
      return { content: `群聊角色分段A ${seq}\n\n群聊角色分段B ${seq}`, finishReason: 'stop' }
    },
  })
  runtime.activate(recipe.groupScope)
  const beforeGroupCount = await candidate.withRepositories({}, m => m.count(recipe.groupScope))
  const beforePrivCount = await candidate.withRepositories({}, m => m.count(recipe.scope))
  const stopTrace = resetTrace()
  const t0 = performance.now()
  let sent
  try {
    sent = await runtime.send(recipe.groupScope.conversationId, {
      text: `@星野 @白子 请各自发表一条看法 R${round}`,
      stream: true,
      timing: 'immediate',
    })
  } finally {
    var counts = stopTrace()
    await runtime.dispose()
  }
  const totalMs = performance.now() - t0
  check(calledSpeakers.length === 2 && counts.commit >= 3 && !counts.rollback, 'GROUP_TWO_SPEAKERS')

  const tRead0 = performance.now()
  await candidate.release()
  let speakerIds = []
  await candidate.withRepositories({}, async m => {
    const reps = await m.replies(recipe.groupScope, sent.messageId)
    speakerIds = [...new Set(reps.messages.map(r => r.senderId))]
    check(speakerIds.length === 2 && reps.messages.length === 4, 'GROUP_REOPEN_SPEAKERS')
    check((await m.count(recipe.groupScope)) === beforeGroupCount + 5, 'GROUP_COUNT_AFTER')
    check((await m.count(recipe.scope)) === beforePrivCount, 'PRIV_CONV_UNAFFECTED')
  })
  await assertWorld2Untouched(candidate, recipe, 0)
  return {
    ok: true,
    scenario: 'groupMultiSpeakerRepo',
    totalMs,
    reopenReadbackMs: performance.now() - tRead0,
    sourceMessageId: sent.messageId,
    speakerIds,
    replyMessages: 4,
    commits: counts.commit,
    otherWorldVerified: true,
  }
}

export async function group2Batch128() {
  const { candidate, recipe } = group2State
  const batch = JSON.parse(recipes[group2State.scale].batchJson)
  const beforeCount = await candidate.withRepositories({}, m => m.count(recipe.scope))
  const stopTrace = resetTrace()
  const t0 = performance.now()
  let inserted
  try {
    inserted = await candidate.withRepositories({}, m => m.insertBatch(batch))
  } finally {
    var counts = stopTrace()
  }
  const totalMs = performance.now() - t0
  check(inserted.length === 128 && inserted.every(v => v === 'inserted') && counts.begin === 1 && counts.commit === 1 && counts.execute === 128, 'BATCH128_COMMIT')

  const tRead0 = performance.now()
  await candidate.release()
  await candidate.withRepositories({}, async m => {
    check((await m.count(recipe.scope)) === beforeCount + 128, 'BATCH128_COUNT')
    const p = await m.recent(recipe.scope, 50)
    check(p.messages[0].id === batch[batch.length - 1].id, 'BATCH128_RECENT')
  })
  await assertWorld2Untouched(candidate, recipe, 0)
  return {
    ok: true,
    scenario: 'batch128RepositoryCommit',
    totalMs,
    reopenReadbackMs: performance.now() - tRead0,
    rowsWritten: 128,
    commits: counts.commit,
    bridgeExecutes: counts.execute,
    bridgeQueries: counts.query ?? 0,
    otherWorldVerified: true,
  }
}

export async function group2OrdinaryEvents() {
  const { candidate, recipe, scale, round } = group2State
  const worldId = recipe.scope.worldId
  const actorId = recipe.actorId
  const relId = recipe.relationshipId
  const items = []

  const runKind = async (kind, fields, verifyFn) => {
    const idemp = `g2-evt-${kind}-${scale}-${round}`
    const proposed = await candidate.withDomains({}, ({ events }) => events.proposeAcknowledged(fields, idemp))
    check(Boolean(proposed?.id), kind + '_PROPOSED')
    const stopTrace = resetTrace()
    const t0 = performance.now()
    let ack
    try {
      ack = await candidate.withDomains({}, ({ events }) => events.commitAcknowledged(worldId, proposed.id, 1))
    } finally {
      var counts = stopTrace()
    }
    const totalMs = performance.now() - t0
    check(ack?.id === proposed.id && counts.begin === 1 && counts.commit === 1 && !counts.rollback, kind + '_COMMIT')

    const tRead0 = performance.now()
    await candidate.release()
    const readInfo = await candidate.withDomains({}, domains => verifyFn(domains, proposed.id))
    await assertWorld2Untouched(candidate, recipe, 0)
    items.push({ kind, totalMs, reopenReadbackMs: performance.now() - tRead0, eventId: proposed.id, commits: counts.commit, ...readInfo })
    return proposed.id
  }

  // 1) move event
  const moveLoc = `M7 合成地点-${scale}-${round}`
  await runKind('move', {
    worldId, participantIds: [actorId], sourceRefs: [], causedByEventIds: [],
    visibility: 'private', summary: `move-${round}`, effectiveAt: 1600 + round * 10,
    kind: 'move', causality: 'explicit', action: { instanceId: actorId, location: moveLoc },
  }, async ({ events, characters }, eid) => {
    const ev = await events.managedEvent(worldId, eid)
    const aud = await events.audits(worldId, eid)
    const eff = await events.effects(worldId, eid)
    const ch = await characters.getInstance(worldId, actorId)
    check(ev?.status === 'committed' && aud.entries.length === 1 && eff.entries.length === 1 && ch.state.location === moveLoc, 'MOVE_READBACK')
    return { status: ev.status, auditCount: aud.entries.length, effectCount: eff.entries.length, location: ch.state.location }
  })

  // 2) support event on relationship
  const relBefore = await candidate.withDomains({}, ({ events }) => events.relationship(worldId, relId))
  await runKind('support', {
    worldId, participantIds: recipe.relationshipParticipants, sourceRefs: [], causedByEventIds: [],
    visibility: 'private', summary: `support-${round}`, effectiveAt: 1601 + round * 10,
    kind: 'support', causality: 'explicit', action: { relationshipId: relId },
  }, async ({ events }, eid) => {
    const relAfter = await events.relationship(worldId, relId)
    const aud = await events.audits(worldId, eid)
    check(Math.abs(relAfter.dimensions.trust - (relBefore.dimensions.trust + 0.03)) < 1e-6 && aud.entries.length === 1, 'SUPPORT_READBACK')
    return { status: 'committed', auditCount: aud.entries.length, trustAfter: relAfter.dimensions.trust }
  })

  // 3) rest event
  await runKind('rest', {
    worldId, participantIds: [actorId], sourceRefs: [], causedByEventIds: [],
    visibility: 'private', summary: `rest-${round}`, effectiveAt: 1602 + round * 10,
    kind: 'rest', causality: 'explicit', action: { instanceId: actorId },
  }, async ({ events, characters }, eid) => {
    const ch = await characters.getInstance(worldId, actorId)
    const aud = await events.audits(worldId, eid)
    check(ch.state.mood === '放松' && aud.entries.length === 1, 'REST_READBACK')
    return { status: 'committed', auditCount: aud.entries.length, moodAfter: ch.state.mood, energyAfter: ch.state.energy }
  })

  // 4) conflict event + explicit revoke event transaction
  const conflictId = await runKind('conflict', {
    worldId, participantIds: recipe.relationshipParticipants, sourceRefs: [], causedByEventIds: [],
    visibility: 'private', summary: `conflict-${round}`, effectiveAt: 1603 + round * 10,
    kind: 'conflict', causality: 'explicit', action: { relationshipId: relId },
  }, async ({ events }, eid) => {
    const ev = await events.managedEvent(worldId, eid)
    check(ev?.status === 'committed', 'CONFLICT_READBACK')
    return { status: ev.status }
  })

  const preview = await candidate.withDomains({}, ({ events }) => events.openRevocation(worldId, conflictId))
  const stopRevoke = resetTrace()
  const tRev0 = performance.now()
  let revCounts
  try {
    await candidate.withDomains({}, ({ events }) => events.confirmRevocation(
      preview.plan,
      preview.plan.uncertainCount > 0 ? 'mark-needs-review' : undefined,
      `cmd-revoke-${scale}-${round}`,
    ))
  } finally {
    revCounts = stopRevoke()
  }
  const revokeMs = performance.now() - tRev0
  check(revCounts.begin === 1 && revCounts.commit === 1 && !revCounts.rollback, 'REVOKE_COMMIT')
  const tRevRead0 = performance.now()
  await candidate.release()
  await candidate.withDomains({}, async ({ events }) => {
    const ev = await events.managedEvent(worldId, conflictId)
    const relFinal = await events.relationship(worldId, relId)
    const aud = await events.audits(worldId, conflictId)
    check(ev?.status === 'revoked' && aud.entries.length >= 2 && Math.abs(relFinal.dimensions.trust - (relBefore.dimensions.trust + 0.03)) < 1e-6, 'REVOKE_REBUILD_READBACK')
  })
  await assertWorld2Untouched(candidate, recipe, 0)
  items.push({ kind: 'revoke', totalMs: revokeMs, reopenReadbackMs: performance.now() - tRevRead0, eventId: conflictId, commits: revCounts.commit, status: 'revoked' })

  return { ok: true, scenario: 'ordinaryEventsRepo', events: items, totalMs: items.reduce((s, x) => s + x.totalMs, 0), otherWorldVerified: true }
}

export async function group2EditDeleteDependents() {
  const { candidate, recipe } = group2State
  const scope = recipe.scope
  const worldId = scope.worldId
  const rootId = recipe.dependentRootMessageId // 'message-one' which has reply 'message-two', 'memory-one', 'event-one', 'task-one'
  const rootBefore = await candidate.withRepositories({}, m => m.get(scope, rootId))
  check(rootBefore && rootBefore.revision === 2 && !rootBefore.deleted, 'EDIT_DEL_ROOT_BASELINE')

  // 1) Edit via real messages.revise -> dependents become needsReview/stale/cancelled/stopped + audits!
  const stopEdit = resetTrace()
  const tEdit0 = performance.now()
  let editRes, editCounts
  try {
    editRes = await candidate.withRepositories({}, m => m.revise(scope, rootId, rootBefore.revision, {
      content: '编辑后的受引用消息正文',
      deleted: false,
    }))
  } finally {
    editCounts = stopEdit()
  }
  const editMs = performance.now() - tEdit0
  check(editRes.revision === rootBefore.revision + 1 && editCounts.begin === 1 && editCounts.commit === 1 && !editCounts.rollback, 'EDIT_COMMIT')

  const tEditRead0 = performance.now()
  await candidate.release()
  await candidate.withRepositories({}, async (messages, _c, _d, domains) => {
    const edited = await messages.get(scope, rootId)
    const reply = await messages.get(scope, 'message-two')
    const mem = (await domains.memories.listManaged(worldId, '', 50)).entries.find(e => e.id === 'memory-one')
    const evt = await domains.events.managedEvent(worldId, 'event-one')
    const evtAud = await domains.events.audits(worldId, 'event-one')
    const actor = await domains.characters.getInstance(worldId, recipe.actorRootInstanceId)
    check(edited.content === '编辑后的受引用消息正文' && edited.revision === 3 && !edited.deleted, 'EDIT_MSG_READBACK')
    check(reply && reply.status === 'stopped' && reply.revision === 2, 'EDIT_REPLY_STOPPED')
    check(mem && mem.status === 'stale', 'EDIT_MEM_STALE')
    check(evt && evt.status === 'needsReview' && evtAud.entries.length >= 1, 'EDIT_EVENT_NEEDS_REVIEW')
    check(actor && actor.state.mood === '保留独立效果', 'EDIT_EFFECT_REBUILT_TO_INDEPENDENT')
  })
  const editReadbackMs = performance.now() - tEditRead0
  await assertWorld2Untouched(candidate, recipe, 0)

  // 2) Delete via real messages.revise -> deleted=true + redacts message_audits!
  const stopDel = resetTrace()
  const tDel0 = performance.now()
  let delRes, delCounts
  try {
    delRes = await candidate.withRepositories({}, m => m.revise(scope, rootId, editRes.revision, {
      content: '',
      deleted: true,
    }))
  } finally {
    delCounts = stopDel()
  }
  const deleteMs = performance.now() - tDel0
  check(delRes.revision === editRes.revision + 1 && delCounts.begin === 1 && delCounts.commit === 1 && !delCounts.rollback, 'DELETE_COMMIT')

  const tDelRead0 = performance.now()
  await candidate.release()
  await candidate.withRepositories({}, async messages => {
    const deleted = await messages.get(scope, rootId)
    check(deleted && deleted.deleted === true && deleted.revision === 4 && deleted.content === '（已删除的原始记录）', 'DELETE_REDACTED')
    let auditText = ''
    let auditCursor
    do {
      const auditChunk = await messages.jsonChunk(scope, rootId, { kind: 'audit', auditId: 'message-audit-one', side: 'next' }, auditCursor)
      auditText += auditChunk.fragment
      auditCursor = auditChunk.cursor ?? undefined
    } while (auditCursor)
    check(JSON.parse(auditText).content === '（已删除的原始记录）', 'DELETE_AUDIT_REDACTED')
  })
  const deleteReadbackMs = performance.now() - tDelRead0
  await assertWorld2Untouched(candidate, recipe, 0)

  return {
    ok: true,
    scenario: 'editDeleteDependentsRepo',
    editMs,
    editReadbackMs,
    deleteMs,
    deleteReadbackMs,
    totalMs: editMs + deleteMs,
    reopenReadbackMs: editReadbackMs + deleteReadbackMs,
    commits: editCounts.commit + delCounts.commit,
    dependentsVerified: ['reply:stopped', 'memory:stale', 'event:needsReview', 'effect:rebuilt', 'audit:redacted'],
    otherWorldVerified: true,
  }
}

const MIGRATOR_NATIVE_PRAGMAS = new Map([
  ['PRAGMA user_version', 'SELECT user_version FROM pragma_user_version'],
  ['PRAGMA application_id', 'SELECT application_id FROM pragma_application_id'],
  ['PRAGMA foreign_keys', 'SELECT foreign_keys FROM pragma_foreign_keys'],
  ['PRAGMA foreign_key_check', 'SELECT * FROM pragma_foreign_key_check'],
  ['PRAGMA integrity_check', 'SELECT integrity_check FROM pragma_integrity_check'],
])

function wrapMigratorOperation(operation, breakdown) {
  return {
    async transaction(action) {
      const sample = { calls: 1, totalMs: 0, queryMs: 0, dataWriteMs: 0, journalWriteMs: 0, commitMs: 0, writes: 0 }
      let phase = 'setupAndJournal'
      const start = performance.now()
      migrationTxnTiming = sample
      try {
        return await operation.transaction(tx => action({
          async query(sql, params = []) {
            if (sql.includes('FROM data_migrations ORDER BY collection LIMIT 1025')) phase = 'verification'
            const before = performance.now()
            try { return await tx.query(MIGRATOR_NATIVE_PRAGMAS.get(sql) ?? sql, params) }
            finally { sample.queryMs += performance.now() - before }
          },
          async execute(sql, params = []) {
            const journalSql = /^(?:INSERT INTO|UPDATE) data_migrations\b/i.test(sql)
            if (sql.startsWith('UPDATE data_migrations SET cursor_json=')) phase = 'batchImport'
            const before = performance.now()
            try { return await tx.execute(sql, params) }
            finally {
              sample[journalSql ? 'journalWriteMs' : 'dataWriteMs'] += performance.now() - before
              if (!journalSql) sample.writes++
            }
          },
          ...(tx.executeBatch ? {
            async executeBatch(commands) {
              const before = performance.now()
              try { return await tx.executeBatch(commands) }
              finally {
                sample.dataWriteMs += performance.now() - before
                sample.writes += commands.length
                sample.nativeBatchCalls = (sample.nativeBatchCalls ?? 0) + 1
              }
            },
          } : {}),
        }))
      } finally {
        migrationTxnTiming = null
        sample.totalMs = performance.now() - start
        const sums = breakdown[phase] ??= {}
        for (const [key, value] of Object.entries(sample)) sums[key] = (sums[key] ?? 0) + value
      }
    },
  }
}

// Only instrumentation wrappers that opt in read this progress signal.
function reportM7QaStage(name) {
  if (globalThis.__m7QaStage !== undefined) globalThis.__m7QaStage = name
}

export async function group2BatchImportMigrator(scale, round, rollbackProbe = false) {
  reportM7QaStage('migration:fixture-and-auth')
  check([1000, 10000, 100000].includes(scale), 'MIGRATOR_SCALE')
  const baseData = JSON.parse(recipes.migratorBaseJson)
  const w0 = baseData.worlds[0].id
  const c0 = baseData.conversations[0].id
  const senderId = baseData.identities.find(i => i.worldId === w0).id
  const messages = Array.from({ length: scale }, (_, i) => ({
    id: `mig-${scale}-${round}-${String(i).padStart(6, '0')}`,
    worldId: w0,
    conversationId: c0,
    role: 'user',
    senderType: 'user',
    senderId,
    senderNameSnapshot: '合成用户',
    content: `迁移批量导入消息 #${i} 合成正文`,
    createdAt: 1750000000000 + i,
    revision: 1,
    status: 'complete',
    turnId: `mig-turn-${Math.floor(i / 2)}`,
    batchId: `mig-batch-${Math.floor(i / 10)}`,
  }))
  const data = { ...baseData, version: 2, messages }
  const fp = sha256Text(`m7-migrator-${scale}-${round}`)

  const pinia = createPinia()
  setActivePinia(pinia)
  const auth = useAuthStore()
  await auth.loadAuthData({ checkBiometric: false })
  const password = `M7-Mig-${scale}-${round}-${crypto.randomUUID()}`
  check(await auth.setMasterPassword(password), 'MIG_PW')
  auth.lockApp()
  check(await auth.unlockWithPassword(password), 'MIG_UNLOCK')
  const access = buildMountedCandidateAccess(auth)
  const candidate = createKanataSqliteCandidate({ syntheticOnly: true, auth, access, bridge: observedBridge })

  const source = {
    async read(pw) {
      check(pw === password, 'MIG_SOURCE_PW')
      return { status: 'ready', recovered: false, hasPendingSave: false, saveError: '', data, fingerprint: fp }
    },
  }

  let migResult
  let rollbackVerified = false
  const breakdown = {}
  let counts
  const t0 = performance.now()
  try {
    if (rollbackProbe) {
      let injected = false
      let rejected = false
      try {
        await candidate.run({ create: true }, operation => {
          const wrapped = {
            transaction: action => operation.transaction(tx => action({
              ...tx,
              query: (sql, params) => tx.query(MIGRATOR_NATIVE_PRAGMAS.get(sql) ?? sql, params),
              async executeBatch(commands) {
                const message = commands.find(item => item.sql.startsWith('INSERT INTO messages('))
                if (message && !injected) {
                  injected = true
                  return tx.executeBatch([message, message])
                }
                return tx.executeBatch(commands)
              },
            })),
          }
          return createKanataDataMigrator({ operation: wrapped, source, syntheticOnly: true, batchSize: 50 }).migrate(password)
        })
      } catch (error) {
        rejected = error?.code === 'KANATA_SQLITE_TRANSACTION_FAILED'
      }
      check(injected && rejected, 'NATIVE_BATCH_DUPLICATE_NOT_REJECTED')
      await candidate.release()
      await candidate.withRepositories({}, async mRepo => {
        check(await mRepo.count({ worldId: w0, conversationId: c0 }) === 0, 'NATIVE_BATCH_PARTIAL_ROWS')
      })
      rollbackVerified = true
    }
    reportM7QaStage('migration:mount-and-import')
    await candidate.run({ create: !rollbackProbe }, async operation => {
      const stopTrace = resetTrace()
      try {
        const migrator = createKanataDataMigrator({ operation: wrapMigratorOperation(operation, breakdown), source, syntheticOnly: true, batchSize: 50 })
        reportM7QaStage('migration:import-batches-and-verify')
        migResult = await migrator.migrate(password)
      } finally {
        counts = stopTrace()
      }
    })
    const totalMs = performance.now() - t0
    check(migResult?.status === 'complete' && migResult.counts.messages === scale, 'MIG_COMPLETE_COUNT')

    reportM7QaStage('migration:reopen-readback')
    const tRead0 = performance.now()
    await candidate.release()
    await candidate.withRepositories({}, async mRepo => {
      const actual = await mRepo.count({ worldId: w0, conversationId: c0 })
      check(actual === scale, 'MIG_REOPEN_COUNT')
      const recent = await mRepo.recent({ worldId: w0, conversationId: c0 }, 50)
      check(recent.messages.length === 50 && recent.messages[0].id === messages[scale - 1].id, 'MIG_REOPEN_RECENT')
    })
    return {
      ok: true,
      scenario: 'batchImportMigratorRepo',
      scale,
      round,
      totalMs,
      reopenReadbackMs: performance.now() - tRead0,
      importedMessages: scale,
      transactionProfile: breakdown,
      outsideTransactionsMs: Math.max(0, totalMs - Object.values(breakdown).reduce((a, b) => a + b.totalMs, 0)),
      verifiedTableCount: migResult.verifiedTableCount,
      commits: counts.commit ?? 0,
      sourceFingerprint: migResult.sourceFingerprint,
      ...(rollbackProbe ? { rollbackVerified } : {}),
    }
  } finally {
    reportM7QaStage('migration:dispose')
    await candidate.dispose()
    auth.lockApp()
  }
}

export async function group2TwoPopulatedWorldsIsolation(perWorldCount, round) {
  reportM7QaStage('isolation:fixture-and-auth')
  const recipe = JSON.parse(recipes[perWorldCount].recipeJson)
  const pinia = createPinia()
  setActivePinia(pinia)
  const auth = useAuthStore()
  await auth.loadAuthData({ checkBiometric: false })
  const password = `M7-2W-${round}-${crypto.randomUUID()}`
  check(await auth.setMasterPassword(password), '2W_PW')
  auth.lockApp()
  check(await auth.unlockWithPassword(password), '2W_UNLOCK')
  const access = buildMountedCandidateAccess(auth)
  const candidate = createKanataSqliteCandidate({ syntheticOnly: true, auth, access, bridge: observedBridge })

  const w1Scope = recipe.scope
  const w2Scope = recipe.otherWorldScope
  const w1Id = w1Scope.worldId
  const w2Id = w2Scope.worldId
  try {
    reportM7QaStage('isolation:prepare-schema')
    await candidate.run({ create: true }, op => op.transaction(async tx => {
      for (const { sql, parameters } of recipe.commands) await tx.execute(sql, parameters)
    }))
    // Populate BOTH World 1 and World 2 equally without altering the frozen Capacity recipe!
    await candidate.run({}, async op => {
      reportM7QaStage('isolation:seed-world-1')
      const s1 = await op.transaction(tx => tx.execute(recipe.growthSeedSql, recipe.seedArgs))
      reportM7QaStage('isolation:seed-world-2')
      const s2 = await op.transaction(tx => tx.execute(recipe.growthSeedSql, [
        perWorldCount, w2Scope.conversationId, w2Scope.worldId, w2Scope.conversationId, recipe.otherWorldSenderId,
      ]))
      check(s1.affectedRows === perWorldCount && s2.affectedRows === perWorldCount, '2W_SEED_COUNTS')
    })
    // Also insert a shared keyword message in World 2 to verify search & query isolation
    await candidate.withRepositories({}, async m => {
      await m.insert({
        id: `w2-probe-keyword-${round}`, ...w2Scope, role: 'user', senderType: 'user',
        senderId: recipe.otherWorldSenderId, senderNameSnapshot: '二世界用户',
        content: `M7跨世界隔离探针 #${round} 你好`, createdAt: 1999999000000, revision: 1,
        status: 'complete', turnId: 'w2-turn', batchId: 'w2-batch',
      })
    })
    reportM7QaStage('isolation:check-world-2-before')
    const w2CountBefore = await candidate.withRepositories({}, m => m.count(w2Scope))
    const w2RecentBefore = await candidate.withRepositories({}, m => m.recent(w2Scope, 50))
    const w2SearchBefore = await candidate.withRepositories({}, m => m.searchHistory(w2Scope, `M7跨世界隔离探针 #${round}`))
    check(w2CountBefore === perWorldCount + 1 && w2SearchBefore.messages.length === 1, '2W_W2_BEFORE')

    reportM7QaStage('isolation:mutate-world-1')
    // Perform mixed mutations on World 1 ONLY
    const t0 = performance.now()
    await candidate.withRepositories({}, async m => {
      await m.insert({
        id: `w1-mut-${round}`, ...w1Scope, role: 'user', senderType: 'user',
        senderId: recipe.senderId, senderNameSnapshot: '一世界用户',
        content: `一世界写入与检索探针 #${round}`, createdAt: 1999999001000, revision: 1,
        status: 'complete', turnId: 'w1-turn', batchId: 'w1-batch',
      })
      await m.revise(w1Scope, recipe.dependentRootMessageId, 2, { content: '一世界修改依赖', deleted: false })
      const w1SearchHitW2Keyword = await m.searchHistory(w1Scope, `M7跨世界隔离探针 #${round}`)
      check(w1SearchHitW2Keyword.messages.length === 0, 'W1_SEARCH_MUST_NOT_SEE_W2')
      const w1GetW2 = await m.get(w1Scope, `w2-probe-keyword-${round}`)
      check(w1GetW2 === null, 'W1_GET_MUST_NOT_SEE_W2')
    })
    await candidate.withDomains({}, async ({ events }) => {
      const ev = await events.proposeAcknowledged({
        worldId: w1Id, participantIds: [recipe.actorId], sourceRefs: [], causedByEventIds: [],
        visibility: 'private', summary: `w1-iso-evt-${round}`, effectiveAt: 1800,
        kind: 'move', causality: 'explicit', action: { instanceId: recipe.actorId, location: '隔离测试地点' },
      }, `w1-iso-evt-${round}`)
      await events.commitAcknowledged(w1Id, ev.id, 1)
    })
    const totalMs = performance.now() - t0

    reportM7QaStage('isolation:reopen-and-verify')
    await candidate.release()
    await candidate.withRepositories({}, async m => {
      const w2CountAfter = await m.count(w2Scope)
      const w2RecentAfter = await m.recent(w2Scope, 50)
      const w2GetW1 = await m.get(w2Scope, `w1-mut-${round}`)
      check(w2CountAfter === w2CountBefore && w2GetW1 === null, 'W2_COUNT_ISOLATION')
      check(JSON.stringify(w2RecentAfter.messages) === JSON.stringify(w2RecentBefore.messages), 'W2_RECENT_IDENTICAL')
    })
    return {
      ok: true,
      scenario: 'twoPopulatedWorldsIsolation',
      perWorldCount,
      world1Id: w1Id,
      world2Id: w2Id,
      w2CountBefore,
      w2CountAfter: w2CountBefore,
      totalMs,
      isolationVerified: true,
    }
  } finally {
    reportM7QaStage('isolation:dispose')
    await candidate.dispose()
    auth.lockApp()
  }
}

export async function group2Close() {
  if (!group2State) return { ok: true }
  try {
    await group2State.candidate?.dispose()
  } finally {
    group2State.auth?.lockApp()
    group2State = null
  }
  return { ok: true }
}

export async function closeActiveCandidate() {
  try {
    if (activeCandidate) await activeCandidate.dispose()
  } finally {
    activeCandidate = null
    activeAccess = null
    activeAuth?.lockApp()
    appAuth?.lockApp?.()
    activeAuth = null
    appAuth = null
  }
  return { ok: true }
}

// ---------- Group 3: App-Coordinator Full Backup ----------
export async function group3FullBackupFromVue(password, sourceId, targetName, scale, round) {
  const app = document.querySelector('#app')?.__vue_app__
  check(Boolean(app), 'G3_BACKUP_VUE_REQUIRED')
  const pinia = app.config.globalProperties.$pinia
  setActivePinia(pinia)
  const stores = pinia._s
  const auth = stores.get('auth')
  const protectedAccess = stores.get('protectedAccess')
  check(Boolean(auth && protectedAccess), 'G3_STORES_REQUIRED')

  if (auth.isLocked) {
    const unlocked = await auth.unlockWithPassword(password, {
      unlockApp: true,
      nativeBridge: Capacitor.Plugins?.KanataM6RestoreBridge,
    })
    check(unlocked === true, 'G3_BACKUP_UNLOCK')
  }
  check(await protectedAccess.ensureModules(), 'G3_BACKUP_ENSURE_MODULES')
  const vault = await protectedAccess.getRuntimeStore('passwords')
  vault.addRecord({
    id: `m7-bkp-v-${scale}-${round}`,
    appName: 'M7SyntheticApp',
    account: `u${round}@synth.invalid`,
    password: `Vault-Pwd-${round}`,
    category: '工作',
  })
  await vault.flush()

  // 1) App non-chat + registry exportFull() via createFullBackupRuntime()
  const tApp0 = performance.now()
  const fullRuntime = createFullBackupRuntime()
  const nonChatSnapshot = await fullRuntime.exportFull()
  const appExportMs = performance.now() - tApp0
  check(nonChatSnapshot && nonChatSnapshot.version >= 13 && nonChatSnapshot.data?.passwords?.length >= 1, 'G3_NONCHAT_EXPORT_INVALID')

  // 2) Full 53-table SQLite Scheme C encrypted export over KanataM6SyntheticPortable Bridge
  const portable = Capacitor.Plugins?.KanataM6SyntheticPortable
  check(Boolean(portable), 'G3_PORTABLE_PLUGIN_MISSING')
  const tBridge0 = performance.now()
  const started = await portable.controlStartExport({
    sourceId,
    targetName,
    clientRequestId: `m7-g3-bkp-${scale}-${round}-${crypto.randomUUID()}`,
  })
  check(Boolean(started?.handle), 'G3_EXPORT_START_HANDLE')
  let poll
  const deadline = Date.now() + 180000
  while (Date.now() < deadline) {
    poll = await portable.controlPollStatus({ handle: started.handle })
    if (poll.state === 'COMPLETED' || poll.state === 'FAILED' || poll.state === 'CANCELLED') break
    await new Promise(r => setTimeout(r, 80))
  }
  const bridgeExportMs = performance.now() - tBridge0
  check(poll && poll.state === 'COMPLETED' && poll.verifiedReadback === true && poll.finalFileBytes > 0, 'G3_EXPORT_INCOMPLETE')
  return {
    ok: true,
    scenario: 'fullBackupAppCoordinator',
    appExportMs,
    bridgeExportMs,
    totalMs: appExportMs + bridgeExportMs,
    appBackupVersion: nonChatSnapshot.version,
    vaultRecordsExported: nonChatSnapshot.data.passwords.length,
    kpb1Bytes: poll.finalFileBytes,
    tablesDone: poll.tablesDone,
    dataFrames: poll.dataFrames,
    verifiedReadback: poll.verifiedReadback,
  }
}
