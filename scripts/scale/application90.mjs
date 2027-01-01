// Smoke test for the packaged Java app. Never load a developer's working config or contact a provider.
import {spawn} from 'node:child_process'
import {join} from 'node:path'
import {once} from 'node:events'
import {setTimeout as sleep} from 'node:timers/promises'
import {createWriteStream, mkdirSync} from 'node:fs'
import assert from 'node:assert/strict'
import {root,findJava} from '../academy/runtime.mjs'

const java=findJava()
if(!java) throw new Error('JDK 21 required')
const dir=join(root,'.m2','application90')
mkdirSync(dir,{recursive:true})
const jar=join(root,'rerag-app/rerag-boot/target/rerag-boot-0.1.0-SNAPSHOT.jar')
const log=createWriteStream(join(dir,'boot.log'))
const child=spawn(java,[
  '-Xmx384m','-XX:ActiveProcessorCount=4','-Djava.io.tmpdir='+dir,'-jar',jar,
  '--spring.config.location=classpath:/application.yml','--spring.profiles.active=smoke',
  '--server.address=127.0.0.1','--server.port=0','--rerag.retrieval.mode=memory',
  '--RERAG_LLM_BASE_URL=http://127.0.0.1:1','--RERAG_LLM_API_KEY=synthetic-test-key',
  '--RERAG_LLM_CHAT_MODEL=synthetic-chat','--RERAG_LLM_EMBEDDING_MODEL=synthetic-embedding',
  '--management.health.redis.enabled=false'
],{cwd:dir,windowsHide:true,stdio:['ignore','pipe','pipe']})
const stopped=once(child,'exit')
let port
let tail=''
child.stdout.on('data',data=>{
  log.write(data)
  tail=(tail+data.toString()).slice(-8192)
  port ??= tail.match(/Tomcat started on port (\d+)/)?.[1]
})
child.stderr.pipe(log,{end:false})
try {
  for(let i=0;i<180 && !port;i++){
    assert.equal(child.exitCode,null,'Startup failed; see .m2/application90/boot.log')
    await sleep(500)
  }
  assert(port,'Server did not start in time')
  for(const [path,expect] of [['/actuator/health','UP'],['/index.html','知识问答'],
    ['/admin/index.html','<div id="app"'],['/live.js','资源池调度']]){
    const res=await fetch('http://127.0.0.1:'+port+path,{signal:AbortSignal.timeout(12000)})
    assert.equal(res.status,200,path)
    assert((await res.text()).includes(expect),path)
    console.log(path,'OK')
  }
}finally{
  if(child.exitCode===null)child.kill()
  await stopped
  log.end()
}
