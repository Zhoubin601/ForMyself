// Native provider configuration revision is installation-local, not a backup field.
// Preserve a legacy record without a revision until the existing secure key
// migration/readback succeeds. Never silently reset a malformed new revision.
export function readNativeProviderRevision(settings) {
  if(!settings || typeof settings!=='object' || Array.isArray(settings))throw Error('AI_PROVIDER_REVISION_INVALID')
  if(!Object.hasOwn(settings,'revision'))return 0
  const revision=settings.revision
  if(!Number.isSafeInteger(revision)||revision<1)throw Error('AI_PROVIDER_REVISION_INVALID')
  return revision
}

export function nextNativeProviderSettings(revision,url,model) {
  if(!Number.isSafeInteger(revision)||revision<0||revision>=Number.MAX_SAFE_INTEGER
      ||typeof url!=='string'||typeof model!=='string')throw Error('AI_PROVIDER_REVISION_INVALID')
  return {url,model,revision:revision+1}
}
