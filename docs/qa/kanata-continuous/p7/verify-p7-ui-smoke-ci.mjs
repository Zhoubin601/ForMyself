import { p7LoadBridgeStages, p7LoadDiagnosticCodes } from '../../../../src/application/kanataP7LoadDiagnostics.js'
import assert from 'node:assert/strict'
import { execFile } from 'node:child_process'
import { randomBytes, randomUUID } from 'node:crypto'
import { writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { setTimeout as pause } from 'node:timers/promises'
import { promisify } from 'node:util'
import { classifyP7ExitInfo } from './p7-ui-exit-info.mjs'
import { chromium } from 'playwright-core'
import { readDevtoolsJson, singleLocalPageTarget, summarizeTransport } from './p7-ui-transport-observation.mjs'

const pkg = 'com.yubin.formyself.p7qa'
const [serial, mode, ...unexpected] = process.argv.slice(2)
assert.ok(!unexpected.length && (mode === undefined || mode === '--read-query-100k'))
const readQuery = mode === '--read-query-100k'
const appHost = url => {
  try {
    const item = new URL(url)
    return ['http:', 'https:'].includes(item.protocol) && item.host === 'localhost'
  } catch {
    return false
  }
}
assert.equal(process.env.GITHUB_ACTIONS, 'true')
assert.equal(process.env.RUNNER_ENVIRONMENT, 'github-hosted')
assert.equal(process.env.GITHUB_REF, 'refs/heads/Kanata')
assert.match(serial ?? '', /^emulator-[0-9]+$/)
const adb = join(process.env.ANDROID_HOME, 'platform-tools', 'adb')
const exec = promisify(execFile)
const call = async (...args) => (await exec(adb, ['-s', serial, ...args], {
  encoding: 'utf8', timeout: 45_000,
})).stdout.trim()
const views = []
const receipts = { scope: readQuery ? 'synthetic-android-read-query-diagnostic' : 'synthetic-android-ui-smoke', stages: [] }
const isApi34 = await call('shell', 'getprop', 'ro.build.version.sdk') === '34'
assert.ok(isApi34 && await call('shell', 'getprop', 'ro.kernel.qemu') === '1')

let detail = 'stage-entry'
let diagnosticPage
const exitRead = async (...args) => (await exec(adb, ['-s', serial, 'shell', ...args], {
  encoding: 'utf8', timeout: 750, maxBuffer: 131072,
})).stdout.trim()
const deviceClock = () => exitRead('date', "'+%Y-%m-%d %H:%M:%S.%3N %z'").catch(() => null)
async function releaseTransport() {
  diagnosticPage = undefined
  while (views.length) {
    const { port, browser } = views.pop()
    await browser?.close().catch(() => {})
    await call('forward', '--remove', 'tcp:' + port)
  }
}

async function attach() {
  detail = 'start-app-activity'
  await call('shell', 'input', 'keyevent', 'KEYCODE_WAKEUP')
  await call('shell', 'wm', 'dismiss-keyguard')
  const launchMark = performance.now()
  const launchClock = await deviceClock()
  await call('shell', 'am', 'start', '-W', '-n', pkg + '/com.yubin.formyself.MainActivity')
  detail = 'wait-for-webview-socket'
  let pid = ''
  for (let i = 0; i < 90; i += 1) {
    pid = await call('shell', 'pidof', pkg).catch(() => '')
    if (/^\d+$/.test(pid)) {
      const sockets = await call('shell', 'cat', '/proc/net/unix').catch(() => '')
      if (sockets.includes('webview_devtools_remote_' + pid)) break
    }
    pid = ''
    await pause(500)
  }
  assert.match(pid, /^\d+$/)
  detail = 'forward-webview-socket'
  const port = await call('forward', 'tcp:0', 'localabstract:webview_devtools_remote_' + pid)
  assert.match(port, /^\d+$/)
  const view = { port, pid, launchClock, launchMark, browser: null, events: [], initialTarget: Promise.resolve(null) }
  const note = event => { if (view.events.length < 12) view.events.push(event) }
  views.push(view)
  detail = 'connect-webview-cdp'
  view.browser = await chromium.connectOverCDP('http://127.0.0.1:' + port, { noDefaults: true, timeout: 20_000 })
  view.browser.on('disconnected', () => note('browser-disconnected'))
  detail = 'wait-for-local-webview-navigation'
  // CDP can attach while the freshly started WebView is still on about:blank.
  // Only select the actual localhost app after it navigates, never an arbitrary page.
  let page
  for (let i = 0; i < 80; i += 1) {
    page = view.browser.contexts().flatMap(context => context.pages())
      .find(candidate => !candidate.isClosed() && appHost(candidate.url()))
    if (page) break
    await pause(250)
  }
  assert.ok(page, 'Exact local WebView page not found')
  diagnosticPage = page
  page.on('close', () => note('page-closed'))
  page.on('crash', () => note('page-crashed'))
  page.on('framenavigated', frame => { if (frame === page.mainFrame()) note('main-frame-navigated') })
  // Do not await or alter the UI path. Capture a baseline only for a single eligible target.
  view.initialTarget = readDevtoolsJson(port, 'list').then(items => singleLocalPageTarget(items, appHost))
  page.setDefaultTimeout(45_000)
  await page.route('**/*', route => appHost(route.request().url()) ? route.continue() : route.abort())
  detail = 'verify-native-package'
  await page.waitForFunction(() => typeof window.Capacitor?.Plugins?.App?.getInfo === 'function')
  assert.equal(await page.evaluate(async () => (await window.Capacitor.Plugins.App.getInfo()).id), pkg)
  return page
}

async function transportOnFailure(view) {
  const sample = async (...args) => (await exec(adb, ['-s', serial, ...args], {
    encoding: 'utf8', timeout: 2100, maxBuffer: 262144,
  })).stdout.trim()
  const safe = (...args) => sample(...args).catch(() => null)
  const peekPid = () => sample('shell', 'pidof', pkg).catch(error =>
    error?.code === 1 && !error.killed && !error.stderr?.trim() ? '' : null)
  const [state, pidNow, sockets, forwards, targets, initialTarget, version] = await Promise.all([
    safe('get-state'), peekPid(), safe('shell', 'cat', '/proc/net/unix'),
    safe('forward', '--list'), readDevtoolsJson(view.port, 'list'), view.initialTarget,
    readDevtoolsJson(view.port, 'version'),
  ])
  return summarizeTransport({ state, pidNow, sockets, forwards, serial, pid: view.pid, port: view.port, targets,
    initialTarget, version: typeof version?.Browser === 'string', events: view.events })
}

async function stop() {
  await call('shell', 'am', 'force-stop', pkg)
  // Confirm the old app process is gone before acquiring another WebView.
  for (let attempt = 0; attempt < 30; attempt++) {
    const pid = await call('shell', 'pidof', pkg).catch(error => {
      if (error.code === 1 && !error.killed) return ''
      throw new Error('PID check failed')
    })
    if (!pid) return
    await pause(200)
  }
  assert.fail('Previous app process did not stop')
}

async function verifyStorageBoot(page, fresh) {
  detail = 'verify-storage-boot-route'
  await page.waitForFunction(() => ['p7-fresh', 'p7-ready', 'blocked'].some(
    route => performance.getEntriesByName('kanata:p7:boot:' + route, 'mark').length > 0))
  const observed = await page.evaluate(() => ['p7-fresh', 'p7-ready', 'blocked'].filter(
    route => performance.getEntriesByName('kanata:p7:boot:' + route, 'mark').length > 0))
  assert.deepEqual(observed, [fresh ? 'p7-fresh' : 'p7-ready'])
  receipts.bootRoutes ??= []
  receipts.bootRoutes.push(observed[0])
}

async function openChat(page, password, fresh) {
  await verifyStorageBoot(page, fresh)
  detail = fresh ? 'wait-for-new-auth-form' : 'wait-for-returning-auth-or-home'
  const input = page.getByPlaceholder('输入主密码', { exact: true })
  const menu = page.getByRole('button', { name: '打开导航菜单', exact: true })
  const submit = page.getByRole('button', { name: fresh ? '初始化并进入' : '解锁进入', exact: true })
  if (fresh) {
    await page.getByText('第一次见面，请配置安全主密码', { exact: true }).waitFor()
    await submit.waitFor()
  } else {
    // Observe the real app's initial state. A returning app may already be on
    // Home, but its SQLite authority is still checked below in the same way.
    await Promise.any([submit.waitFor(), menu.waitFor()])
  }
  if (fresh || !await menu.isVisible()) {
    detail = 'enter-synthetic-password'
    await input.fill(password)
    detail = fresh ? 'submit-initialization' : 'submit-returning-unlock'
    // CDP Enter sometimes leaves the real form untouched on Android. Blur
    // the input first so IME layout changes do not steer the user-facing
    // button click; Playwright then checks that the button is actionable.
    assert.equal(await input.evaluate((element, expected) => element.value === expected, password), true)
    await input.blur()
    const before = await page.evaluate(() => performance.getEntriesByName('unlock:start', 'mark').length)
    await submit.click()
    detail = 'wait-for-auth-action-start'
    await page.waitForFunction(previous =>
      performance.getEntriesByName('unlock:start', 'mark').length > previous, before, { timeout: 10_000 })
    detail = 'wait-for-home-after-auth'
    await menu.waitFor({ state: 'visible' })
  }
  const drawer = page.locator('aside.drawer.open[aria-label="主导航"]')
  const entry = drawer.locator('[role="button"]').filter({
    has: page.locator('.drawer-item-label').filter({ hasText: /^彼方 · Kanata$/ }),
  })
  detail = 'click-navigation-menu'
  await menu.click()
  // A closed drawer is mounted off-screen; never mistake that DOM for the active drawer.
  detail = 'wait-for-drawer-open'
  await drawer.waitFor({ state: 'visible' })
  detail = 'wait-for-kanata-entry'
  await entry.waitFor({ state: 'visible' })
  detail = 'click-kanata-entry'
  await entry.click()
  detail = 'wait-for-kanata-sqlite-view'
  const container = page.locator('[data-test="kanata-p7-sqlite-view"]')
  await container.waitFor()
  detail = 'verify-sqlite-authority'
  const nonce = 'p7-ci-' + randomUUID()
  const proved = await page.evaluate(async nonce => {
    const value = await window.Capacitor.Plugins.KanataRuntimeCapability.handshake({ nonce })
    return value.nonce === nonce && value.ok === true && value.bridgeHandshakeOk === true
      && value.platform === 'android'
      && value.p7SyntheticIdentityActive === true && value.p7SqliteBridgeActivated === true
  }, nonce)
  assert.equal(proved, true)
  return container
}

async function openFixture(container) {
  detail = 'select-fixture-world-and-conversation'
  await container.getByRole('button', { name: 'P7 Send QA World', exact: true }).click()
  await container.getByRole('button', { name: 'P7 Send QA Conversation', exact: true }).click()
  return container.getByRole('list', { name: '最近消息', exact: true })
}

async function measureRecent(container) {
  detail = 'select-read-diagnostic-world'
  const messages = container.getByRole('list', { name: '最近消息', exact: true })
  await container.getByRole('button', { name: 'P7 Send QA World', exact: true }).click()
  await messages.waitFor({ state: 'detached' })
  detail = 'measure-read-diagnostic-click-to-visible'
  const conversation = container.getByRole('button', { name: 'P7 Send QA Conversation', exact: true })
  await conversation.waitFor({ state: 'visible' })
  const start = performance.now()
  await conversation.click()
  await messages.getByText('P7_READ_QUERY_LATEST', { exact: true }).waitFor()
  const totalMs = performance.now() - start
  const rows = messages.locator('li')
  assert.equal(await rows.count(), 50)
  assert.equal(await rows.last().getByText('P7_READ_QUERY_LATEST', { exact: true }).count(), 1)
  assert.equal(await messages.getByText('P7_READ_QUERY_OLDEST', { exact: true }).count(), 0)
  return totalMs
}

let stage = 'first-launch'
try {
  const password = 'Synthetic-P7-' + randomBytes(8).toString('hex')
  const marker = 'P7_SEND_' + randomBytes(8).toString('hex')
  let page = await attach()
  let container = await openChat(page, password, true)
  await container.getByText('新库中暂无世界。', { exact: true }).waitFor()
  receipts.stages.push(stage)

  if (!readQuery) {
    // No fixture writes have run yet: a new process must recognize the
    // app-created empty store as ready instead of offering initialization again.
    stage = 'cold-reopen-before-fixture'
    const firstPid = views.at(-1)?.pid
    detail = 'release-first-install-webview'
    await releaseTransport()
    detail = 'stop-first-install-process'
    await stop()
    page = await attach()
    assert.notEqual(views.at(-1)?.pid, firstPid)
    container = await openChat(page, password, false)
    detail = 'verify-empty-store-after-cold-reopen'
    await container.getByText('新库中暂无世界。', { exact: true }).waitFor()
    receipts.stages.push(stage)
  }

  stage = 'seed-empty-database'
  detail = 'release-pre-seed-webview'
  await releaseTransport()
  detail = 'stop-app-before-fixture'
  await stop()
  const seedArgs = ['shell', 'am', 'instrument', '-w', '-r',
    '-e', 'class', 'com.yubin.formyself.KanataP7SendFixtureSeedTest', '-e', 'p7QaPassword', password,
    ...(readQuery ? ['-e', 'p7QaReadScale', '100000'] : []), pkg + '.test/androidx.test.runner.AndroidJUnitRunner']
  // Fixture creation is outside the timed query. Never expose its command or
  // instrumentation output, which contain synthetic credential arguments.
  detail = 'run-fixture-instrumentation'
  const seedBudgetMs = readQuery ? 210_000 : 45_000
  const seedStartedAt = performance.now()
  let seed
  try {
    seed = (await exec(adb, ['-s', serial, ...seedArgs], {
      encoding: 'utf8', timeout: seedBudgetMs, maxBuffer: 524288,
    })).stdout.trim()
  } catch (error) {
    const elapsedMs = Math.round(performance.now() - seedStartedAt)
    const deadline = error?.killed === true && elapsedMs >= seedBudgetMs - 100
    receipts.seed = { outcome: deadline ? 'deadline-exceeded' : 'command-failed', elapsedMs }
    throw new Error('P7 fixture instrumentation did not complete')
  }
  detail = 'verify-fixture-instrumentation-receipt'
  const seedSucceeded = /^OK \(1 test\)\r?$/m.test(seed) && /^INSTRUMENTATION_CODE: -1\r?$/m.test(seed)
    && !/^INSTRUMENTATION_STATUS_CODE: -|^INSTRUMENTATION_(FAILED|ABORTED):|^FAILURES!!!/m.test(seed)
  receipts.seed = { outcome: seedSucceeded ? 'verified' : 'invalid-receipt', elapsedMs: Math.round(performance.now() - seedStartedAt) }
  assert.equal(seedSucceeded, true)
  // The single fixture test verifies the app-enrolled Auth slot before seeding.
  receipts.appEnrolledAuth = 'native-read-only-verified'
  receipts.stages.push(stage)
  // Instrumentation owns the fixture write only. Never attach the UI driver to
  // a process that was started or is being torn down by AndroidJUnitRunner.
  detail = 'stop-after-fixture-instrumentation'
  await stop()

  if (readQuery) {
    stage = 'read-query-100k'
    page = await attach()
    container = await openChat(page, password, false)
    const firstAfterRelaunchMs = await measureRecent(container)
    const warmMs = []
    for (let sample = 0; sample < 5; sample++) warmMs.push(await measureRecent(container))
    receipts.query = {
      scale: 100000, displayedRows: 50, firstAfterRelaunchMs, warmMs,
      unit: 'host click to visible UI (includes CDP, protected repository query, and render)',
      excludes: 'seed, startup, login, world/conversation discovery; not a device page-cache cold measurement',
    }
    receipts.stages.push(stage)
    receipts.result = 'read-query-observed'
  } else {
    stage = 'explicit-send'
    page = await attach()
    container = await openChat(page, password, false)
    let messages = await openFixture(container)
    detail = 'verify-empty-conversation'
    assert.equal(await messages.locator('li').count(), 0)
    detail = 'click-send-and-read-source'
    await container.locator('[data-test="kanata-p7-send-textarea"]').fill(marker)
    await container.locator('[data-test="kanata-p7-send-submit"]').click()
    await messages.getByText(marker, { exact: true }).waitFor()
    receipts.stages.push(stage)

    stage = 'reopen-and-read'
    await releaseTransport()
    await stop()
    page = await attach()
    container = await openChat(page, password, false)
    messages = await openFixture(container)
    detail = 'verify-persisted-source'
    await messages.getByText(marker, { exact: true }).waitFor()
    assert.equal(await messages.getByText(marker, { exact: true }).count(), 1)
    receipts.stages.push(stage)
    receipts.result = 'stored-and-reopened'
  }
} catch (error) {
  // A Playwright/ADB exception can include sensitive command arguments or test inputs.
  // Emit only fixed labels and allow-listed booleans/boot markers, not exceptions or DOM text.
  const message = typeof error?.message === 'string' ? error.message : ''
  receipts.result = 'failed'
  receipts.failedStage = stage
  receipts.failedDetail = detail
  receipts.failureKind = error?.name === 'TimeoutError' ? 'timeout'
    : /strict mode violation/i.test(message) ? 'selector-ambiguous'
      : /target page, context or browser has been closed|execution context was destroyed|frame was detached/i.test(message)
        ? 'webview-lost' : error?.name === 'AggregateError' ? 'expected-ui-not-found' : 'other'
  const transportView = views.at(-1)
  const transport = transportView ? transportOnFailure(transportView).catch(() => null) : null
  if (diagnosticPage && !diagnosticPage.isClosed() && appHost(diagnosticPage.url())) {
    const capture = diagnosticPage.evaluate(({ diagnosticCodes, bridgeStages }) => {
      const names = ['p7-ready', 'p7-fresh', 'blocked']
      const bootRoute = names.find(route => performance.getEntriesByName('kanata:p7:boot:' + route).length) ?? 'unrecorded'
      const lock = document.querySelector('.lock-screen')
      const dialogs = Array.from(document.querySelectorAll('[role="dialog"]'))
        .filter(dialog => dialog.getClientRects().length > 0)
      const knownDialogTitles = new Map([
        ['数据加载失败', 'protected-load-failed'],
        ['数据尚未保存', 'protected-save-failed'],
        ['主密码太短', 'enrollment-rejected'],
        ['暂时无法解锁', 'unlock-rejected'],
        ['安全验证', 'protected-auth-prompt'],
        ['验证身份', 'protected-auth-choice'],
      ])
      const protectedLoad = Object.fromEntries(['passwords', 'chat'].map(module => {
        const ready = performance.getEntriesByName('protected:' + module + ':ready', 'mark').length > 0
        const started = performance.getEntriesByName('protected:' + module + ':start', 'mark').length > 0
        return [module, ready ? 'ready' : started ? 'started' : 'not-started']
      }))
      const p7LoadError = performance.getEntriesByType('mark').slice().reverse()
        .map(entry => entry.name).find(name => diagnosticCodes.some(code => name === 'kanata:p7:load-error:' + code))
        ?.slice('kanata:p7:load-error:'.length)
      const p7LoadBridgeStage = performance.getEntriesByType('mark').slice().reverse()
        .map(entry => entry.name).find(name => [...bridgeStages, 'none'].some(stage => name === 'kanata:p7:load-bridge-stage:' + stage))
        ?.slice('kanata:p7:load-bridge-stage:'.length)
      return {
        bootRoute,
        lockForm: Boolean(lock?.getClientRects().length),
        navigation: Boolean(document.querySelector('[aria-label="打开导航菜单"]')?.getClientRects().length),
        drawerOpen: Boolean(document.querySelector('aside.drawer.open[aria-label="主导航"]')),
        hasKanataEntry: Array.from(document.querySelectorAll('aside.drawer .drawer-item-label'))
          .some(label => label.textContent?.trim() === '彼方 · Kanata'),
        kanataView: Boolean(document.querySelector('[data-test="kanata-p7-sqlite-view"]')?.getClientRects().length),
        activeDialog: dialogs.length !== 0,
        dialogKinds: [...new Set(dialogs.map(dialog => knownDialogTitles.get(
          dialog.querySelector('h2')?.textContent?.trim()) ?? 'other'))],
        protectedLoad,
        p7LoadError: p7LoadError ?? null,
        p7LoadBridgeStage: p7LoadBridgeStage === 'none' ? null : p7LoadBridgeStage ?? null,
        firstInstallStarted: performance.getEntriesByName('kanata:p7:first-install:start', 'mark').length > 0,
        firstInstallReturned: performance.getEntriesByName('kanata:p7:first-install:returned', 'mark').length > 0,
        passwordRejection: Boolean(document.body?.textContent?.includes('密码验证未通过')),
        unlocking: Boolean(document.querySelector('.unlock-spinner')?.getClientRects().length),
        unlockStarted: performance.getEntriesByName('unlock:start', 'mark').length > 0,
        unlockActionStarted: performance.getEntriesByName('unlock:action-start', 'mark').length > 0,
        unlockVerified: performance.getEntriesByName('unlock:verified', 'mark').length > 0,
      }
    }, { diagnosticCodes: p7LoadDiagnosticCodes, bridgeStages: p7LoadBridgeStages }).catch(() => null)
    receipts.auth = await Promise.race([capture, pause(1000).then(() => null)])
  }
  if (transport) {
    receipts.transport = await transport
    if (receipts.transport?.adbConnected === true && receipts.transport.hostPidStillCurrent === false) {
      const cutoff = await deviceClock()
      const elapsed = performance.now() - transportView.launchMark
      receipts.originalPidExitReason = 'UNKNOWN'
      for (let attempt = 0; attempt < 2 && cutoff && transportView.launchClock; attempt++) {
        const dump = await exitRead('dumpsys', 'activity', 'exit-info', pkg).catch(() => '')
        receipts.originalPidExitReason = classifyP7ExitInfo(dump, transportView.pid, transportView.launchClock, cutoff, elapsed)
        if (receipts.originalPidExitReason !== 'UNKNOWN') break
      }
    }
  }
  process.exitCode = 1
} finally {
  await stop().catch(() => { process.exitCode = 1; receipts.cleanup = 'process-stop-failed' })
  await releaseTransport().catch(() => {
    process.exitCode = 1
    receipts.cleanup = 'forward-remove-failed'
  })
  const file = readQuery ? 'read-query-100k.json' : 'ui-smoke.json'
  await writeFile('p7-smoke-artifacts/' + file, JSON.stringify(receipts, null, 2) + '\n')
  console.log(JSON.stringify(receipts))
}
