// The UI itself is part of the storage authority boundary. An unverified route
// may mount only the independent blocked page, never the existing controller
// or Auth stores (even their read-only preference loaders).
export async function mountVerifiedStorageUi({probe,loadAdmitted,loadBlocked}){
  let route='blocked'
  try{route=await probe()}catch{/* Fail closed; no admitted imports. */}
  if(route!=='legacy'&&route!=='p7-ready'&&route!=='p7-fresh'){
    await loadBlocked()
    return 'blocked'
  }
  try{
    await loadAdmitted(route)
    return route
  }catch{
    await loadBlocked()
    return 'blocked'
  }
}
