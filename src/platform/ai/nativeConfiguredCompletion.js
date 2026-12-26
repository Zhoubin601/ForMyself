// @ts-check
import { createDetailedCompletion } from './completion.js'

/** @typedef {import('./completionTypes').NativeCompletionRuntime} NativeRuntime */
/** @typedef {import('./completionTypes').NativeCompletionBinding} Binding */
/** @typedef {import('./completionTypes').NativeConfiguredCompletionOptions} Dependencies */
/** @param {string} code */
const failure=code=>Object.assign(Error(code),{code})
/** @param {unknown} value */
const positive=value=>typeof value==='number'&&Number.isSafeInteger(value)&&value>0
/** @param {unknown} value */
const opaque=value=>typeof value==='string'&&/^[A-Za-z0-9_-]{1,128}$/.test(value)

/**
 * Resolve the exact configured HTTPS endpoint. The existing client remains
 * unchanged; no implicit fallback to its global settings or default model.
 * @param {NativeRuntime} value
 */
function normalize(value){
  if(!value||!opaque(value.sessionId)||!opaque(value.scopeId)||!positive(value.authEpoch)
      ||!positive(value.configurationRevision)||value.credentialStatus!=='saved'
      ||!opaque(value.credentialRef)||Object.hasOwn(value,'apiKey')
      ||typeof value.model!=='string'||!/^[A-Za-z0-9._:/-]{1,100}$/.test(value.model)
      ||typeof value.endpoint!=='string'||value.endpoint.length>2048||!/^https:\/\/[^\s]+$/i.test(value.endpoint))throw failure('P7_PROVIDER_RUNTIME_UNAVAILABLE')
  let url
  try{url=new URL(value.endpoint)}catch{throw failure('P7_PROVIDER_RUNTIME_UNAVAILABLE')}
  if(url.protocol!=='https:'||url.username||url.password||url.search||url.hash)throw failure('P7_PROVIDER_RUNTIME_UNAVAILABLE')
  let path=url.pathname.replace(/\/+$/,'')
  if(!path.endsWith('/chat/completions'))path+=path.endsWith('/v1')?'/chat/completions':'/v1/chat/completions'
  url.pathname=path
  /** @type {Binding} */
  const binding=Object.freeze({sessionId:value.sessionId,scopeId:value.scopeId,authEpoch:value.authEpoch,configurationRevision:value.configurationRevision,credentialRef:value.credentialRef})
  return {binding,endpoint:url.href,model:value.model}
}

/** @param {ReturnType<typeof normalize>} a @param {ReturnType<typeof normalize>} b */
const same=(a,b)=>a.binding.sessionId===b.binding.sessionId&&a.binding.scopeId===b.binding.scopeId
  &&a.binding.authEpoch===b.binding.authEpoch&&a.binding.configurationRevision===b.binding.configurationRevision
  &&a.binding.credentialRef===b.binding.credentialRef&&a.endpoint===b.endpoint&&a.model===b.model

/**
 * Candidate composition boundary for the native session. A trusted runtime
 * authority must increment the epoch/revision even when a setting is restored
 * to its previous value, synchronously retire the lease at lock/revocation,
 * and supply a scope-bound opaque reference to an already read-back credential.
 * Only the injected native transport may resolve the actual key. These dependencies
 * are mandatory; this module cannot acquire production authorization itself.
 * No transport, global settings, key fallback, or provider is selected here.
 * @param {Dependencies} dependencies
 */
export function createNativeConfiguredCompletion({readRuntime,isCurrent,transport}){
  if(typeof readRuntime!=='function'||typeof isCurrent!=='function'||typeof transport!=='function')throw failure('P7_PROVIDER_RUNTIME_UNAVAILABLE')
  /** @param {import('./completionTypes').CompletionOptions} options */
  return async options=>{
    if(typeof options?.beforeTransport!=='function'||typeof options.onAttempt!=='function')throw failure('P7_PROVIDER_RUNTIME_UNAVAILABLE')
    if(options.signal?.aborted)throw failure('ABORTED')
    const read=async()=>{
      try{return normalize(await readRuntime())}catch{throw failure('P7_PROVIDER_RUNTIME_UNAVAILABLE')}
    }
    const pinned=await read()
    const current=()=>{
      if(options.signal?.aborted)throw failure('ABORTED')
      let valid=false
      try{valid=isCurrent(pinned.binding)===true}catch{/* no raw authority error */}
      if(!valid)throw failure('P7_PROVIDER_RUNTIME_REVOKED')
    }
    const recheck=async()=>{
      current()
      const latest=await read()
      current()
      if(!same(pinned,latest))throw failure('P7_PROVIDER_RUNTIME_REVISED')
    }
    current()
    let pending='',dispatch='',sent=''
    const complete=createDetailedCompletion(()=>({endpoint:pinned.endpoint,apiKey:'p7-native-placeholder',model:pinned.model}),async(input,init)=>{
      // Recheck after the native dispatch proof, immediately before actual
      // transport. No redirect, ambient cookie, or referrer may carry secrets.
      await recheck()
      if(input!==pinned.endpoint||init?.signal?.aborted)throw failure('ABORTED')
      if(!pending||dispatch!==pending||sent===pending)throw failure('P7_PROVIDER_DISPATCH_REFUSED')
      current()
      // The shared protocol client requires an internal bearer string.
      // Strip that non-secret placeholder; the native transport itself
      // must resolve and attach the exact credential under this binding.
      const headers=new Headers(init?.headers)
      headers.delete('Authorization')
      sent=pending
      return transport(pinned.binding,pending,input,{...init,headers,redirect:'error',credentials:'omit',referrerPolicy:'no-referrer',cache:'no-store'})
    })
    const result=await complete({...options,onAttempt:async attempt=>{
      // Capture the same ID only after the native ledger accepted the record.
      await options.onAttempt(attempt)
      if(attempt.status==='pending'){
        if(pending)throw failure('P7_PROVIDER_DISPATCH_REFUSED')
        pending=attempt.id;dispatch='';sent=''
      }else{
        if(!pending||pending!==attempt.id)throw failure('P7_PROVIDER_DISPATCH_REFUSED')
        pending='';dispatch='';sent=''
      }
    },beforeTransport:async()=>{
      await recheck()
      if(!pending||dispatch||sent)throw failure('P7_PROVIDER_DISPATCH_REFUSED')
      const proof=await options.beforeTransport?.()
      current()
      if(proof!==pending)throw failure('P7_PROVIDER_DISPATCH_REFUSED')
      dispatch=pending
    }})
    // Completion may have succeeded before a credential or scope was revoked.
    // Keep its real terminal accounting, but do not release the stale reply.
    await recheck()
    return result
  }
}
