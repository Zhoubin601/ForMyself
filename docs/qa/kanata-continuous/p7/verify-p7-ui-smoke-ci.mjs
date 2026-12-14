import assert from 'node:assert/strict'
import { execFile } from 'node:child_process'
import { randomBytes, randomUUID } from 'node:crypto'
import { writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { setTimeout as pause } from 'node:timers/promises'
import { promisify } from 'node:util'
import { chromium } from 'playwright-core'

const pkg = 'com.yubin.formyself.p7qa'
const serial = process.argv[2]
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
const receipts = { scope: 'synthetic-android-ui-smoke', stages: [] }
const isApi34 = await call('shell', 'getprop', 'ro.build.version.sdk') === '34'
assert.ok(isApi34 && await call('shell', 'getprop', 'ro.kernel.qemu') === '1')

let detail = 'stage-entry'
async function attach() {
  detail = 'start-app-activity'
  await call('shell', 'input', 'keyevent', 'KEYCODE_WAKEUP')
  await call('shell', 'wm', 'dismiss-keyguard')
  await call('shell', 'am', 'start', '-n', pkg + '/com.yubin.formyself.MainActivity')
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
  const view = { port, browser: null }
  views.push(view)
  detail = 'connect-webview-cdp'
  view.browser = await chromium.connectOverCDP('http://127.0.0.1:' + port, { noDefaults: true, timeout: 20_000 })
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
  page.setDefaultTimeout(45_000)
  await page.route('**/*', route => appHost(route.request().url()) ? route.continue() : route.abort())
  detail = 'verify-native-package'
  await page.waitForFunction(() => typeof window.Capacitor?.Plugins?.App?.getInfo === 'function')
  assert.equal(await page.evaluate(async () => (await window.Capacitor.Plugins.App.getInfo()).id), pkg)
  return page
}

async function stop() {
  await call('shell', 'am', 'force-stop', pkg)
  // pidof returns 1 for no process; any numeric pid means force-stop did not take.
  const pid = await call('shell', 'pidof', pkg).catch(error => {
    if (error.code === 1 && !error.killed) return ''
    throw new Error('PID check failed')
  })
  assert.equal(pid, '')
}

async function openChat(page, password, fresh) {
  detail = fresh ? 'initialize-master-password' : 'unlock-existing-app'
  const input = page.getByPlaceholder('输入主密码', { exact: true })
  if (fresh) await page.getByText('第一次见面，请配置安全主密码', { exact: true }).waitFor()
  await input.fill(password)
  await page.getByRole('button', { name: fresh ? '初始化并进入' : '解锁进入', exact: true }).click()
  await input.waitFor({ state: 'hidden' })
  detail = 'open-kanata-navigation'
  await page.getByRole('button', { name: '打开导航菜单', exact: true }).click()
  await page.locator('.drawer [role="button"]').filter({ hasText: '彼方' }).click()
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

let stage = 'first-launch'
try {
  const password = 'Synthetic-P7-' + randomBytes(8).toString('hex')
  const marker = 'P7_SEND_' + randomBytes(8).toString('hex')
  let page = await attach()
  let container = await openChat(page, password, true)
  await container.getByText('新库中暂无世界。', { exact: true }).waitFor()
  receipts.stages.push(stage)

  stage = 'seed-empty-database'
  await stop()
  const seed = await call('shell', 'am', 'instrument', '-w', '-r',
    '-e', 'class', 'com.yubin.formyself.KanataP7SendFixtureSeedTest',
    '-e', 'p7QaPassword', password, pkg + '.test/androidx.test.runner.AndroidJUnitRunner')
  assert.match(seed, /^OK \(1 test\)\r?$/m)
  assert.match(seed, /^INSTRUMENTATION_CODE: -1\r?$/m)
  assert.doesNotMatch(seed, /^INSTRUMENTATION_STATUS_CODE: -/m)
  receipts.stages.push(stage)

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
  await stop()
  page = await attach()
  container = await openChat(page, password, false)
  messages = await openFixture(container)
  detail = 'verify-persisted-source'
  await messages.getByText(marker, { exact: true }).waitFor()
  assert.equal(await messages.getByText(marker, { exact: true }).count(), 1)
  receipts.stages.push(stage)
  receipts.result = 'stored-and-reopened'
} catch {
  // A Playwright/ADB exception can include command arguments or test inputs.
  // Publish only fixed stage names, never raw messages, synthetic keys or content.
  receipts.result = 'failed'
  receipts.failedStage = stage
  receipts.failedDetail = detail
  process.exitCode = 1
} finally {
  await stop().catch(() => { process.exitCode = 1; receipts.cleanup = 'process-stop-failed' })
  while (views.length) {
    const { port, browser } = views.pop()
    await browser?.close().catch(() => {})
    await call('forward', '--remove', 'tcp:' + port).catch(() => {
      process.exitCode = 1
      receipts.cleanup = 'forward-remove-failed'
    })
  }
  await writeFile('p7-smoke-artifacts/ui-smoke.json', JSON.stringify(receipts, null, 2) + '\n')
  console.log(JSON.stringify(receipts))
}
