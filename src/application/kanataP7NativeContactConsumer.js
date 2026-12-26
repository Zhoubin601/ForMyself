// @ts-check
// Native owns actual due time and contact admission; this shared foreground
// cursor supplies only a world ID to the already-authenticated worker.
import {createKanataP7NativeWorldConsumer} from './kanataP7NativeWorldConsumer.js'
/** @param {{execute:(moduleId:string,command:any)=>Promise<any>}} options */
export function createKanataP7NativeContactConsumer({execute}){
  return createKanataP7NativeWorldConsumer({execute,code:'P7_NATIVE_CONTACT',
    command:worldId=>({type:'runActualOrganizer',kind:'contact',worldId}),
    verify:(worldId,receipt)=>receipt?.worldId===worldId&&['waiting','not-needed','completed','failed'].includes(receipt.status)
      &&receipt.resultCount===(receipt.status==='completed'?1:0),
  })
}
