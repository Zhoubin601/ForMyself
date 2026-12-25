// @ts-check
// Detached card import computation. This module is not registered as a native
// bridge and cannot grant access. The native owner must supply the selected
// bytes, fixed digest and an already-admitted, transaction-pinned operation.
import { parseCharacterCardBytes } from '../features/chat/cards/characterCardImport.js'
import { createKanataCharacterRepository } from '../features/chat/storage/sqlite/kanataCharacterRepository.js'
import { sha256Text } from '../shared/crypto/sha256Text.js'

/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {Parameters<ReturnType<typeof createKanataCharacterRepository>['importCard']>[1]} ImportOptions */
/** @param {unknown} condition */
function requireImport(condition) {
  if (!condition) throw Object.assign(new Error('P7_CARD_IMPORT_REFUSED'),{code:'P7_CARD_IMPORT_REFUSED'})
}

/** The caller's digest is SHA-256 of the exact canonical base64 of native bytes,
 * not a card name, parsed preview or uncontrolled renderer-supplied identity.
 * @param {{bytes:Uint8Array,fileName:string,mimeType?:string,sourceDigest:string,
 * operation:Operation,options:ImportOptions,assertOwner:()=>void,nativeStatementGuards?:boolean}} input
 */
export async function importKanataP7NativeCard({bytes,fileName,mimeType,sourceDigest,operation,options,assertOwner,nativeStatementGuards=false}){
  assertOwner()
  requireImport(typeof sourceDigest==='string'&&/^[0-9a-f]{64}$/.test(sourceDigest))
  const parsed=parseCharacterCardBytes(bytes,{fileName,mimeType})
  requireImport(sha256Text(parsed.asset.sourceBase64)===sourceDigest)
  assertOwner()
  // Keep parsing outside the write transaction, but dedup, import and
  // independent origin-row readback inside the SAME guarded transaction.
  // Existing edited versions remain current; don't replace them with v1.
  return operation.transaction(async tx=>{
    assertOwner()
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} */
    // Only the signed detached asset may opt into this transport contract:
    // its native transaction worker verifies the full pin before and after
    // EVERY query/write, including each chunk of a large bound value.
    // Avoid two redundant synchronous bridge round trips per statement.
    // The generic/host caller retains explicit per-statement checks.
    const guarded=nativeStatementGuards?tx:{
      async query(sql,parameters){assertOwner();const rows=await tx.query(sql,parameters);assertOwner();return rows},
      async execute(sql,parameters){assertOwner();const result=await tx.execute(sql,parameters);assertOwner();return result},
    }
    const repo=createKanataCharacterRepository({
      transaction:async action=>{assertOwner();const result=await action(guarded);assertOwner();return result},
      health:()=>{throw Error('P7_CARD_IMPORT_HEALTH_NOT_AVAILABLE')},
    })
    const {card,version}=await repo.importCard(parsed,options)
    requireImport(card.id===version.cardId&&card.currentVersionId===version.id)
    requireImport(version.imported?.sourceBase64===parsed.asset.sourceBase64)
    // importCard already returned a DB readback of the current row, not
    // the input DTO. On an unedited v1 this is also the original; don't
    // re-transfer its entire 8 MiB image and metadata a second time.
    // For edited cards preserve independent original lookup.
    const original=version.revision===1?version:(await repo.versions(card.id,0,1)).versions[0]
    requireImport(original&&original.cardId===card.id&&original.revision===1
      &&original.imported?.sourceBase64===parsed.asset.sourceBase64
      &&original.imported?.format===parsed.asset.format
      &&JSON.stringify(original.rawData)===JSON.stringify(parsed.rawData)
      &&JSON.stringify(original.definition)===JSON.stringify(parsed.definition))
    assertOwner()
    // Do not return raw definitions, asset bytes, prompts or extension content.
    // Native must independently verify this receipt before acknowledging commit.
    return Object.freeze({cardId:card.id,versionId:version.id,originalVersionId:original.id,
      revision:version.revision,archived:card.archived,sourceDigest})
  })
}
