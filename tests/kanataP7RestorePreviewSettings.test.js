import test from 'node:test'
import assert from 'node:assert/strict'
import {
  PORTABLE_SETTINGS_ROUTE as route,
  resolvePortableSettingsRoute,
} from '../src/application/kanataP7RestorePreviewSettings.js'

const exact = { status: 'p7-unavailable', platform: 'android', packageId: 'com.yubin.formyself.p7qa', isP7Qa: true }
const legacy = { status: 'legacy', platform: 'android', packageId: 'com.yubin.formyself', isP7Qa: false }
const success = { state: 'NATIVE_REAUTHENTICATION_REQUIRED', canCommit: false }
const options = extra => ({
  readIdentity: () => exact,
  readPreview: true,
  isPreviewRegistered: () => true,
  probe: () => success,
  ...extra,
})

test('Settings recognizes legacy Android without asking P7 native bridge', async () => {
  let calls = 0
  assert.equal(await resolvePortableSettingsRoute(options({
    readIdentity: () => legacy,
    isPreviewRegistered: () => { calls++; return true },
    probe: () => { calls++; return success },
  })), route.LEGACY)
  assert.equal(calls, 0)
})

test('Settings offers only native reauthentication status for exact P7, never legacy', async () => {
  assert.equal(await resolvePortableSettingsRoute(options()), route.NATIVE_AUTH_REQUIRED)
  for (const changes of [
    { readPreview: false, probe: () => assert.fail('staging must not consult preview') },
    { isPreviewRegistered: () => false },
    { probe: () => ({ ...success, canCommit: true }) },
    { probe: () => ({ ...success, ownerId: 'unexpected' }) },
    { probe: () => ({ state: 'UNAVAILABLE', canCommit: false }) },
  ]) assert.equal(await resolvePortableSettingsRoute(options(changes)), route.BLOCKED)
})

test('Settings refuses unknown, malformed or misleading package and a timed-out preview', async () => {
  for (const identity of [null, { ...legacy, packageId: exact.packageId }, { ...exact, packageId: legacy.packageId }]) {
    assert.equal(await resolvePortableSettingsRoute(options({ readIdentity: () => identity })), route.BLOCKED)
  }
  assert.equal(await resolvePortableSettingsRoute(options({
    probe: () => new Promise(() => {}), timeoutMs: 5,
  })), route.BLOCKED)
  assert.equal(await resolvePortableSettingsRoute(options({
    readIdentity: () => Promise.reject(new Error('unavailable')),
  })), route.BLOCKED)
})
