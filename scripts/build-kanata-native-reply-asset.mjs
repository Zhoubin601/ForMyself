import { build } from 'esbuild'
import { mkdir, writeFile } from 'node:fs/promises'
import { join } from 'node:path'
import { CARD_IMPORT_STATEMENT_IDS } from './kanata-native-card-statements.mjs'
import { REVISION_STATEMENTS } from './kanata-native-revision-statements.mjs'
import { SUMMARY_STATEMENTS } from './kanata-native-summary-statements.mjs'
import { AUTONOMY_STATEMENTS } from './kanata-native-autonomy-statements.mjs'
import { CONTACT_STATEMENTS } from './kanata-native-contact-statements.mjs'
import { WORLD_ISOLATION_STATEMENTS } from './kanata-native-world-isolation-statements.mjs'
import { ACTIVITY_STATEMENTS } from './kanata-native-activity-statements.mjs'
import { LIFE_GRANT_STATEMENTS } from './kanata-native-life-grant-statements.mjs'

const output = process.argv[2]
if (!output) throw new Error('Native reply asset output directory required')
const bundle = await build({
  entryPoints: ['src/application/kanataSqliteNativeReplyAsset.js'],
  bundle: true, platform: 'browser', format: 'iife', write: false, target: 'chrome100',
})
if (bundle.outputFiles.length !== 1) throw new Error('Expected one detached native reply asset')
await mkdir(output, { recursive: true })
await writeFile(join(output, 'kanata-sqlite-native-reply.js'), bundle.outputFiles[0].contents)

// Separate signed card import asset. It cannot use the reply host bridge.
const card = await build({
  entryPoints: ['src/application/kanataP7NativeCardImportAsset.js'],
  bundle: true, platform: 'browser', format: 'iife', write: false, target: 'chrome100',
})
if (card.outputFiles.length !== 1) throw new Error('Expected one detached native card import asset')
await writeFile(join(output, 'kanata-sqlite-native-card.js'), card.outputFiles[0].contents)
await writeFile(join(output, 'kanata-sqlite-native-card-statements.json'), JSON.stringify(CARD_IMPORT_STATEMENT_IDS))

// Separate audited revision bundle: native registration and authorization are
// deliberately outside this build step.
const revision = await build({
  entryPoints: ['src/application/kanataP7NativeMessageRevisionAsset.js'],
  bundle: true, platform: 'browser', format: 'iife', write: false, target: 'chrome100',
})
if (revision.outputFiles.length !== 1) throw new Error('Expected one detached native revision asset')
await writeFile(join(output, 'kanata-sqlite-native-revision.js'), revision.outputFiles[0].contents)
await writeFile(join(output, 'kanata-sqlite-native-revision-statements.json'), JSON.stringify(REVISION_STATEMENTS))

// A separate signed one-source summary fixture, with no product planner or provider.
const summary = await build({
  entryPoints: ['src/application/kanataP7NativeSummaryAsset.js'],
  bundle: true, platform: 'browser', format: 'iife', write: false, target: 'chrome100',
})
if (summary.outputFiles.length !== 1) throw new Error('Expected one detached native summary asset')
await writeFile(join(output, 'kanata-sqlite-native-summary.js'), summary.outputFiles[0].contents)
await writeFile(join(output, 'kanata-sqlite-native-summary-statements.json'), JSON.stringify(SUMMARY_STATEMENTS))

// Separate signed rule-window asset: no provider or production scheduler.
const autonomy = await build({
  entryPoints: ['src/application/kanataP7NativeAutonomyAsset.js'],
  bundle: true, platform: 'browser', format: 'iife', write: false, target: 'chrome100',
})
if (autonomy.outputFiles.length !== 1) throw new Error('Expected one detached native autonomy asset')
await writeFile(join(output, 'kanata-sqlite-native-autonomy.js'), autonomy.outputFiles[0].contents)
await writeFile(join(output, 'kanata-sqlite-native-autonomy-statements.json'), JSON.stringify(AUTONOMY_STATEMENTS))

// Separate signed life-grant permission proof, without product life readers.
const lifeGrant = await build({
  entryPoints: ['src/application/kanataP7NativeLifeGrantAsset.js'],
  bundle: true, platform: 'browser', format: 'iife', write: false, target: 'chrome100',
})
if (lifeGrant.outputFiles.length !== 1) throw new Error('Expected one detached native life grant asset')
await writeFile(join(output, 'kanata-sqlite-native-life-grant.js'), lifeGrant.outputFiles[0].contents)
await writeFile(join(output, 'kanata-sqlite-native-life-grant-statements.json'), JSON.stringify(LIFE_GRANT_STATEMENTS))

// Dedicated signed activity projection proof. No product renderer registration.
const activity = await build({
  entryPoints: ['src/application/kanataP7NativeActivityAsset.js'],
  bundle: true, platform: 'browser', format: 'iife', write: false, target: 'chrome100',
})
if (activity.outputFiles.length !== 1) throw new Error('Expected one detached native activity asset')
await writeFile(join(output, 'kanata-sqlite-native-activity.js'), activity.outputFiles[0].contents)
await writeFile(join(output, 'kanata-sqlite-native-activity-statements.json'), JSON.stringify(ACTIVITY_STATEMENTS))


// Fixed disposable same-card/independent-world proof, no generic writer.
const isolation=await build({
  entryPoints:['src/application/kanataP7NativeWorldIsolationAsset.js'],
  bundle:true,platform:'browser',format:'iife',write:false,target:'chrome100',
})
if(isolation.outputFiles.length!==1)throw new Error('Expected one world isolation asset')
await writeFile(join(output,'kanata-sqlite-native-world-isolation.js'),isolation.outputFiles[0].contents)
await writeFile(join(output,'kanata-sqlite-native-world-isolation-statements.json'),JSON.stringify(WORLD_ISOLATION_STATEMENTS))


// Fixed signed contact lifecycle proof: no provider or platform call in any
// detached transaction. The native caller must commit first, then dispatch.
const contact=await build({
  entryPoints:['src/application/kanataP7NativeContactAsset.js'],
  bundle:true,platform:'browser',format:'iife',write:false,target:'chrome100',
})
if(contact.outputFiles.length!==1)throw new Error('Expected one contact asset')
await writeFile(join(output,'kanata-sqlite-native-contact.js'),contact.outputFiles[0].contents)
await writeFile(join(output,'kanata-sqlite-native-contact-statements.json'),JSON.stringify(CONTACT_STATEMENTS))

// Signed recurring life projection. The detached bridge has only the
// selected, bounded pinned source and lease, never SQL or provider access.
const recurringLife=await build({
  entryPoints:['src/application/kanataP7NativeRecurringLifeAsset.js'],
  bundle:true,platform:'browser',format:'iife',write:false,target:'chrome100',
})
if(recurringLife.outputFiles.length!==1)throw new Error('Expected one recurring life projection asset')
await writeFile(join(output,'kanata-sqlite-native-recurring-life.js'),recurringLife.outputFiles[0].contents)

// Signed native role controls reuse the real scoped binding and grant
// repositories; the private native transaction enforces this exact manifest.
const {ROLE_CONTROL_STATEMENTS}=await import('./kanata-native-role-control-statements.mjs')
const roleControls=await build({
  entryPoints:['src/application/kanataP7NativeRoleControlsAsset.js'],
  bundle:true,platform:'browser',format:'iife',write:false,target:'chrome100',
})
if(roleControls.outputFiles.length!==1)throw new Error('Expected one native role-control asset')
await writeFile(join(output,'kanata-sqlite-native-role-controls.js'),roleControls.outputFiles[0].contents)
await writeFile(join(output,'kanata-sqlite-native-role-control-statements.json'),JSON.stringify(ROLE_CONTROL_STATEMENTS))

// Explicit one-window deterministic rules only, native clock and signed worker.
const {MANUAL_WINDOW_STATEMENTS}=await import('./kanata-native-manual-window-statements.mjs')
const manualWindow=await build({
  entryPoints:['src/application/kanataP7NativeManualWindowAsset.js'],
  bundle:true,platform:'browser',format:'iife',write:false,target:'chrome100',
})
if(manualWindow.outputFiles.length!==1)throw new Error('Expected one native manual-window asset')
await writeFile(join(output,'kanata-sqlite-native-manual-window.js'),manualWindow.outputFiles[0].contents)
await writeFile(join(output,'kanata-sqlite-native-manual-window-statements.json'),JSON.stringify(MANUAL_WINDOW_STATEMENTS))

// Detached event correction/revocation candidate; no native dispatch yet.
const {EVENT_MANAGEMENT_STATEMENTS,EVENT_MANAGEMENT_PREVIEW_STATEMENTS}=await import('./kanata-native-event-management-statements.mjs')
const eventManagement=await build({
  entryPoints:['src/application/kanataP7NativeEventManagementAsset.js'],
  bundle:true,platform:'browser',format:'iife',write:false,target:'chrome100',
})
if(eventManagement.outputFiles.length!==1)throw new Error('Expected one native event-management asset')
await writeFile(join(output,'kanata-sqlite-native-event-management.js'),eventManagement.outputFiles[0].contents)
await writeFile(join(output,'kanata-sqlite-native-event-management-statements.json'),JSON.stringify(EVENT_MANAGEMENT_STATEMENTS))
await writeFile(join(output,'kanata-sqlite-native-event-management-preview-statements.json'),JSON.stringify(EVENT_MANAGEMENT_PREVIEW_STATEMENTS))

// Detached candidate event confirmation (signed worker registration separately).
const {CANDIDATE_EVENT_PREVIEW_STATEMENTS,CANDIDATE_EVENT_CONFIRM_STATEMENTS,CANDIDATE_EVENT_OUTCOME_STATEMENTS}=await import('./kanata-native-candidate-event-statements.mjs')
const candidateEvent=await build({
  entryPoints:['src/application/kanataP7NativeCandidateEventAsset.js'],
  bundle:true,platform:'browser',format:'iife',write:false,target:'chrome100',
})
if(candidateEvent.outputFiles.length!==1)throw new Error('Expected one native candidate event asset')
await writeFile(join(output,'kanata-sqlite-native-candidate-event.js'),candidateEvent.outputFiles[0].contents)
await writeFile(join(output,'kanata-sqlite-native-candidate-event-statements.json'),JSON.stringify({preview:CANDIDATE_EVENT_PREVIEW_STATEMENTS,confirm:CANDIDATE_EVENT_CONFIRM_STATEMENTS,outcome:CANDIDATE_EVENT_OUTCOME_STATEMENTS}))

// Separate signed social scene stage candidate, with no provider transport.
const {SOCIAL_SCENE_STATEMENTS}=await import('./kanata-native-social-scene-statements.mjs')
const socialScene=await build({
  entryPoints:['src/application/kanataP7NativeSocialSceneAsset.js'],
  bundle:true,platform:'browser',format:'iife',write:false,target:'chrome100',
})
if(socialScene.outputFiles.length!==1)throw new Error('Expected one native social-scene asset')
await writeFile(join(output,'kanata-sqlite-native-social-scene.js'),socialScene.outputFiles[0].contents)
await writeFile(join(output,'kanata-sqlite-native-social-scene-statements.json'),JSON.stringify(SOCIAL_SCENE_STATEMENTS))

// Native-owned actual summary planning stages (no provider or renderer).
const {SUMMARY_ACTUAL_STATEMENTS}=await import('./kanata-native-summary-actual-statements.mjs')
const summaryActual=await build({
  entryPoints:['src/application/kanataP7NativeSummaryStageAsset.js'],
  bundle:true,platform:'browser',format:'iife',write:false,target:'chrome100',
})
if(summaryActual.outputFiles.length!==1)throw new Error('Expected one native actual-summary stage asset')
await writeFile(join(output,'kanata-sqlite-native-summary-actual.js'),summaryActual.outputFiles[0].contents)
await writeFile(join(output,'kanata-sqlite-native-summary-actual-statements.json'),JSON.stringify(SUMMARY_ACTUAL_STATEMENTS))

// Native-owned actual L3 memory planning stages, separate from summary.
const {MEMORY_ACTUAL_STATEMENTS}=await import('./kanata-native-memory-actual-statements.mjs')
const memoryActual=await build({
  entryPoints:['src/application/kanataP7NativeMemoryStageAsset.js'],
  bundle:true,platform:'browser',format:'iife',write:false,target:'chrome100',
})
if(memoryActual.outputFiles.length!==1)throw new Error('Expected one native actual-memory stage asset')
await writeFile(join(output,'kanata-sqlite-native-memory-actual.js'),memoryActual.outputFiles[0].contents)
await writeFile(join(output,'kanata-sqlite-native-memory-actual-statements.json'),JSON.stringify(MEMORY_ACTUAL_STATEMENTS))

// Actual native-owned proactive contact, independent notification stages.
const {CONTACT_ACTUAL_STATEMENTS}=await import('./kanata-native-contact-actual-statements.mjs')
const contactActual=await build({
  entryPoints:['src/application/kanataP7NativeActualContactAsset.js'],
  bundle:true,platform:'browser',format:'iife',write:false,target:'chrome100',
})
if(contactActual.outputFiles.length!==1)throw new Error('Expected one native actual-contact stage asset')
await writeFile(join(output,'kanata-sqlite-native-contact-actual.js'),contactActual.outputFiles[0].contents)
await writeFile(join(output,'kanata-sqlite-native-contact-actual-statements.json'),JSON.stringify(CONTACT_ACTUAL_STATEMENTS))

// Actual signed protected L3 candidate review: bounded pages and exact native plan.
const {MEMORY_REVIEW_STATEMENTS}=await import('./kanata-native-memory-review-statements.mjs')
const memoryReview=await build({
  entryPoints:['src/application/kanataP7NativeMemoryReviewAsset.js'],
  bundle:true,platform:'browser',format:'iife',write:false,target:'chrome100',
})
if(memoryReview.outputFiles.length!==1)throw new Error('Expected one native memory-review stage asset')
await writeFile(join(output,'kanata-sqlite-native-memory-review.js'),memoryReview.outputFiles[0].contents)
await writeFile(join(output,'kanata-sqlite-native-memory-review-statements.json'),JSON.stringify(MEMORY_REVIEW_STATEMENTS))
