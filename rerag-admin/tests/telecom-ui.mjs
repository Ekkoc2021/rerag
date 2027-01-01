// Opt-in browser test against a dedicated local JAR and the LAN lab. No credentials in reports.
import { chromium } from 'playwright-core'
import { readFileSync, openSync } from 'node:fs'
import { spawn } from 'node:child_process'
import { setTimeout as sleep } from 'node:timers/promises'
import assert from 'node:assert/strict'
import { findJava, available, root } from '../../scripts/academy/runtime.mjs'
import { join } from 'node:path'
const base='http://127.0.0.1:18096'
assert(await available(18096))
const jar=join(root,'rerag-app/rerag-boot/target/rerag-boot-0.1.0-SNAPSHOT.jar')
const log=openSync(join(root,'.m2/local/browser-test.log'),'w')
const server=spawn(findJava(),['-Xmx640m','-jar',jar,'--server.address=127.0.0.1','--server.port=18096'],{cwd:root,windowsHide:true,stdio:['ignore',log,log]})
const token=(actor)=>readFileSync(join(root,'.m2/local/lab.users'),'utf8').match(new RegExp('^'+actor+'=([a-f0-9]{64})$','m'))[1]
async function publishCourse(){
 const fixtures=readFileSync(join(root,'evaluation/mainline/documents.jsonl'),'utf8').trim().split('\n').map(line=>JSON.parse(line))
 const headers={'Authorization':'Bearer '+token('curator'),'X-User-Id':'curator','Content-Type':'application/json'}
 async function call(path,doc){
   for(let i=0;i<4;i++){
     const r=await fetch(base+'/api/v1/'+path,{headers,method:doc?'POST':'GET',body:JSON.stringify(doc)})
     if(r.status!==429)return r
     await sleep(1000*(1+Number(r.headers.get('Retry-After')||60)))
   }
   throw new Error('Too many requests')
 }
 let inserted=0
 for(const doc of fixtures){
   assert.match(doc.documentId,/^main46-0[0-6]\d$/)
   const before=await call('documents/'+doc.documentId)
   if(before.ok)continue
   assert.equal(before.status,404)
   const r=await call('knowledge-bases/course/documents',doc)
   assert(r.ok,'Document '+doc.documentId+' received '+r.status)
   assert.equal((await r.json()).chunkCount,4)
   inserted++
 }
 console.log('Course documents',fixtures.length,'new',inserted)
}
let browser
try{
 for(let i=0;i<75;i++){
  assert.equal(server.exitCode,null)
  const reply=await fetch(base+'/actuator/health',{signal:AbortSignal.timeout(3000)}).catch(()=>null)
  if(reply?.ok)break
  await sleep(1000)
 }
 if(process.argv.includes('--publish'))await publishCourse()
 browser=await chromium.launch({executablePath:process.env.CHROME_PATH||'D:/ProgramFile/other/Google/Chrome/Application/chrome.exe',headless:true})
 const page=await browser.newPage({viewport:{width:1440,height:900}})
 page.setDefaultTimeout(22000)
 const problems=[]
 page.on('pageerror',e=>problems.push(e.name))
 page.on('response',r=>{if(r.url().includes('/telecom/'))console.log(r.status(),new URL(r.url()).pathname)})
 await page.route('**/*',r=>new URL(r.request().url()).origin===base?r.continue():r.abort())
 await page.goto(base+'/')
 await page.locator('#profile').click()
 await page.getByRole('button',{name:'使用访问令牌',exact:true}).click()
 await page.locator('form input[type=password]').fill(token('learner'))
 await page.getByRole('button',{name:'登录',exact:true}).last().click()
 await page.locator('#health.online').waitFor()
 if(process.argv.includes('--publish')){
   await page.locator('#telecom').click()
   await page.locator('[data-scene="FIELD"]').click()
   await page.getByRole('button',{name:'去普通问答联查'}).click()
   await page.locator('#send').click()
   await page.locator('.sources').getByText('工单进度 · 本次查询').first().waitFor()
   const answer=await page.locator('.answer').last().innerText()
   assert.match(answer,/已预约/)
   assert.match(answer,/两小时/)
   console.log('PASS main chat policy + current observation')
 }
 await page.locator('#telecom').click()
 for(const scene of ['SHOP','FIELD','NETWORK']){
   await page.locator('[data-scene="'+scene+'"]').click()
   await page.selectOption('.tel-desk select','HARD')
   await page.locator('.tel-desk>.primary').click()
   await page.locator('.tel-results article').first().waitFor()
   assert.equal(await page.locator('.tel-results article').count(),3)
   assert.match(await page.locator('.tel-results').innerText(),/HARD/)
   assert.ok((await page.locator('.tel-proof p').count())>0)
   await page.getByRole('button',{name:/^体验联查/}).click()
   await page.locator('.tel-desk>.primary').click()
   await page.locator('.tel-current').waitFor()
   const current=await page.locator('.tel-current').innerText()
   assert.match(current,{SHOP:/续约已生效/,FIELD:/已预约/,NETWORK:/尚未确认恢复/}[scene])
   assert.match(current,/调度 v/)
   assert.match(await page.locator('.tel-proof').innerText(),/手册规则/)
 }
 await page.setViewportSize({width:390,height:840})
 assert(await page.locator('#drawer').evaluate(el=>el.scrollWidth<=el.clientWidth+1))
 await page.setViewportSize({width:1440,height:900})
 await page.goto(base+'/admin/index.html')
 await page.getByRole('button',{name:'使用访问令牌',exact:true}).click()
 await page.getByPlaceholder('输入账号').fill('curator')
 await page.getByPlaceholder('输入访问令牌').fill(token('curator'))
 await page.getByRole('button',{name:'登录',exact:true}).click()
 await page.getByRole('button',{name:'退出登录'}).waitFor()
 await page.goto(base+'/admin/index.html#telecom')
 await page.getByRole('button',{name:'刷新统计'}).click()
 await page.locator('.counts .tickets span').first().waitFor()
 assert.equal(await page.locator('.counts .tickets span').count(),4)
 await page.getByRole('button',{name:'联查示例 · S100'}).click()
 await page.locator('.tel .query button').click()
 await page.locator('.tel .progress').getByText('RENEWED').waitFor()
 await page.locator('.rank').first().waitFor()
 assert((await page.locator('.rank').count())>=6)
 await page.locator('.proof summary').click()
 await page.locator('.draft input').first().fill('错误金额。')
 await page.getByRole('button',{name:'核验草稿'}).click()
 await page.getByText('UNSUPPORTED_CLAIM',{exact:true}).waitFor()
 await page.locator('.tel .choices').getByRole('button',{name:'宽带装维'}).click()
 await page.getByRole('button',{name:'联查示例 · F100'}).click()
 await page.locator('.tel input[aria-label=合成单号]').fill('F104')
 await page.locator('.tel .query button').click()
 await page.locator('.tel .progress').getByText('MANUAL').waitFor()
 assert.match(await page.locator('.tel .proof').innerText(),/H1-1/)
 await page.setViewportSize({width:390,height:840})
 assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1))
 await page.goto(base+'/admin/index.html#feedback')
 await page.getByRole('button',{name:'评测与灰度'}).click()
 await page.locator('.ranking .readings').waitFor()
 assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1))
 console.log('PASS ranker monitoring / 390px')
 assert.deepEqual(problems,[])
 console.log('PASS learner 3 scenes + dispatch / curator ranking, stats & timeout / 390px')
} finally {
 await browser?.close()
 server.kill()
}
