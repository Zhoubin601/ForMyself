// @ts-check
// Native rule-window/admission owns trusted time and social budget. The
// signed foreground cursor never supplies a revision, time or actor.
import {createKanataP7NativeWorldConsumer} from './kanataP7NativeWorldConsumer.js'
/** @param {{execute:(moduleId:string,command:any)=>Promise<any>}} options */
export function createKanataP7NativeSocialConsumer({execute}){
  return createKanataP7NativeWorldConsumer({execute,code:'P7_NATIVE_SOCIAL',
    command:worldId=>({type:'runActualSocialWorld',worldId}),
    verify:(worldId,receipt)=>receipt?.worldId===worldId&&['not-needed','completed'].includes(receipt.status)
      &&Number.isSafeInteger(receipt.windows)&&receipt.windows>=0&&receipt.windows<=1
      &&Number.isSafeInteger(receipt.ruleEvents)&&receipt.ruleEvents>=0&&receipt.ruleEvents<=16
      &&Number.isSafeInteger(receipt.socialScenes)&&receipt.socialScenes>=0&&receipt.socialScenes<=1
      &&(receipt.windows!==0||receipt.ruleEvents===0&&receipt.socialScenes===0)&&(receipt.status==='completed')===(receipt.windows>0),
  })
}
