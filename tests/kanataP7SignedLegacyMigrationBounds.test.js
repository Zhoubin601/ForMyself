import test from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'

const root='android/app/src/main/java/com/yubin/formyself/'
test('signed migration staging and authenticated active reopen retain the same explicit source bounds',()=>{
  const snapshot=readFileSync(root+'KanataP7LegacyMigrationSnapshot.java','utf8')
  const host=readFileSync(root+'KanataP7OrdinaryLegacyMigrationHost.java','utf8')
  const durable=readFileSync(root+'KanataDurableTxControl.java','utf8')
  const max=Number(snapshot.match(/SIGNED_MAX_MESSAGES=(\d+)/)?.[1])
  assert.equal(max,200)
  assert.ok(max>=105)
  assert.match(host,/KanataP7LegacyMigrationSnapshot\.SIGNED_MAX_ENCRYPTED_BYTES/)
  assert.match(host,/KanataP7LegacyMigrationSnapshot\.SIGNED_MAX_ARCHIVES,KanataP7LegacyMigrationSnapshot\.SIGNED_MAX_MESSAGES/)
  const start=durable.indexOf('static MigratedConversationSession openMigratedConversationSession(')
  const end=durable.indexOf('private static boolean sameOrdinaryFileIdentity',start)
  assert.ok(start>0&&end>start)
  const reopened=durable.slice(start,end)
  assert.match(reopened,/KanataP7LegacyMigrationSnapshot\.SIGNED_MAX_ENCRYPTED_BYTES/)
  assert.match(reopened,/KanataP7LegacyMigrationSnapshot\.SIGNED_MAX_ARCHIVES,KanataP7LegacyMigrationSnapshot\.SIGNED_MAX_MESSAGES/)
  assert.doesNotMatch(reopened,/Snapshot\.open\(source,\s*password,\s*10,\s*100\)/)
})
