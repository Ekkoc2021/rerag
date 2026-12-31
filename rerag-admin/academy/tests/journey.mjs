// Local course check. --online opts into the dedicated development DB and three synthetic manuals.
import { chromium } from 'playwright-core'
import { spawn, execFileSync } from 'node:child_process'
import { setTimeout as sleep } from 'node:timers/promises'
import { openSync } from 'node:fs'
import { join } from 'node:path'
import assert from 'node:assert/strict'
import { root, available, findJava } from '../../../scripts/academy/runtime.mjs'
import { configure } from '../../../scripts/local/config.mjs'
const online = process.argv.includes('--online')
const base = 'http://127.0.0.1:18180/learn/'
const children = []
let browser
function launch(command,args,log) {
  const proc = spawn(command,args,{cwd:root,windowsHide:true,stdio:['ignore',log,log]})
  children.push(proc)
  return proc
}
async function wait(service,url) {
  for(let n=0;n<100;n++){
    assert.equal(service.exitCode,null,'Service failed to start')
    const status=await fetch(url,{signal:AbortSignal.timeout(2000)}).catch(()=>null)
    if(status?.ok) return
    await sleep(700)
  }
  assert.fail('No readiness response from '+url)
}
async function check(width) {
  const page=await browser.newPage({viewport:{width,height:910}})
  page.setDefaultTimeout(9000)
  const errors=[]
  page.on('pageerror', e=>errors.push(e.message))
  const button=name=>page.getByRole('button',{name,exact:true})
  const open=async(hash,title)=>{
    await page.goto(base+'#'+hash)
    await page.getByRole('heading',{name:title,exact:true}).first().waitFor()
    const size=await page.locator('body').evaluate(el=>el.scrollWidth)
    assert.ok(size<=width+1,hash+' overflow at '+width+': '+size)
  }
  await open('home','从零开始 · 企业专线实训')
  await open('design','系统设计中心')
  await page.locator('.studio input').first().uncheck()
  await open('line','专线业务实操')
  await button('宽带装维').click()
  await page.locator('.studio input').first().check()
  await button('核对依据').click()
  await page.getByText(/判断正确/).waitFor()
  if(online && width>600){
    for (const label of ['普通','流式']){
      if(label==='流式')await button('普通 · 切换通道').click()
      await button('发送真实请求').click()
      const pane=page.locator('.studio pre')
      await pane.waitFor({timeout:94000})
      const response=await pane.innerText()
      assert.match(response,/现场通过/)
      assert.match(response,/line59-002:.*@1/)
      console.log(label,'F1',response.split('\n').slice(0,2).join(' '))
    }
  }
  await open('walk','源码走读')
  await button('下一断点').click()
  await button('看断点提示').click()
  await page.locator('.studio .hint').waitFor()
  await open('extend','二次开发')
  await page.getByText('登录门户填写申请表',{exact:false}).first().click()
  await page.getByText('可以回答',{exact:true}).waitFor()
  await open('incident','生产故障复盘')
  await button('对齐 clientMs、ms 与等待记录').click()
  await page.getByText('复测记录',{exact:true}).waitFor()
  await button('X48').click()
  assert.equal(await page.locator('.studio textarea').count(),0)
  // Blind rehearsal
  assert.deepEqual(errors,[])
  await page.close()
  console.log('PASS',width,online?'LAN':'offline')
}
try {
  for(const port of online?[18080,18180,18181]:[18180])assert(await available(port),'Busy port '+port)
  if(online){
    configure()
    const log=openSync(join(root,'.m2/local/academy-check.log'),'w')
    const app=launch(findJava(),['-Xmx640m','-jar','rerag-app/rerag-boot/target/rerag-boot-0.1.0-SNAPSHOT.jar'],log)
    await wait(app,'http://127.0.0.1:18080/actuator/health')
    execFileSync(process.execPath,['scripts/academy/publish-line.mjs','--course'],{cwd:root,windowsHide:true,stdio:'inherit'})
  }
  const ui=launch(process.execPath,['scripts/start-ui.mjs','--learn',...(online?['--local','--idea']:['--offline'])],'ignore')
  await wait(ui,base+'status')
  browser=await chromium.launch({executablePath:process.env.CHROME_PATH||'D:/ProgramFile/other/Google/Chrome/Application/chrome.exe',headless:true})
  for(const width of [1366,390])await check(width)
} finally {
  await browser?.close()
  for(const child of children.reverse())if(child.exitCode===null) child.kill()
}
