"""Kill only processes created by this exercise. The external lab and existing apps are never stopped."""
from contextlib import ExitStack
from datetime import datetime, timezone
import subprocess
import time
from check import ROOT, app, call, probe, save, CASES
from replay import exercise


def wait_for(port, node):
    for _ in range(30):
        try:
            code, hdr, _, _ = call(port, '/actuator/health', user=None)
            if code == 200 and hdr.get('X-Rerag-Node') == node:
                return
        except OSError:
            pass
        time.sleep(.4)
    raise TimeoutError(node)


def check():
    flags = ['--rerag.role=api','--rerag.admission.redis=true','--rerag.model-budget.enabled=true',
             '--spring.threads.virtual.enabled=true']
    gate = 18689
    with ExitStack() as primary, app(18679,*flags) as b:
        a = primary.enter_context(app(18669,*flags))
        gateway = subprocess.Popen(['node','scripts/scale/gateway.mjs',str(gate),str(a),str(b)],cwd=ROOT)
        try:
            wait_for(gate,'pc-18669')
            wait_for(gate,'pc-18679')
            if gateway.poll() is not None:
                raise RuntimeError('gateway port unavailable')
            rows = [probe(gate, q, stream) for q in CASES for stream in (False,True)]
            stamp = datetime.now(timezone.utc).isoformat()
            cold = probe(a, CASES[0], True, asOf=stamp)
            hot = probe(b, CASES[0], True, asOf=stamp)
            rows.append(dict(test='verified cross-node cache', cold=cold, hot=hot,
                             ok=cold['ok'] and hot['ok'] and not cold['cached'] and hot['cached']))

            def stop_owner():
                primary.close()
                wait_for(gate,'pc-18679')

            rows.extend(exercise(a,gate,stop_owner))
            checks = [probe(gate, q, True) for q in CASES]
            rows.append(dict(test='peer only', checks=checks,
                             ok=all(v['ok'] and v.get('node')=='pc-18679' for v in checks)))
            with app(18669,*flags):
                wait_for(gate,'pc-18669')
                nodes = {call(gate, '/api/v1/iam/me')[1].get('X-Rerag-Node') for _ in range(4)}
                rows.append(dict(test='rejoin', nodes=sorted(nodes), ok=nodes=={'pc-18669','pc-18679'}))
            return rows
        finally:
            if gateway.poll() is None:
                gateway.terminate()
            gateway.wait(timeout=10)


if __name__ == '__main__':
    save('69/failover.json', check())
