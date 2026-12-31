// One local gateway, two API processes and one isolated ingestion/quality worker.
import { spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { available, findJava, root } from '../academy/runtime.mjs';
import { gateway } from './gateway.mjs';

const java = findJava();
const jar = join(root, 'rerag-app/rerag-boot/target/rerag-boot-0.1.0-SNAPSHOT.jar');
if (!java || !existsSync(jar) || !existsSync(join(root,'.m2/local/application-lab.yaml')))
  throw Error('请先准备本地开发配置，并用 JDK 21 构建项目。');
for (const port of [18080,18681,18682,18683]) {
  if (!await available(port)) throw Error('端口占用 ' + port);
}
const server = gateway(18080, [18681,18682]);
const processes = new Set();
let stopping = false;
function close() {
  if (stopping) return;
  stopping = true;
  server.close();
  server.closeAllConnections();
  for (const child of processes) child.kill();
}
process.once('SIGINT', close);
process.once('SIGTERM', close);
server.on('error', close);

function start(port, role) {
  const flags = ['--server.address=127.0.0.1', '--server.port='+port, '--rerag.live.node=local-'+port,
    '--rerag.role='+role,'--rerag.quality.workers='+(role==='worker'),
    '--rerag.admission.redis=true','--rerag.model-budget.enabled=true',
    '--spring.datasource.hikari.maximum-pool-size=7','--spring.threads.virtual.enabled=true'];
  if (process.argv.includes('--kafka')) flags.push('--rerag.ingestion.kafka.bootstrap=192.168.1.8:15447');
  const child = spawn(java, ['-Xmx550m', '-jar', jar, ...flags],
    {cwd:root, windowsHide:true, stdio:['ignore','inherit','inherit']});
  processes.add(child);
  child.once('error', close);
  child.once('exit', () => {
    processes.delete(child);
    if (!stopping) console.error('节点退出 ' + port);
    if (!processes.size) close();
  });
  return child;
}

async function launch() {
  // Stagger schema initialization, avoiding concurrent first-run DDL on an empty development DB.
  for (const [port,role] of [[18681,'api'],[18682,'api'],[18683,'worker']]) {
    if (stopping) return;
    const child = start(port,role);
    let ready = false;
    for (let i=0; i<100 && !stopping && processes.has(child); i++) {
      await new Promise(resolve => setTimeout(resolve,1000));
      try {
        const r = await fetch('http://127.0.0.1:'+port+'/actuator/health',{signal:AbortSignal.timeout(2500)});
        if (r.ok && (await r.json()).status==='UP') { ready=true; break; }
      } catch { /* Still warming. */ }
    }
    if (!ready) {
      if (!stopping) process.exitCode = 1;
      return close();
    }
  }
  console.log('本机双实例与 Worker 就绪。保留本窗口，用 start-idea.cmd 打开前台和管理台。按 Ctrl+C 退出。');
  if (process.argv.includes('--verify')) {
    const check = spawn(process.execPath, ['rerag-admin/tests/capacity-live.mjs'],
      {cwd:root, windowsHide:true, stdio:'inherit'});
    check.once('exit', code => { process.exitCode = code ?? 1; close(); });
    check.once('error', () => { process.exitCode = 1; close(); });
  }
}
await launch();
