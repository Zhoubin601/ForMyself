import test from 'node:test'
import assert from 'node:assert/strict'
import { submitMasterPasswordSetup } from '../src/services/masterPasswordSetup.js'

test('too-short input never enters the credential writer', async () => {
  const status = await submitMasterPasswordSetup('abc', () => {
    assert.fail('must not submit too-short input')
  })
  assert.equal(status, 'TOO_SHORT')
})

test('valid-length rejected or blocked enrollment is not a length error', async () => {
  assert.equal(await submitMasterPasswordSetup('fake-test-master', async () => false), 'REJECTED')
})

test('successful setup submits the exact input, including whitespace', async () => {
  const fixture = '  fake-credential  '
  let calls = 0
  const status = await submitMasterPasswordSetup(fixture, async value => {
    calls += 1
    assert.equal(value, fixture)
    return true
  })
  assert.equal(status, 'SET_UP')
  assert.equal(calls, 1)
})
