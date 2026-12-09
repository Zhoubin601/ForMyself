import {chromium} from 'playwright-core'
import {mkdtemp,writeFile,readFile,rm} from 'node:fs/promises'
import {resolve} from 'node:path'
import {tmpdir} from 'node:os'

// Real Chromium on Linux. No mocks, no GC requests, no existing browser/profile attachment.
export async function connectM7Web(count,build){
  if(process.platform!=='linux'||build.syntheticOnly!==true||build.productionPreview!==true||build.m7!==true)throw Error('M7_LINUX_SYNTHETIC_BUILD_REQUIRED')
  const prefix=resolve(tmpdir(),'kanata-m7-web-synthetic-'),profile=await mkdtemp(prefix),marker=resolve(profile,'kanata-qa.json')
  await writeFile(marker,JSON.stringify({syntheticOnly:true,count,build}))
  let context,page,system,pageCdp,epoch=0
  const seen=new Map(),closedEpochs=new Set(),unobservedExits=new Set()
  const metric=async(pid,field)=>{
    const status=await readFile(`/proc/${pid}/status`,'utf8'),match=status.match(new RegExp(`^${field}:\\s+(\\d+)\\s+kB$`,'m'))
    if(!match)throw Error('M7_OS_METRIC_UNAVAILABLE:'+field)
    return Number(match[1])
  }
  const open=async()=>{
    if(!profile.startsWith(prefix)||JSON.parse(await readFile(marker,'utf8')).syntheticOnly!==true)throw Error('UNOWNED_M7_PROFILE')
    context=await chromium.launchPersistentContext(profile,{headless:true,viewport:{width:375,height:812},reducedMotion:'reduce',serviceWorkers:'block'})
    await context.route('**/*',route=>{
      const url=new URL(route.request().url())
      return url.origin==='http://127.0.0.1:4175'?route.continue():route.abort()
    })
    page=context.pages()[0];page.setDefaultTimeout(180000)
    const browser=context.browser();if(!browser)throw Error('MISSING_M7_BROWSER')
    system=await browser.newBrowserCDPSession();pageCdp=await context.newCDPSession(page)
    epoch++
  }
  const memory=async()=>{
    const processes=(await system.send('SystemInfo.getProcessInfo')).processInfo.filter(p=>p.type==='renderer')
    if(!processes.length)throw Error('M7_RENDERER_MEMORY_UNAVAILABLE')
    const current=[]
    for(const p of processes){
      const pid=Number(p.id);if(!Number.isSafeInteger(pid)||pid<=0||!Number.isFinite(p.cpuTime))throw Error('M7_INVALID_RENDERER_METRIC')
      const row={epoch,pid,cpuSeconds:p.cpuTime,rssKiB:await metric(pid,'VmRSS'),hwmKiB:await metric(pid,'VmHWM')}
      if(row.hwmKiB<=0)throw Error('M7_INVALID_RENDERER_HWM')
      const key=`${epoch}:${pid}`,prior=seen.get(key)
      if(prior&&row.cpuSeconds<prior.cpuSeconds)throw Error('M7_RENDERER_ID_REUSED')
      seen.set(key,row);current.push(row)
    }
    const currentPids=new Set(current.map(p=>p.pid))
    const vanished=[...seen.values()].filter(p=>p.epoch===epoch&&!currentPids.has(p.pid))
    // Never claim a valid lifetime peak for an unobserved exit in this epoch.
    for(const p of vanished)unobservedExits.add(`${p.epoch}:${p.pid}`)
    const observed=[...seen.values()]
    return{rendererProcesses:current,observedRendererProcesses:observed,closedEpochs:[...closedEpochs],unobservedRendererExits:[...unobservedExits],
      peakResidentMiB:Math.max(...observed.map(p=>p.hwmKiB))/1024,
      currentRssSumKiB:current.reduce((a,p)=>a+p.rssKiB,0),sumObservedHwmKiB:observed.reduce((a,p)=>a+p.hwmKiB,0),
      heapPoint:await pageCdp.send('Runtime.getHeapUsage'),originStorageEstimate:await page.evaluate(async()=>navigator.storage?.estimate?await navigator.storage.estimate():null),measurement:'CDP renderer PID + Linux VmHWM; stage endpoints, not continuous process discovery'}
  }
  const close=async()=>{try{if(context)await context.close()}finally{if(profile.startsWith(prefix))await rm(profile,{recursive:true,force:true})}}
  try{await open()}catch(error){await close();throw error}
  return{get page(){return page},profile,memory,
    async cold(){await memory();await context.close();closedEpochs.add(epoch);await open();return page},
    async startAllocationProfile(){throw Error('M7_DIAGNOSTIC_MODE_NOT_SUPPORTED')},
    async stopAllocationProfile(){throw Error('M7_DIAGNOSTIC_MODE_NOT_SUPPORTED')},close}
}
