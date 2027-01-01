// Starts only throw-away loopback KRaft nodes in a fresh directory, never connects to a user cluster.
import {spawn,spawnSync} from 'node:child_process'
import {existsSync, mkdtempSync, mkdirSync, writeFileSync, openSync, closeSync, readFileSync} from 'node:fs'
import {join,resolve} from 'node:path'
import {once} from 'node:events'
import {setTimeout as sleep} from 'node:timers/promises'
import {findJava,root,available} from '../academy/runtime.mjs'

const java=findJava()
if (!java) throw Error('请指定 RERAG_JAVA_HOME 为 JDK 21')
const home=join(root,'.m2/classroom')
const libs=join(resolve(process.env.RERAG_KAFKA_HOME || join(home,'kafka_2.13-3.9.1')),'libs')
if(!existsSync(join(libs,'kafka-clients-3.9.1.jar'))) throw Error('请先按 docs/field78/72.md 准备 Kafka 3.9.1')
const pick=process.argv[2]||'all'
if(!/^(all|0[1-9]|1[0-5])$/.test(pick)) throw Error('参数为 01 到 15 或 all')
const base=Number(process.env.RERAG_LAB_PORT || 29092)
if(!Number.isInteger(base)||base<1024||base>65000)throw Error('请选择 1024–65000 的基准端口')
const ids=[1,2,3]
const address=n=>'127.0.0.1:'+(base+n-1)
for(const i of ids)for(const n of [i,i+10])if(!await available(base+n-1))throw Error('端口被占用 '+address(n))
mkdirSync(home,{recursive:true})
const run=mkdtempSync(join(home,'kraft-'))
console.log('实验目录',run)
const log4j=join(run,'log.properties')
writeFileSync(log4j,'log4j.rootLogger=WARN, std\nlog4j.appender.std=org.apache.log4j.ConsoleAppender\nlog4j.appender.std.layout=org.apache.log4j.PatternLayout\nlog4j.appender.std.layout.ConversionPattern=%p %c %m%n\n')
const opts=['-Xms96m','-Xmx320m','-XX:ActiveProcessorCount=2','-Dfile.encoding=UTF-8','-Dlog4j.configuration=file:'+log4j.replaceAll('\\','/'),'-cp',join(libs,'*')]
function storage(...args){
 const result=spawnSync(java,[...opts,'kafka.tools.StorageTool',...args],{cwd:run,windowsHide:true,encoding:'utf8',timeout:30000})
 if(result.status!==0)throw Error(result.stderr||result.stdout||'KRaft format failed')
 return result.stdout.trim().split(/\s+/).at(-1)
}
const cluster=storage('random-uuid')
const files=ids.map(n=>{
 const file=join(run,n+'.properties')
 const conf={
  'process.roles':'broker,controller','node.id':n,
  'controller.quorum.voters':ids.map(i=>i+'@'+address(i+10)).join(','),
  'listeners':'PLAINTEXT://'+address(n)+',CONTROLLER://'+address(n+10),
  'advertised.listeners':'PLAINTEXT://'+address(n),
  'listener.security.protocol.map':'PLAINTEXT:PLAINTEXT,CONTROLLER:PLAINTEXT',
  'inter.broker.listener.name':'PLAINTEXT','controller.listener.names':'CONTROLLER',
  'log.dirs':join(run,'data-'+n).replaceAll('\\','/'),
  'num.network.threads':2,'num.io.threads':3,'num.partitions':3,'offsets.topic.num.partitions':3,
  'default.replication.factor':3,'offsets.topic.replication.factor':3,
  'min.insync.replicas':2,'auto.create.topics.enable':false,'group.initial.rebalance.delay.ms':100,
  'group.min.session.timeout.ms':1000,'log.retention.hours':1
 }
 writeFileSync(file,Object.entries(conf).map(([k,v])=>k+'='+v).join('\n'))
 storage('format','--cluster-id',cluster,'--config',file)
 return file
})
const nodes=new Map()
let client, timer, killed
function stop(){
 clearInterval(timer)
 for(const child of [client,...nodes.values()])if(child&&child.exitCode===null&&!child.killed)child.kill()
}
process.once('SIGINT',stop)
process.once('SIGTERM',stop)
process.on('exit',stop)
try {
 for(const id of ids){
   const log=openSync(join(run,id+'.log'),'w')
   const node=spawn(java,[...opts,'kafka.Kafka',files[id-1]],{cwd:run,windowsHide:true,stdio:['ignore',log,log]})
   closeSync(log)
   nodes.set(id,node)
 }
 for(let n=0;n<120;n++){
   for(const [id,node] of nodes)if(node.exitCode!==null)throw Error('节点退出 '+id+'，见 '+run)
   if((await Promise.all(ids.map(i=>available(base+i-1)))).every(v=>!v)) break
   await sleep(500)
 }
 client=spawn(java,[...opts,join(root,'scripts/field78/KafkaCourse.java'),ids.map(address).join(','),pick],{cwd:run,windowsHide:true,stdio:['ignore','pipe','pipe']})
 let stdout=''
 client.stdout.on('data',d=>{stdout+=d; process.stdout.write(d)})
 const errors=openSync(join(run,'client.log'),'w')
 client.stderr.pipe((await import('node:fs')).createWriteStream(null,{fd:errors}))
 timer=setInterval(()=>{
   const file=join(run,'leader')
   if(killed || !existsSync(file))return
   const target=Number(readFileSync(file,'utf8'))
   if(nodes.has(target)){killed=target;nodes.get(target).kill('SIGKILL')}
 },100)
 const watchdog=setTimeout(()=>client.kill(),240000)
 const [code]=await once(client,'close')
 clearTimeout(watchdog)
 writeFileSync(join(run,'observed.txt'),stdout)
 const rows=stdout.split(/\r?\n/).filter(s=>s.startsWith('PASS ')).map(s=>({id:s.slice(5,7),result:s.slice(8)}))
 if(code!==0 || rows.length!==(pick==='all'?15:1))throw Error('实验未完成，检查 '+run+'/client.log')
 const receipt={kafka:'3.9.1',mode:'loopback-kraft',brokers:3,killed,rows}
 writeFileSync(join(run,'result.json'),JSON.stringify(receipt,null,2)+'\n')
 console.log('已核验',rows.length,'个实验，详见当前实验目录 result.json')
}finally{
 stop()
 await Promise.all([...nodes.values()].map(node=>node.exitCode===null && node.signalCode===null ? Promise.race([once(node,'exit'),sleep(3000)]) : null))
}
