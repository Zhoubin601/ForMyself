// Test-APK-only bundle. No renderer production hook or new native permission.
// Exercise the actual product adapter and real Capacitor LocalNotifications,
// not an emulated permission or scheduler. Only this disposable synthetic ID.
import {Capacitor} from '@capacitor/core'
import {LocalNotifications} from '@capacitor/local-notifications'
import {deliverKanataNotification} from '../../../../src/platform/kanataNotifications.js'

const supplied=window.__p7NotificationFixtureTarget
const target=supplied??{notificationId:910999997,taskId:'p7-synthetic-platform-only'}
const id=target.notificationId
const mode=window.__p7NotificationFixtureMode
const slot='__p7NotificationFixtureResult'
window[slot]=null
async function run(){
  if(Capacitor.getPlatform()!=='android'||!Capacitor.isPluginAvailable('LocalNotifications')
      ||!['denied','granted','cleanup'].includes(mode))throw Error('P7_NOTIFICATION_FIXTURE_REFUSED')
  // Only the instrumentation can inject a committed synthetic contact proof.
  // Never accept real task IDs or other notification namespaces.
  if(supplied&&(Object.keys(supplied).sort().join(',')!=='notificationId,taskId'
    ||!Number.isSafeInteger(id)||id<910000000||id>=911000000
    ||typeof supplied.taskId!=='string'||!/^contact-[0-9a-f-]{36}-[1-9][0-9]{0,5}$/.test(supplied.taskId)))
    throw Error('P7_NOTIFICATION_FIXTURE_TARGET_REFUSED')
  const pending=async()=>Boolean((await LocalNotifications.getPending()).notifications.some(n=>n.id===id))
  if(mode==='cleanup'){
    await LocalNotifications.cancel({notifications:[{id}]})
    return {status:'cleanup',pending:await pending()}
  }
  if(await pending())throw Error('P7_NOTIFICATION_FIXTURE_ID_COLLISION')
  let checks=0,prompts=0,channels=0,schedules=0
  const plugin={
    async checkPermissions(){checks++;return LocalNotifications.checkPermissions()},
    async requestPermissions(){prompts++;return LocalNotifications.requestPermissions()},
    async createChannel(value){channels++;return LocalNotifications.createChannel(value)},
    async schedule(value){schedules++;return LocalNotifications.schedule(value)},
  }
  const result=await deliverKanataNotification(target,{plugin,platform:'android'})
  return {status:result.status,checks,prompts,channels,schedules,pending:await pending()}
}
void run().then(result=>window[slot]=result,()=>window[slot]={status:'failed'})
