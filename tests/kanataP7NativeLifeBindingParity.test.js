import test from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {lifeBindingProjectionSql,LIFE_BINDING_MODULES} from '../src/features/chat/storage/sqlite/kanataLifeBindingProjection.js'
import {bindingQueries,bindingWrites} from '../src/features/chat/storage/sqlite/kanataRoleBindingRepository.js'
test('native and JS life projection are byte-identical, fixed and cataloged read only',()=>{
  const java=readFileSync(new URL('../android/app/src/main/java/com/yubin/formyself/KanataP7NativeLifeBindingQuery.java',import.meta.url),'utf8')
  const literal=/static final String SQL = ("(?:[^"\\]|\\.)*");/.exec(java)
  assert(literal)
  assert.equal(JSON.parse(literal[1]),lifeBindingProjectionSql)
  assert.equal(bindingQueries.filter(sql=>sql===lifeBindingProjectionSql).length,1)
  assert(!bindingWrites.includes(lifeBindingProjectionSql))
  assert.equal((lifeBindingProjectionSql.match(/\?/g)||[]).length,2)
  assert.match(lifeBindingProjectionSql,/LIMIT 2$/)
  assert.deepEqual(LIFE_BINDING_MODULES,['home','mood','weight','savings','schedule','todo','reports'])
})
