/**
 * Single-user development launcher. Desktop mode uses a local learner. Historical deployments use SSH.
 * Keep the lab bearer on the server side and never listen on the LAN.
 */
import http from 'node:http';
import {pipeline} from 'node:stream/promises';
import {spawn} from 'node:child_process';
import {existsSync} from 'node:fs';
import {readFile} from 'node:fs/promises';
import {fileURLToPath} from 'node:url';

const root = fileURLToPath(new URL('..', import.meta.url));
const assets = new URL('../rerag-app/rerag-boot/src/main/resources/static/', import.meta.url);
const host = '127.0.0.1';
const port = 18180;
const base = 'http://' + host + ':' + port;
const remote = 'http://127.0.0.1:18080';
const learning = process.argv.includes('--learn');
const local = learning && process.argv.includes('--local');
const idea = local && process.argv.includes('--idea');
let dev;
const offline = learning && process.argv.includes('--offline');
const resilient = learning || process.argv.includes('--ha');
let academy;
const cluster = resilient || process.argv.includes('--cluster');
const live = cluster || process.argv.includes('--live');
const feedback = live || process.argv.includes('--feedback');
const upstreamPort = resilient ? 18092 : cluster ? 18089 : live ? 18088 : feedback ? 18087 : 18080;
const pin = '.m2/rerag-lab-known-hosts';
const target = process.env.RERAG_LAB_HOST || 'ekko@192.168.1.8';
const paths = new Map([
    ['/', ['index.html','text/html']], ['/index.html',['index.html','text/html']],
    ['/workspace.css',['workspace.css','text/css']], ['/workspace.js',['workspace.js','text/javascript']],
    ['/live.js',['live.js','text/javascript']],
    ['/mark.svg',['mark.svg','image/svg+xml']]
]);
function accepts(method, path) {
    if (method === 'POST') return ['/api/v1/telecom/search','/api/v1/answers/stream','/api/v1/answers/cancel','/api/v1/answers', '/api/v1/conversations',
        '/api/v1/lab/feedback','/api/v1/lab/rank'].includes(path);
    return method === 'GET' && (path === '/api/v1/knowledge-bases/course/documents'
        || /^\/api\/v1\/conversations\/[a-zA-Z0-9_-]{1,100}\/messages$/.test(path)
        || /^\/api\/v1\/traces\/[a-zA-Z0-9_-]{1,100}$/.test(path));
}

let adminPreview;
let ssh;
let bearer;
let stopping = false;
const server = http.createServer(async (req, res) => {
    const finish = (status,body='',type='text/plain') => {
        res.writeHead(status,{'Content-Type':type+'; charset=utf-8'});
        res.end(body);
    };
    res.setHeader('Cache-Control','no-store');
    res.setHeader('X-Content-Type-Options','nosniff');
    res.setHeader('Referrer-Policy','no-referrer');
    res.setHeader('Content-Security-Policy',
        "default-src 'self'; base-uri 'none'; form-action 'none'; object-src 'none'; frame-ancestors 'none'; script-src 'self'; style-src 'self'");
    if (req.headers.host !== host + ':' + port || (req.headers.origin && req.headers.origin !== base)) {
        return finish(403);
    }
    const path = req.url;
    try {
        if (academy && req.method === 'GET' && path.startsWith('/learn/')) return await academy.get(path,finish,res);
        if (offline && path !== '/mark.svg') return finish(404);
        if (req.method === 'GET' && paths.has(path)) {
            const [name,type] = paths.get(path);
            let data = await readFile(new URL(name,assets),'utf8');
            if (name === 'index.html') {
                data = data.replace('content="manual"', 'content="local"');
                if (local) data = data.replace('<head>','<head><meta name="rerag-backend" content="desktop">');
                if (academy) data = data.replace('<nav>', '<nav><a href="/learn/" data-icon="books" id="academyLink">学习中心</a>');
                if (resilient) data = data.replace('<html lang="zh-CN">','<html lang="zh-CN" data-feedback-preview data-live-preview data-cluster-preview data-ha-preview>');
                else if (cluster) data = data.replace('<html lang="zh-CN">','<html lang="zh-CN" data-feedback-preview data-live-preview data-cluster-preview>');
                else if (live) data = data.replace('<html lang="zh-CN">','<html lang="zh-CN" data-feedback-preview data-live-preview>');
                else if (feedback) data = data.replace('<html lang="zh-CN">','<html lang="zh-CN" data-feedback-preview>');
            }
            return finish(200,data,type);
        }
        if (req.method === 'GET' && ['/admin/index.html','/console.html','/lab.html','/iam.html'].includes(path)) {
            const admin = adminPreview ? 'http://127.0.0.1:18181' : remote;
            res.writeHead(302, {Location:admin + path});
            return res.end();
        }
        if (!(academy && req.method==='POST' && path==='/api/v1/lab/study') && !accepts(req.method,path)) return finish(404);
        if (req.headers['x-rerag-ui'] !== 'course' ||
            (req.headers['sec-fetch-site'] && req.headers['sec-fetch-site'] !== 'same-origin') ||
            (req.method === 'POST' && req.headers.origin !== base)) return finish(403);
        if (!bearer) return finish(503);
        let body;
        if (req.method === 'POST') {
            if (!/^application\/json(?:;|$)/i.test(req.headers['content-type'] ?? '')) return finish(415);
            const chunks = [];
            let size = 0;
            for await (const chunk of req) {
                size += chunk.length;
                if (size > 32 * 1024) return finish(413);
                chunks.push(chunk);
            }
            body = Buffer.concat(chunks);
        }
        const headers = {'X-User-Id':'learner', 'Authorization':'Bearer '+bearer,
                         'Content-Type':'application/json'};
        const streaming = path === '/api/v1/answers/stream';
        if (streaming) {
            headers.Accept = 'text/event-stream';
            headers['X-Rerag-Mode'] = req.headers['x-rerag-mode'] || 'FAST';
            if ('last-event-id' in req.headers || 'x-rerag-turn' in req.headers) {
                if (!/^[1-9][0-9]{0,8}$/.test(req.headers['last-event-id']) ||
                    !/^[a-f0-9-]{36}$/i.test(req.headers['x-rerag-turn'])) return finish(400);
                headers['Last-Event-ID'] = req.headers['last-event-id'];
                headers['X-Rerag-Turn'] = req.headers['x-rerag-turn'];
            }
        }
        if (streaming || path === '/api/v1/answers') {
            if (req.headers['x-rerag-rollout'] === 'feedback') headers['X-Rerag-Rollout']='feedback';
            for (const key of ['x-rerag-strategy','x-rerag-expansion','x-rerag-backend']) {
                if (/^[A-Z_]{1,24}$/.test(req.headers[key] || '')) headers[key] = req.headers[key];
            }
        }
        const client = new AbortController();
        res.once('close', () => { if (!res.writableFinished) client.abort(); });
        const upstream = await fetch(remote+path, {
            method:req.method,headers,body,redirect:'error',signal:AbortSignal.any([client.signal,AbortSignal.timeout(155000)])
        });
        if (upstream.headers.get('X-Rerag-Telecom') === '1') res.setHeader('X-Rerag-Telecom','1');
        if (upstream.headers.get('X-Rerag-Live') === '38') res.setHeader('X-Rerag-Live','38');
        if (streaming && upstream.ok && upstream.headers.get('content-type')?.startsWith('text/event-stream')) {
            res.writeHead(200, {'Content-Type':'text/event-stream; charset=utf-8','X-Accel-Buffering':'no'});
            return await pipeline(upstream.body, res);
        }
        const retry = upstream.headers.get('retry-after');
        if (upstream.status === 429 && /^\d{1,5}$/.test(retry || '')) res.setHeader('Retry-After', retry);
        const steps = upstream.headers.get('x-rerag-steps');
        if (steps) res.setHeader('X-Rerag-Steps',steps);
        return finish(upstream.status,await upstream.text(),'application/json');
    } catch {
        if (!res.headersSent) finish(502);
        else res.destroy();
    }
});

function stop(code, message) {
    if (stopping) return;
    stopping = true;
    if (message) console.error(message);
    dev?.close();
    bearer = undefined;
    adminPreview?.httpServer.close();
    adminPreview?.httpServer.closeAllConnections();
    server.closeAllConnections();
    server.close();
    if (ssh) { ssh.stdin.end(); ssh.kill(); }
    process.exitCode = code;
    setTimeout(() => process.exit(code), 350).unref();
}
for (const sig of ['SIGINT','SIGTERM','SIGHUP']) process.on(sig, () => stop(0));
server.on('error', () => stop(1, '本地 18180 端口已占用，请检查已启动的工作台。'));

function openWorkspace(){
    if (process.argv.includes('--open') && process.platform === 'win32') {
        spawn('explorer.exe',[base+(learning?'/learn/':'/')],{windowsHide:true,stdio:'ignore'}).unref();
    }
}

async function launchDesktop(health) {
    try {
        const probe = await fetch(remote+'/api/v1/knowledge-bases/course/documents',{
            headers:{Authorization:'Bearer '+bearer, 'X-User-Id':'learner'},
            redirect:'error', signal:AbortSignal.timeout(12000)
        });
        const documents = probe.ok ? (await probe.json()).documents : null;
        if (!Array.isArray(documents)) throw Error('not ready');
        await Promise.all([...paths.values()].map(([name])=>readFile(new URL(name,assets))));
        if (existsSync(new URL('../rerag-admin/dist/index.html',import.meta.url))) {
            try {
                const {previewAdmin} = await import('../rerag-admin/preview.mjs');
                adminPreview = await previewAdmin({assets, workspace:base, upstream:remote});
                console.log('本地管理平台 http://127.0.0.1:18181/admin/index.html ');
            } catch {
                console.warn('本地管理预览不可用，请检查前端依赖和 18181 端口。将使用 Java 内置管理页面。');
            }
        }
        if (stopping) return adminPreview?.httpServer.close();
        academy?.online(health,documents.length,!!adminPreview);
        server.listen(port,host,()=>{
            if (academy) console.log('学习中心 '+base+'/learn/');
            console.log('ReRAG 已就绪 '+base+'/   关闭此终端或按 Ctrl+C 可停止。');
            openWorkspace();
        });
    } catch { stop(1,'未能连接课程服务，请检查后端和 learner 账号。'); }
}

async function run() {
    // A second double-click should reuse the already authorized instance.
    if(process.argv.includes('--open')) {
        const old = await fetch(base+(offline?'/learn/status':'/'),{signal:AbortSignal.timeout(1500),redirect:'error'})
            .catch(()=>null);
        const home = old?.ok ? await old.text() : '';
        if (offline && home.includes('"offline":true')) return openWorkspace();
        if(home.includes('name="rerag-access" content="local"')) {
            if (local !== home.includes('name="rerag-backend" content="desktop"')) return stop(1,'先关闭已有工作台再切换后端。');
            if (local && process.argv.includes('--idea')) return stop(1,'请先关闭正在运行的本地启动器，再切换到 IDEA 模式。');
            if (learning && !home.includes('id="academyLink"')) return stop(1,'请先关闭旧版启动器，再打开学习中心。');
            if (resilient !== home.includes('data-ha-preview') || cluster !== home.includes('data-cluster-preview') || live !== home.includes('data-live-preview') || feedback !== home.includes('data-feedback-preview')) {
                console.error('请先关闭正在运行的工作台，再切换试点版本。');
                process.exitCode = 1;
                return;
            }
            openWorkspace();
            return;
        }
    }
    if (learning) {
        try {
            const {prepare}=await import('./academy/server.mjs');
            academy=await prepare(offline,local,idea);
        } catch(error) { console.error(error.message); process.exitCode=1; return; }
        if (offline) {
            server.listen(port,host,()=>{console.log('离线学习 '+base+'/learn/');openWorkspace();});
            return;
        }
    }
    if(local){
        const {localBackend}=await import('./local/run.mjs');
        dev=localBackend({idea,failed:message=>stop(1,message)});
        try {
            const ready=await dev.start();
            if(stopping)return;
            bearer=ready.token;
            await launchDesktop(ready.health);
        } catch(error) {stop(1,error.message)}
        return;
    }
    if (!/^[\w.-]+@[\w.-]+$/.test(target) || target.startsWith('-')) {
        throw Error('invalid host');
    }
    const flags = ['-T','-o','ExitOnForwardFailure=yes','-o','ServerAliveInterval=20',
        '-o','ServerAliveCountMax=3','-o','ConnectTimeout=10',
        '-L','127.0.0.1:18080:127.0.0.1:'+upstreamPort];
    if (existsSync(new URL('../'+pin,import.meta.url)) && target.endsWith('@192.168.1.8')) {
        flags.push('-o','UserKnownHostsFile='+pin,'-o','StrictHostKeyChecking=yes');
    }
    console.log('正在连接 ReRAG 小主机。如有提示，请输入 SSH 登录密码。');
    // This command deliberately emits a single learner credential to the private pipe.
    const checks = learning ? (await import('./academy/runtime.mjs')).inspection + '; ' : '';
    const command = checks + "sudo -n awk -F= '$1 == \"learner\" {print \"RERAG_LEARNER=\" $2;exit}' /etc/rerag/demo/lab.users && exec cat >/dev/null";
    ssh = spawn('ssh', [...flags, target, command], {
        cwd:root,windowsHide:true,stdio:['pipe','pipe','inherit']
    });
    // An optional askpass helper is used only by the SSH child.
    delete process.env.LAB_SSH_LOGIN;
    ssh.on('error',()=>stop(1,'未能启动 OpenSSH 客户端。'));
    ssh.stdin.on('error',()=>stop(1,'SSH 通道已关闭。'));
    ssh.on('exit',()=>stop(1,'SSH 已断开。请确认主机可用、18080 端口空闲后重新启动。'));
    const timer = setTimeout(()=>stop(1,'连接超时，请检查 SSH 登录或课程账号。'),90000);
    timer.unref();
    ssh.stdout.setEncoding('utf8');
    let buffer = '';
    ssh.stdout.on('data',async str => {
        if (bearer || stopping) return;
        buffer += str;
        if (buffer.length>8192) return stop(1,'SSH 返回格式异常。');
        const line = buffer.match(/(?:^|\n)RERAG_LEARNER=([a-f0-9]{64})\r?\n/);
        if (!line) return;
        bearer = line[1];
        const health=buffer.split('RERAG_LEARNER=')[0];
        buffer = '';
        clearTimeout(timer);
        await launchDesktop(health);
    });
}
run().catch(()=>stop(1,'启动失败，请检查主机设置。'));
