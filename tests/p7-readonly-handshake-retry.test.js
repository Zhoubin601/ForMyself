import test from 'node:test'
import assert from 'node:assert/strict'
import { retryP7ReadOnlyHandshake } from '../src/application/p7ReadOnlyHandshakeRetry.js'

const timeout = () => Object.assign(new Error('deadline'), { code: 'P7_HANDSHAKE_TIMEOUT' })

test('re-observes once only on deadline, including when the second answer is negative', async () => {
  let count = 0
  assert.equal(await retryP7ReadOnlyHandshake(async () => {
    if (++count === 1) throw timeout()
    return false
  }), false)
  assert.equal(count, 2)
})

test('does not retry an explicit negative response or other rejection', async () => {
  let count = 0
  const refusal = new Error('rejected by native')
  assert.equal(await retryP7ReadOnlyHandshake(async () => { count++; return false }), false)
  await assert.rejects(retryP7ReadOnlyHandshake(async () => { count++; throw refusal }), error => error === refusal)
  assert.equal(count, 2)
})

test('treats a second timeout as a failure, not a negative capability', async () => {
  let count = 0
  await assert.rejects(retryP7ReadOnlyHandshake(async () => { count++; throw timeout() }), {
    code: 'P7_HANDSHAKE_TIMEOUT'
  })
  assert.equal(count, 2)
})
