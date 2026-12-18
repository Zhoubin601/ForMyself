import test from 'node:test'
import assert from 'node:assert/strict'
import {
  PORTABLE_SETTINGS_ROUTE as route,
  PORTABLE_SETTINGS_SELECTION as selection,
  resolvePortableSettingsRoute,
  runPortableSettingsSelection,
  createPortableSettingsEntryScope,
  runPortableLegacySettingsAction,
} from '../src/application/kanataP7RestorePreviewSettings.js'

const exact = { status: 'p7-unavailable', platform: 'android', packageId: 'com.yubin.formyself.p7qa', isP7Qa: true }
const legacy = { status: 'legacy', platform: 'android', packageId: 'com.yubin.formyself', isP7Qa: false }
const success = { state: 'NATIVE_REAUTHENTICATION_REQUIRED', canCommit: false }
const options = extra => ({
  readIdentity: () => exact,
  readStorageRoute: () => ({ packageId: legacy.packageId, state: 'LEGACY' }),
  isSyntheticRestoreRegistered: () => false,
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

test('Settings native picker runs once with no browser input after exact native proof', async () => {
  for (const state of [selection.PICKER_CANCELLED_READ_ONLY, selection.PICKER_SELECTION_DISCARDED]) {
    const order = []
    const result = await runPortableSettingsSelection(options({
      isCurrent: () => true,
      probe: () => { order.push('probe'); return success },
      checkSystemPicker: (...args) => {
        assert.deepEqual(args, [])
        order.push('native-picker')
        return { state, canCommit: false }
      },
    }))
    assert.equal(result, state)
    assert.deepEqual(order, ['probe', 'native-picker'])
  }
})

test('Settings never falls through from a native error or invalid result into legacy', async () => {
  for (const native of [
    () => null,
    () => { throw new Error('native unavailable') },
    () => ({ state: 'UNAVAILABLE', canCommit: false }),
    () => ({ state: selection.LEGACY, canCommit: false }),
    () => ({ state: selection.PICKER_SELECTION_DISCARDED, canCommit: true }),
    () => ({ state: selection.PICKER_SELECTION_DISCARDED, canCommit: false, uri: 'unexpected' }),
  ]) {
    assert.equal(await runPortableSettingsSelection(options({
      isCurrent: () => true, checkSystemPicker: native,
    })), selection.BLOCKED)
  }
})

test('Settings preserves legacy only for confirmed legacy and does not launch native on stale or unknown scope', async () => {
  const never = () => assert.fail('native picker must not launch')
  assert.equal(await runPortableSettingsSelection(options({
    readIdentity: () => legacy, isCurrent: () => true, checkSystemPicker: never,
  })), selection.LEGACY)
  for (const extra of [
    { readIdentity: () => null, isCurrent: () => true },
    { isPreviewRegistered: () => false, isCurrent: () => true },
    { isCurrent: () => false },
  ]) {
    assert.equal(await runPortableSettingsSelection(options({
      ...extra, checkSystemPicker: never,
    })), selection.BLOCKED)
  }
  let current = true
  assert.equal(await runPortableSettingsSelection(options({
    isCurrent: () => current,
    checkSystemPicker: async () => {
      current = false
      return { state: selection.PICKER_CANCELLED_READ_ONLY, canCommit: false }
    },
  })), selection.BLOCKED)
})

test('leaving and re-entering Settings cannot renew an in-flight native picker request', async () => {
  const view = createPortableSettingsEntryScope()
  let finish, entered
  const enteredProbe = new Promise(resolve => { entered = resolve })
  const nativeProbe = new Promise(resolve => { finish = resolve })
  const operation = runPortableSettingsSelection(options({
    isCurrent: view.capture(() => true),
    probe: () => { entered(); return nativeProbe },
    checkSystemPicker: () => assert.fail('a departed Settings request cannot launch the picker'),
  }))
  await enteredProbe
  view.invalidate()
  view.invalidate()
  finish({ state: 'NATIVE_REAUTHENTICATION_REQUIRED', canCommit: false })
  assert.equal(await operation, selection.BLOCKED)
  assert.equal(await runPortableSettingsSelection(options({
    isCurrent: view.capture(() => true),
    checkSystemPicker: async () => {
      view.invalidate()
      view.invalidate()
      return { state: selection.PICKER_SELECTION_DISCARDED, canCommit: false }
    },
  })), selection.BLOCKED)
})

test('ordinary Android restore refuses stale legacy identity without exact native storage agreement', async () => {
  for (const readStorageRoute of [
    undefined,
    () => null,
    () => { throw new Error('missing plugin method') },
    () => new Promise(() => {}),
    () => ({ packageId: legacy.packageId, state: 'UNKNOWN' }),
    () => ({ packageId: legacy.packageId, state: 'SQLITE_CONFIGURED' }),
    () => ({ packageId: exact.packageId, state: 'LEGACY' }),
    () => ({ packageId: legacy.packageId, state: 'LEGACY', extra: true }),
    () => Object.assign([], { packageId: legacy.packageId, state: 'LEGACY' }),
  ]) {
    assert.equal(await resolvePortableSettingsRoute(options({
      readIdentity: () => legacy, readStorageRoute, timeoutMs: 5,
      isPreviewRegistered: () => assert.fail('ordinary SQLite must not use the QA plugin'),
    })), route.BLOCKED)
  }
  assert.equal(await resolvePortableSettingsRoute(options({
    readIdentity: () => ({ ...legacy, packageId: 'com.other.android' }),
    readStorageRoute: () => assert.fail('unknown package must not reach native route'),
  })), route.BLOCKED)
})

test('isolated M6 restore requires both the exact package and its native registration', async () => {
  const identity = { ...legacy, packageId: 'com.yubin.formyself.m2qa' }
  assert.equal(await resolvePortableSettingsRoute(options({
    readIdentity: () => identity, isSyntheticRestoreRegistered: () => false,
  })), route.BLOCKED)
  assert.equal(await runPortableSettingsSelection(options({
    readIdentity: () => identity, isSyntheticRestoreRegistered: () => true,
    readStorageRoute: () => assert.fail('M6 may not borrow ordinary product authority'),
    isCurrent: () => true, checkSystemPicker: () => assert.fail('M6 may not borrow P7 picker'),
  })), selection.LEGACY_SYNTHETIC)
  assert.equal(await resolvePortableSettingsRoute(options({
    readIdentity: () => legacy, isSyntheticRestoreRegistered: () => true,
    readStorageRoute: () => ({ packageId: legacy.packageId, state: 'UNKNOWN' }),
  })), route.BLOCKED)
})

test('each ordinary Android route resolution reads the independent native state anew', async () => {
  let state = 'LEGACY'
  const deps = options({
    readIdentity: () => legacy,
    readStorageRoute: () => ({ packageId: legacy.packageId, state }),
  })
  assert.equal(await resolvePortableSettingsRoute(deps), route.LEGACY)
  state = 'SQLITE_CONFIGURED'
  assert.equal(await resolvePortableSettingsRoute(deps), route.BLOCKED)
})

test('retained legacy maintenance refuses P7, missing authority and session changes', async () => {
  let calls = 0
  let current = true
  const params = {
    isAndroid: () => true,
    isCurrent: () => current,
    action: () => ++calls,
    denied: null,
  }
  for (const state of [route.BLOCKED, route.NATIVE_AUTH_REQUIRED, undefined]) {
    assert.equal(await runPortableLegacySettingsAction({ ...params, readRoute: () => state }), null)
  }
  assert.equal(await runPortableLegacySettingsAction({
    ...params, readRoute: () => { throw new Error('unavailable') },
  }), null)
  assert.equal(await runPortableLegacySettingsAction({
    ...params, readRoute: async () => { current = false; return route.LEGACY },
  }), null)
  assert.equal(calls, 0)
  current = true
  for (const state of [route.LEGACY, route.LEGACY_SYNTHETIC]) {
    assert.ok(await runPortableLegacySettingsAction({ ...params, readRoute: () => state }))
  }
  assert.ok(await runPortableLegacySettingsAction({
    ...params, isAndroid: () => false, readRoute: () => assert.fail('web must not probe Android'),
  }))
  assert.equal(calls, 3)
})
