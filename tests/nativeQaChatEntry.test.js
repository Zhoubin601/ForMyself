import { test } from 'node:test'
import assert from 'node:assert/strict'
import { JSDOM } from 'jsdom'
import { observeNativeChatEntry } from '../docs/qa/architecture-20261026/native/chatEntryObservation.mjs'

function observe(html) {
  const {window} = new JSDOM(html)
  try {
    // jsdom has no layout; model only visible elements for the DOM contract.
    window.HTMLElement.prototype.getClientRects = function() {
      return this.closest('[hidden]') ? [] : [{width:100,height:40}]
    }
    return observeNativeChatEntry(window.document)
  } finally { window.close() }
}

test('native verifier waits through route-check skeleton and disabled setup', () => {
  assert.equal(observe('<section class="kanata-manager" data-test="kanata-entry-checking"></section>'), false)
  assert.equal(observe('<section class="kanata-setup"><div data-test="setup"><button disabled>开始准备彼方</button></div></section>'), false)
  assert.equal(observe('<section class="kanata-setup"><div data-test="setup"><button>正在安全准备…</button></div></section>'), false)
  assert.equal(observe('<section class="kanata-setup"><div data-test="setup"><button>开始准备彼方</button></div></section>'), 'setup')
})

test('native verifier requires real view, rejects fail-closed route without automatic retry', () => {
  assert.equal(observe('<div class="kanata-manager"><nav class="kanata-sections"></nav></div>'), 'world')
  assert.equal(observe('<div class="kanata-chat"></div>'), 'world')
  assert.equal(observe('<div class="chat-composer"><textarea></textarea></div>'), 'legacy')
  assert.equal(observe('<div class="kanata-manager"><nav class="kanata-sections" hidden></nav></div>'), false)
  assert.equal(observe('<section data-test="kanata-entry-unverified"></section>'), 'blocked')
  assert.equal(observe('<section data-test="kanata-p7-unavailable"></section>'), 'blocked')
  assert.equal(observe('<section class="kanata-setup"><div data-test="setup"><button>验证并重试准备</button></div></section>'), 'blocked')
})
