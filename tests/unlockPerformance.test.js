import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { join } from 'node:path'
import { moduleRegistry } from '../src/application/moduleRegistry.js'
import { afterInteractivePaint } from '../src/services/appPerformance.js'

const read = path => readFileSync(join(process.cwd(), 'src', path), 'utf8')

test('解锁先绘制忙碌状态并防止重复提交', () => {
  const app = read('App.vue')
  const controller = read('composables/useAppController.js')
  assert.match(app, /:disabled="isUnlocking"/)
  assert.match(app, /正在解锁…/)
  assert.match(controller, /if \(isUnlocking\.value\) return false/)
  assert.match(controller, /await afterInteractivePaint\(\)[\s\S]+?const ok = await action\(\)/)
})

test('主密码通过后主页先绘制且受保护数据在随后加载', () => {
  const controller = read('composables/useAppController.js')
  assert.match(controller, /if \(ok\) await finishUnlock\(\)/)
  assert.match(controller, /afterTwoPaints\(start\)/)
  assert.match(read('stores/protectedAccess.js'), /status\[module\] = 'loading'/)
})

test('非首页组件和受保护 Store 不进入首屏静态依赖', () => {
  const registry = read('application/moduleRegistry.js')
  const controller = read('composables/useAppController.js')
  const home = read('components/HomeView.vue')
  const chat = moduleRegistry.get('chat')
  assert.equal(chat.name, 'KanataView')
  assert.equal(typeof chat.loadView, 'function')
  assert.equal(chat.access, 'protected')
  assert.equal(chat.cache, false)
  assert.doesNotMatch(registry, /^import .*View/m)
  assert.match(read('application/kanataP7ProtectedChatRuntime.js'), /import\('\.\.\/features\/chat\/kanataStore\.js'\)/)
  assert.doesNotMatch(read('application/kanataP7ProtectedChatRuntime.js'), /^import .*kanataStore/m)
  assert.doesNotMatch(controller, /^import .*chatStore/m)
  assert.doesNotMatch(home, /useChatStore/)
})

test('首次指纹启用在主页主动触发而不阻塞密码解锁', () => {
  const auth = read('stores/auth.js')
  const home = read('components/HomeView.vue')
  assert.doesNotMatch(auth.match(/const unlockWithPassword[\s\S]*?const unlockWithBiometric/)?.[0] || '', /provisionBiometricCredential\(password\)/)
  assert.match(auth, /const enableBiometricUnlock = async/)
  assert.match(home, /启用指纹快捷解锁/)
  assert.match(home, /emit\('dismiss-biometric'\)/)
})


test('WebView 暂停出帧时，认证不等帧且清理未触发的回调', async () => {
  const beforeRequest = Object.getOwnPropertyDescriptor(globalThis, 'requestAnimationFrame')
  const beforeCancel = Object.getOwnPropertyDescriptor(globalThis, 'cancelAnimationFrame')
  let cancelled
  Object.defineProperty(globalThis, 'requestAnimationFrame', { configurable: true, value: () => 19 })
  Object.defineProperty(globalThis, 'cancelAnimationFrame', { configurable: true, value: handle => { cancelled = handle } })
  try {
    const waitsForFrame = afterInteractivePaint(8)
    assert.equal(cancelled, undefined)
    await waitsForFrame
    assert.equal(cancelled, 19)
  } finally {
    if (beforeRequest) Object.defineProperty(globalThis, 'requestAnimationFrame', beforeRequest)
    else delete globalThis.requestAnimationFrame
    if (beforeCancel) Object.defineProperty(globalThis, 'cancelAnimationFrame', beforeCancel)
    else delete globalThis.cancelAnimationFrame
  }
})
