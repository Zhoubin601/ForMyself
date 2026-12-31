import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { mkdtemp, rmdir, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import CryptoJS from 'crypto-js'
import sharp from 'sharp'
import { connect, pause, store, uiSet } from '../api-key-20261023/cdp.mjs'
import { buildFullBackupSnapshot, getFullBackupCounts, normalizeFullBackupSnapshot } from '../../../src/services/fullBackup.js'
import { addDays } from '../../../src/shared/date.js'

const serial = process.env.FORMYSELF_DEVICE_SERIAL
assert.match(serial || '', /^emulator-\d+$/, 'Use a dedicated Android emulator')
const avd = process.env.FORMYSELF_TEST_AVD
assert.match(avd || '', /^ForMyself_Synthetic_[a-zA-Z0-9_]+$/, 'Use an isolated synthetic AVD')
const pkg = 'com.yubin.formyself'
const alias = pkg + '.ai-api-key.v1'
const otherAlias = pkg + '.qa-other'
const password = 'Synthetic-Android-QA-Only'
const oldKey = 'SYNTHETIC-OLD-API-KEY'
const newKey = 'SYNTHETIC-NEW-API-KEY'
const restoredKey = 'SYNTHETIC-RESTORED-API-KEY'
const credentialFile = 'shared_prefs/NativeBiometricSharedPreferences.xml'
const inputFile = '/sdcard/Download/ForMyself-QA-import.json'
const dumpFile = '/data/local/tmp/formyself-qa-ui.xml'
const adb = (args, options = {}) => execFileSync(join(process.env.ANDROID_HOME, 'platform-tools', 'adb.exe'),
  ['-s', serial, ...args], { windowsHide: true, encoding: 'utf8', timeout: 20000, maxBuffer: 16 * 1024 * 1024, ...options })
const nativeBio = 'window.Capacitor.Plugins.NativeBiometric'
const settings = store('settings')
const auth = store('auth')
const report = label => console.log('PASS ' + label)
const hash = data => createHash('sha256').update(data).digest('hex')
const decode = (data, pass) => JSON.parse(CryptoJS.AES.decrypt(data, pass).toString(CryptoJS.enc.Utf8))
const exportText = '导出完整数据加密备份 (.json)'
const exportEnabled = `[...document.querySelectorAll('button')].some(node=>node.textContent.trim()===${JSON.stringify(exportText)}&&!node.disabled)`

let page, outputFile

async function buildSyntheticData(shape, today) {
  const { counts } = shape
  const rows = (name, make) => Array.from({ length: counts[name] }, (_value, i) => make(i))
  const moodStart = addDays(today, -Math.max(1, counts.mood))
  const timestamp = Date.parse('2025-06-01T00:00:00Z')
  const width = 420
  const height = Math.max(1, Math.round(shape.size * 0.60 / (width * 3)))
  const pixels = Buffer.alloc(width * height * 3)
  let random = 54321
  for (let index = 0; index < pixels.length; index++) {
    random ^= random << 13
    random ^= random >>> 17
    random ^= random << 5
    pixels[index] = random & 255
  }
  const background = await sharp(pixels, { raw: { width, height, channels: 3 } }).png().toBuffer()
  const snapshot = buildFullBackupSnapshot({
    savings: rows('savings', i => ({ id: 'qa-saving-' + i, name: 'Synthetic goal ' + i, target: 5000, records: [{ amount: 50 }] })),
    weight: rows('weight', i => ({ id: 'qa-weight-' + i, date: addDays(moodStart, i), weight: 65 + i % 10 / 10 })),
    mood: rows('mood', i => ({ id: 'qa-mood-' + i, date: addDays(moodStart, i), mood: 'normal', note: 'Synthetic mood ' + i })),
    moodMetadata: { trackingStartDate: moodStart },
    passwords: rows('passwords', i => ({ id: 'qa-vault-' + i, appName: 'Synthetic vault entry ' + i, password: 'fake-' + i })),
    schedules: { series: rows('schedules', i => ({ id: 'qa-schedule-' + i, title: 'Synthetic calendar ' + i, startDate: addDays(moodStart, i) })) },
    todos: { tasks: rows('todos', i => ({ id: 'qa-todo-' + i, title: 'Synthetic todo ' + i, startDate: addDays(moodStart, i) })) },
    chat: {
      messages: rows('chatMessages', i => ({
        id: 'qa-chat-' + i, role: i % 2 ? 'assistant' : 'user', content: 'Synthetic backup message ' + i,
        createdAt: timestamp + i * 1000, status: 'complete'
      })),
      memories: rows('chatMemories', i => ({
        id: 'qa-memory-' + i, key: 'qa-memory-' + i, content: 'Synthetic memory ' + i, scope: 'user', category: 'QA',
        createdAt: timestamp + i * 1000, updatedAt: timestamp + i * 1000
      }))
    },
    settings: {
      ai: { url: 'https://synthetic.invalid', key: restoredKey, model: 'qa-restored-model' },
      banner: { prefix: 'Synthetic backup banner' },
      warmHomeEnabled: false,
      requireAppUnlock: true,
      customBg: 'data:image/png;base64,' + background.toString('base64')
    }
  })
  assert.deepEqual(getFullBackupCounts(snapshot), counts)
  return snapshot
}

async function eventually(action, description, timeout = 25000) {
  const until = Date.now() + timeout
  let failure
  while (Date.now() < until) {
    try { if (await action()) return }
    catch (error) { failure = error }
    await pause(300)
  }
  throw new Error('Timed out: ' + description, { cause: failure })
}
async function coldStart() {
  page?.close()
  page = null
  adb(['shell', 'am', 'force-stop', pkg])
  adb(['shell', 'am', 'start', '-n', pkg + '/.MainActivity'])
  await eventually(async () => {
    const pid = adb(['shell', 'pidof', pkg]).trim()
    if (!/^\d+$/.test(pid)) return false
    adb(['forward', 'tcp:9380', 'localabstract:webview_devtools_remote_' + pid])
    page = await connect()
    return true
  }, 'attach to isolated WebView')
  await page.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-reduced-motion', value: 'reduce' }] })
  await page.until(`!!${auth}?.isDataLoaded`)
  if (await page.evaluate(`${auth}.isLocked`)) {
    await page.until("!!document.querySelector('.lock-screen input')")
    await page.evaluate(uiSet('.lock-screen input', password))
    await page.evaluate("document.querySelector('.lock-btn').click()")
    await page.until(`!${auth}.isLocked`)
  }
  await page.until(`!!${settings}?.isDataLoaded`)
}
const open = section => page.evaluate(`${settings}.openGeneralSettingsSection(${JSON.stringify(section)})`)
const waitStatus = status => page.until(`${settings}.apiKeyStorageStatus === ${JSON.stringify(status)}`)
const dialog = message => page.until(`document.querySelector('.feedback-card')?.textContent.includes(${JSON.stringify(message)})`)
const toast = message => page.until(`document.querySelector('.toast-viewport')?.textContent.includes(${JSON.stringify(message)})`)
async function click(text, selector = 'button') {
  const target = `[...document.querySelectorAll(${JSON.stringify(selector)})].find(node => node.getClientRects().length && node.textContent.trim() === ${JSON.stringify(text)} && !node.disabled)`
  await page.until(`!!${target}`)
  const response = await page.send('Runtime.evaluate', {
    expression: `(!!${target} && (${target}.click(), true))`,
    userGesture: true,
    returnByValue: true
  })
  assert.equal(response.result.value, true, 'Activate the rendered WebView button: ' + text)
}
async function waitForPicker() {
  await eventually(() => /documentsui/i.test(adb(['shell', 'dumpsys', 'activity', 'activities'])
    .split('\n').find(line => line.includes('topResumedActivity=')) || ''), 'Android document picker')
}
async function tapNative(match) {
  await eventually(() => {
    adb(['shell', 'uiautomator', 'dump', dumpFile])
    const xml = adb(['exec-out', 'cat', dumpFile])
    const target = [...xml.matchAll(/<node [^>]+>/g)].map(item => item[0]).find(match)
    const bounds = target?.match(/bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/)?.slice(1).map(Number)
    if (!bounds) return false
    const [left, top, right, bottom] = bounds
    adb(['shell', 'input', 'tap', String(Math.round((left + right) / 2)), String(Math.round((top + bottom) / 2))])
    return true
  }, 'native picker control')
}
const requireNoKey = () => page.evaluate(`${nativeBio}.isCredentialsSaved({server:${JSON.stringify(alias)}}).then(x=>x.isSaved===false)`)
const setNativeCredential = (server, key) => page.evaluate(`${nativeBio}.setCredentials(${JSON.stringify({
  server, username: 'formyself', password: key, accessControl: 0
})})`)
const hasNativeCredential = (server, key) => page.evaluate(`${nativeBio}.getCredentials({server:${JSON.stringify(server)}}).then(x=>x.password===${JSON.stringify(key)})`)
async function enterKey(key) {
  await open('ai')
  await page.until("!document.querySelector('#ai-api-key')?.disabled && !!document.querySelector('#ai-api-key')")
  await page.evaluate(uiSet('#ai-provider-url', 'https://synthetic.invalid'))
  await page.evaluate(uiSet('#ai-model', 'qa-local-model'))
  await page.evaluate(uiSet('#ai-api-key', key))
  await click('保存配置')
  await toast('AI 配置已保存')
}
async function corruptApiCiphertext() {
  page.close()
  adb(['shell', 'am', 'force-stop', pkg])
  const field = /(<string name="com\.yubin\.formyself\.ai-api-key\.v1-password">)[^<]+(<\/string>)/
  const xml = adb(['exec-out', 'run-as', pkg, 'cat', credentialFile])
  assert.match(xml, field)
  adb(['exec-in', 'run-as', pkg, 'tee', credentialFile], { input: xml.replace(field, '$1AAAA$2') })
  await coldStart()
  await waitStatus('load-error')
}
async function resolveCorruption() {
  await open('data')
  await click(exportText)
  await dialog('请在「AI 服务」中重试读取')
  await click('知道了', '.feedback-confirm')
  await open('ai')
  await click('删除旧配置', '.ai-settings-section button')
  await dialog('删除旧的 AI 配置')
  await click('取消', '.feedback-cancel')
  assert.equal(await page.evaluate("document.querySelector('#ai-api-key').disabled"), true)
  await click('删除旧配置', '.ai-settings-section button')
  await click('删除旧配置', '.feedback-confirm')
  await waitStatus('empty')
  assert.equal(await requireNoKey(), true)
  assert.equal(await page.evaluate(`!${settings}.aiApiKey && ${settings}.aiProviderUrl === 'https://api.deepseek.com' && ${settings}.aiModel === 'deepseek-chat' && !document.querySelector('#ai-api-key').disabled`), true)
}
async function importBackup(deviceFile) {
  await click('导入完整数据数据还原')
  await waitForPicker()
  await selectDownloads()
  const basename = deviceFile.split('/').at(-1)
  await tapNative(node => node.includes('text="' + basename + '"'))
  await dialog('恢复完整备份')
  await click('覆盖并恢复', '.feedback-confirm')
  await toast('完整数据恢复成功')
}
async function selectDownloads() {
  await tapNative(node => node.includes('content-desc="Show roots"'))
  await tapNative(node => node.includes('text="Downloads"'))
}
function savedFiles() {
  return adb(['shell', 'find', '/sdcard/Download/', '/sdcard/Documents/', '-name', 'ForMyself_Full_Backup_*.json'])
    .trim().split(/\r?\n/).filter(line => line.startsWith('/sdcard/'))
}
function assertNoStagedFiles() {
  assert.equal(adb(['exec-out', 'run-as', pkg, 'ls', 'cache/backup-exports']).trim(), '')
}
async function stageSyntheticInput(data) {
  const directory = await mkdtemp(join(tmpdir(), 'formyself-backup-qa-'))
  const file = join(directory, 'synthetic-import.json')
  try {
    await writeFile(file, data)
    adb(['push', file, inputFile])
    assert.equal(hash(adb(['exec-out', 'cat', inputFile])), hash(data))
  } finally {
    await rm(file, { force: true })
    await rmdir(directory)
  }
}

assert.equal(adb(['emu', 'avd', 'name']).split('\n')[0].trim(), avd)
process.env.QA_CDP_PORT = '9380'
// A large synthetic wallpaper keeps the encrypted file above the Activity transaction limit.
const shape = {
  size: 1024 * 1024,
  counts: { savings: 20, weight: 100, mood: 150, passwords: 40, schedules: 30, todos: 10, chatMessages: 600, chatMemories: 40 }
}
const snapshot = await buildSyntheticData(shape, adb(['shell', 'date', '+%F']).trim())
const encryptedInput = CryptoJS.AES.encrypt(JSON.stringify(snapshot), password).toString()
try {
  adb(['shell', 'svc', 'wifi', 'disable'])
  adb(['shell', 'svc', 'data', 'disable'])
  await coldStart()
  if (await page.evaluate(`${settings}.apiKeyStorageStatus === 'load-error'`)) {
    await resolveCorruption()
    report('retained baseline corruption recovered after APK upgrade')
  }
  await enterKey(oldKey)
  await setNativeCredential(otherAlias, 'SYNTHETIC-OTHER-CREDENTIAL')
  await corruptApiCiphertext()
  await open('ai')
  await click('重试读取已保存的配置')
  await waitStatus('load-error')
  await setNativeCredential(alias, oldKey)
  await click('重试读取已保存的配置')
  await waitStatus('saved')
  assert.equal(await page.evaluate(`${settings}.aiApiKey === ${JSON.stringify(oldKey)}`), true)
  report('retry reads the same key once native storage is readable')

  await corruptApiCiphertext()
  await resolveCorruption()
  assert.equal(await hasNativeCredential(otherAlias, 'SYNTHETIC-OTHER-CREDENTIAL'), true)
  await enterKey(newKey)
  await coldStart()
  assert.equal(await page.evaluate(`${settings}.aiApiKey === ${JSON.stringify(newKey)}`), true)
  assert.equal(await hasNativeCredential(alias, newKey), true)
  report('backup shows the read failure; cancel preserves it; scoped delete and replacement survive cold start')

  await stageSyntheticInput(encryptedInput)
  adb(['shell', 'am', 'broadcast', '-a', 'android.intent.action.MEDIA_SCANNER_SCAN_FILE', '-d', 'file://' + inputFile])
  await open('data')
  await importBackup(inputFile)
  await coldStart()
  assert.equal(await hasNativeCredential(alias, restoredKey), true)
  report('full import through native picker and product coordinator survives cold start')

  await open('data')
  const before = savedFiles()
  await click(exportText)
  await waitForPicker()
  adb(['shell', 'input', 'keyevent', 'KEYCODE_BACK'])
  await page.until(exportEnabled)
  assert.deepEqual(savedFiles(), before)
  assertNoStagedFiles()
  report('Android save picker canceled without a target or leftover cache file')
  await click(exportText)
  await waitForPicker()
  await selectDownloads()
  await tapNative(node => /:id\/action_menu_select"|text="save"/i.test(node))
  await toast('完整备份已保存')
  await page.until(exportEnabled)
  assertNoStagedFiles()
  outputFile = savedFiles().find(file => !before.includes(file))
  assert.ok(outputFile, 'Android created a new backup file in the chosen directory')
  const encryptedOutput = adb(['exec-out', 'cat', outputFile])
  assert.ok(Buffer.byteLength(encryptedOutput) > 1024 * 1024)
  assert.match(encryptedOutput, /^U2FsdGVkX1/)
  const decoded = decode(encryptedOutput, password)
  assert.equal(decoded.version, 12)
  const exported = normalizeFullBackupSnapshot(decoded)
  assert.throws(() => decode(encryptedOutput, 'Synthetic-wrong-password'))
  assert.deepEqual(getFullBackupCounts(exported), shape.counts)
  assert.equal(exported.settings.ai.key === restoredKey, true)
  assert.equal(hash(exported.settings.customBg), hash(snapshot.settings.customBg))
  assert.equal(exported.data.chat.messages[0].content, snapshot.data.chat.messages[0].content)
  report('Android canceled cleanly and saved verifiable AES v12 data for every module')
  await importBackup(outputFile)
  report('saved file re-imported through the product coordinator')
  await page.evaluate(`${settings}.updateRequireAppUnlock(false)`)
  await coldStart()
  assert.equal(await page.evaluate(`!${auth}.isLocked && !${auth}.savedMasterPwd`), true)
  await open('data')
  await click(exportText)
  await dialog('安全验证')
  await click('取消', '.feedback-cancel')
  await page.until(exportEnabled)
  assert.deepEqual(savedFiles(), [...before, outputFile])
  await click(exportText)
  await dialog('安全验证')
  await page.evaluate(uiSet('.feedback-input', password))
  await click('验证', '.feedback-confirm')
  await waitForPicker()
  adb(['shell', 'input', 'keyevent', 'KEYCODE_BACK'])
  await page.until(exportEnabled)
  report('optional entry mode requires verification before export and supports cancellation')
  console.log(JSON.stringify({ counts: shape.counts, exportedBytes: Buffer.byteLength(encryptedOutput), emulator: avd }))
} finally {
  page?.close()
  adb(['forward', '--remove', 'tcp:9380'])
  adb(['shell', 'rm', '-f', inputFile, dumpFile, ...(outputFile ? [outputFile] : [])])
}
