"""Read actual authorized metrics and check that the local Prometheus server can ingest them."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
import urllib.parse
from check import app, call, probe, CASES, save, ROOT


def scrape(ports):
    candidates = list((ROOT/'.m2/stage67/prom').glob('**/prometheus.exe'))
    binary = os.environ.get('PROMETHEUS_BIN') or (str(candidates[0]) if candidates else 'prometheus')
    # Never copy a credential to test results, command arguments, logs or an externally reachable server.
    with tempfile.TemporaryDirectory(dir=ROOT/'.m2/local', ignore_cleanup_errors=True) as folder:
        users = dict(line.split('=',1) for line in (ROOT/'.m2/local/lab.users').read_text().splitlines() if '=' in line)
        token = Path(folder)/'token'
        token.write_text(users['curator'])
        token.chmod(0o600)
        config = dict(scrape_configs=[dict(job_name='rerag', scrape_interval='2s',
            scrape_timeout='1s', metrics_path='/actuator/prometheus', follow_redirects=False,
            authorization={'type':'Bearer','credentials_file':'token'},
            http_headers={'X-User-Id':{'values':['curator']}},
            static_configs=[dict(targets=['127.0.0.1:'+str(p) for p in ports])])])
        (Path(folder)/'scrape.yml').write_text(json.dumps(config))
        cmd = [binary, '--web.listen-address=127.0.0.1:19668', '--config.file=scrape.yml',
               '--storage.tsdb.path=data', '--storage.tsdb.retention.time=1h']
        with (ROOT/'.m2/prom-local.log').open('wb') as log:
            server = subprocess.Popen(cmd, cwd=folder, stdout=log, stderr=log)
            try:
                for _ in range(25):
                    time.sleep(1)
                    if server.poll() is not None:
                        break
                    try:
                        def query(expr):
                            url = '/api/v1/query?' + urllib.parse.urlencode({'query':expr})
                            result = call(19668, url, user=None)[2]['data']['result']
                            return sum(float(row['value'][1]) for row in result)
                        up = query('up{job="rerag"}')
                        served = query('rerag_traffic_duration_seconds_count{result="served"}')
                        if up==len(ports) and served >= 2:
                            return dict(test='Prometheus integration', up=up, served=served, ok=True)
                    except (OSError, KeyError):
                        pass
                return dict(test='Prometheus integration', ok=False)
            finally:
                if server.poll() is None:
                    server.terminate()
                server.wait(timeout=10)
                token.unlink(missing_ok=True)


if __name__ == '__main__':
    with app(18668, '--rerag.role=api') as a, app(18678, '--rerag.role=worker') as b:
        rows = [probe(a, CASES[0], False), probe(a, CASES[2], True)]
        for user, expected in ((None,401), ('learner',403), ('curator',200)):
            code, _, body, _ = call(a, '/actuator/prometheus', user=user)
            names = sorted({s.split('{')[0].split(' ')[0] for s in body.splitlines()
                            if s.startswith('rerag_traffic_')}) if code==200 else []
            rows.append(dict(test='access', role=user, status=code, names=names,
                             ok=code==expected and (expected!=200 or 'rerag_traffic_duration_seconds_count' in names)))
        code, _, data, _ = call(a, '/api/v1/platform/status', user='curator')
        cap = data.get('capacity', {})
        fresh = cap.get('fleet', {}).get('fresh', 0)
        nodes = {n['node'] for n in cap.get('fleet', {}).get('nodes', []) if n['fresh']}
        rows.append(dict(test='admin', code=code, fresh=fresh, ok=code==200 and
                    {'pc-18668','pc-18678'}.issubset(nodes) and cap['json']['served']>=1 and cap['sse']['served']>=1))
        rows.append(scrape((a,b)))
        save(os.environ.get('RERAG_MONITOR_REPORT', '68/live.json'), rows)
