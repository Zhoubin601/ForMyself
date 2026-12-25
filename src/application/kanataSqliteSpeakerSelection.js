// @ts-check
// Exact M6 roster-selection policy, shared with the pinned native group planner.
import { createKanataSpeakerSelection } from '../features/chat/domain/kanataConversation.js'
import { expandKanataCharacterText } from '../features/chat/lorebook/kanataLorebook.js'
/** @typedef {import('../features/chat/domain/kanataTypes').Conversation} Conversation */
/** @typedef {import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageScope} Scope */
/** @typedef {import('../features/chat/storage/sqlite/kanataDomainTypes').KanataSqliteDomains} Domains */

/** @param {Domains['chatView']} view @param {Scope} scope @param {Conversation['type']} type
 * @param {string} displayName @param {string} text @param {number} maxSpeakers @param {string} [previous] @param {()=>void} [assertOwner] */
export async function selectKanataSqliteSpeakers(view, scope, type, displayName, text, maxSpeakers, previous, assertOwner = () => {}) {
  const selection = createKanataSpeakerSelection(text, maxSpeakers, previous)
  let cursor = -1
  for (;;) {
    assertOwner()
    const page = await view.profiles(scope, cursor)
    assertOwner()
    if (type === 'private') {
      const [only] = page.entries
      if (!only || page.entries.length!==1 || page.cursor!==null) throw Object.assign(new Error('CONVERSATION_UNAVAILABLE'), {code:'CONVERSATION_UNAVAILABLE'})
      return [only.id]
    }
    for (const profile of page.entries) {
      /** @param {string} value */
      const expand = value => expandKanataCharacterText(value, displayName, profile.name)
      selection.offer(profile.id, { name: expand(profile.name), aliases: profile.aliases.map(expand), interests: profile.interests.map(expand) })
    }
    if (page.cursor === null) return selection.finish()
    cursor = page.cursor
  }
}

