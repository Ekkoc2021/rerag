/**
 * Loopback-only lab balancer. Peers come from local configuration, never from a request.
 * Do not replay a failed POST. The client owns the business request id and SSE cursor.
 */
import http from 'node:http';
import { pipeline } from 'node:stream/promises';
import { pathToFileURL } from 'node:url';

const host = '127.0.0.1';
const hop = new Set(['connection','keep-alive','transfer-encoding','te','trailer','upgrade',
  'proxy-authorization','proxy-authenticate','forwarded','host']);

function clean(headers) {
  const skip = new Set((headers.connection ?? '').toLowerCase().split(',').map(v => v.trim()));
  return Object.fromEntries(Object.entries(headers).filter(([name]) =>
    !hop.has(name) && !skip.has(name) && !name.startsWith('x-forwarded-')));
}

export function gateway(port, upstreams) {
  const valid = n => Number.isInteger(n) && n >= 1024 && n <= 65535;
  if (!valid(port) || !upstreams.length || upstreams.includes(port) || !upstreams.every(valid)
      || new Set(upstreams).size !== upstreams.length) throw new Error('Invalid local ports');
  const peers = upstreams.map(port => ({port, ready:false, active:0, checking:false}));
  const agent = new http.Agent({keepAlive:true, maxSockets:64, maxFreeSockets:4});
  let cursor = 0;

  async function probe(peer) {
    if (peer.checking) return;
    peer.checking = true;
    try {
      const r = await fetch('http://' + host + ':' + peer.port + '/actuator/health',
        {redirect:'error',signal:AbortSignal.timeout(2000)});
      peer.ready = r.ok && (await r.json()).status === 'UP';
    } catch {
      peer.ready = false;
    } finally {
      peer.checking = false;
    }
  }

  function pick() {
    let chosen;
    for (let i=0; i<peers.length; i++) {
      const peer = peers[(cursor+i)%peers.length];
      if (peer.ready && peer.active < 48 && (!chosen || peer.active < chosen.active)) chosen = peer;
    }
    if (chosen) cursor = (peers.indexOf(chosen)+1)%peers.length;
    return chosen;
  }

  const server = http.createServer((req, res) => {
    const unique = ['authorization','x-user-id','x-rerag-turn','last-event-id','host'];
    if (unique.some(name => req.headersDistinct[name]?.length > 1)) return res.writeHead(400).end();
    if (![host+':'+port,'localhost:'+port].includes(req.headers.host)
        || !req.url.startsWith('/') || req.url.startsWith('//')) return res.writeHead(400).end();
    const peer = pick();
    if (!peer) return res.writeHead(503, {'Retry-After':'1'}).end();
    peer.active++;
    const upstream = http.request({host,port:peer.port,method:req.method,path:req.url,
      headers:clean(req.headers),agent,timeout:155000}, response => {
        res.writeHead(response.statusCode,clean(response.headers));
        pipeline(response,res).catch(() => res.destroy());
    });
    res.once('close', () => {
      peer.active--;
      if (!res.writableFinished) upstream.destroy();
    });
    upstream.once('timeout', () => upstream.destroy(new Error('upstream timeout')));
    upstream.once('error', err => {
      if (err.code === 'ECONNREFUSED') peer.ready = false;
      if (!res.headersSent) res.writeHead(502).end();
      else res.destroy();
    });
    req.once('aborted', () => upstream.destroy());
    req.once('error', () => upstream.destroy());
    req.pipe(upstream);
  });
  const clock = setInterval(() => peers.forEach(probe), 2000);
  peers.forEach(probe);
  server.once('close', () => { clearInterval(clock); agent.destroy(); });
  return server.listen(port, host);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const [port,...peers] = process.argv.slice(2).map(Number);
  gateway(port,peers);
}
