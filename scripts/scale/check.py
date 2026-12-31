"""Run a real Java 21 lab JVM on loopback only. Retain assertions, never credentials or answer bodies."""
import argparse
import hashlib
import json
import os
import subprocess
import time
import urllib.error
import urllib.request
from contextlib import contextmanager
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
JAR = Path(os.environ.get('RERAG_TEST_JAR', ROOT / 'rerag-app/rerag-boot/target/rerag-boot-0.1.0-SNAPSHOT.jar'))

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


CLIENT = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())
FIXTURE = ROOT/'evaluation/mainline/blind.jsonl'
CASES = [row for row in map(json.loads, FIXTURE.read_bytes().splitlines())
         if row['id'] in ('R201', 'R038', 'R126')]


def call(port, path, body=None, user='learner', headers=None):
    hdr = {'Content-Type': 'application/json'}
    if user:
        users = dict(line.split('=', 1) for line in (ROOT/'.m2/local/lab.users').read_text().splitlines() if '=' in line)
        hdr.update({'Authorization': 'Bearer ' + users[user], 'X-User-Id': user})
    hdr.update(headers or {})
    req = urllib.request.Request(f'http://127.0.0.1:{port}'+path,
                                 None if body is None else json.dumps(body).encode(), hdr)
    started = time.monotonic()
    try:
        with CLIENT.open(req, timeout=100) as res:
            text = res.read().decode()
            status, meta = res.status, res.headers
    except urllib.error.HTTPError as ex:
        status, meta, text = ex.code, ex.headers, '{}'
    ms = round(1000 * (time.monotonic() - started))
    if 'event-stream' in meta.get_content_type():
        data = []
        for frame in text.replace('\r', '').split('\n\n'):
            fields = dict(s.split(': ', 1) for s in frame.splitlines() if ': ' in s)
            if 'data' in fields:
                data.append((int(fields['id']), fields['event'], json.loads(fields['data'])))
        return status, meta, data, ms
    return status, meta, json.loads(text) if text.startswith(('{', '[')) else text, ms


@contextmanager
def app(port, *options):
    log = ROOT/f'.m2/scale-{port}.log'
    try:
        call(port, '/actuator/health', user=None)
    except urllib.error.URLError:
        pass
    else:
        raise RuntimeError('port in use')
    java = Path(os.environ['JAVA_HOME'])/'bin/java'
    cmd = [str(java), '-Xmx550m', '-jar', str(JAR), '--server.address=127.0.0.1',
           f'--server.port={port}', f'--rerag.live.node=pc-{port}', '--rerag.quality.workers=false',
           '--spring.datasource.hikari.maximum-pool-size=7', *options]
    with log.open('wb') as output:
        process = subprocess.Popen(cmd, cwd=ROOT, stdout=output, stderr=subprocess.STDOUT)
        try:
            for _ in range(120):
                if process.poll() is not None:
                    break
                try:
                    if call(port, '/actuator/health', user=None)[0] == 200:
                        yield port
                        return
                except urllib.error.URLError:
                    pass
                time.sleep(1)
            raise RuntimeError(f'Check local startup log {log.name}')
        finally:
            if process.poll() is None:
                process.terminate()
            process.wait(timeout=20)


def probe(port, case, stream, **params):
    path = '/api/v1/answers' + ('/stream' if stream else '')
    code, headers, result, ms = call(port, path, dict(question=case['question'], dimensions={}, **params))
    row = dict(id=case['id'], stream=stream, status=code, ms=ms, ok=False)
    if code != 200:
        return row
    if stream:
        row['node'] = headers.get('X-Rerag-Node')
        if not result or result[-1][1] != 'final':
            row['failure'] = result[-1][1] if result else 'empty'
            return row
        answer = result[-1][2]['answer']
        text = ''.join(d['text'] for _, event, d in result if event == 'delta')
        if text != (answer.get('answer') or ''):
            return dict(row, failure='delta mismatch')
        result = answer
    cited = [c['text'] for c in result['citations'] if c['chunkId'].startswith(case['doc']+':')]
    passed = all(v in (result.get('answer') or '') and any(v in s for s in cited) for v in case['expected'])
    return dict(row, outcome=result['outcome'], cached=result['cached'], citations=len(cited),
                ok=bool(cited) and passed and result['outcome']=='ANSWER_READY')


def run(port):
    assert len(CASES) == 3
    results = [probe(port, q, stream) for q in CASES for stream in (False, True)]
    results.append(dict(test='no-auth', ok=call(port, '/api/v1/answers', {}, user=None)[0] == 401))
    status, _, metrics, _ = call(port, '/actuator/prometheus', user='curator')
    lines = [line for line in metrics.splitlines() if line.startswith('rerag_traffic_duration_seconds_count')]
    results.append(dict(test='transport', ok=status == 200 and len(lines) >= 3, counters=lines))
    return results


def save(name, rows):
    doc = dict(jar=hashlib.sha256(JAR.read_bytes()).hexdigest(), results=rows)
    folder = (ROOT/'evaluation/scale').resolve()
    dest = (folder/name).resolve()
    if not dest.is_relative_to(folder) or dest.suffix != '.json':
        raise ValueError('Use a JSON file inside evaluation/scale')
    dest.parent.mkdir(exist_ok=True, parents=True)
    dest.write_text(json.dumps(doc, ensure_ascii=False, indent=2)+'\n', encoding='utf8', newline='\n')
    print(json.dumps(rows, ensure_ascii=False), flush=True)
    if not rows or not all(row['ok'] for row in rows):
        raise SystemExit(1)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('name')
    args = parser.parse_args()
    with app(18660) as port:
        save(args.name, run(port))
