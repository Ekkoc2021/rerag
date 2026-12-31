"""Validate cross-process admission with three requests, never flood a shared counter."""
import uuid
from check import app, call, save, CASES

opt = ['--rerag.admission.redis=true', '--rerag.admission.user-rpm=1',
       '--rerag.admission.user-burst=2', '--rerag.admission.namespace=check-'+uuid.uuid4().hex[:10]]
with app(18662, *opt) as a, app(18672, *opt) as b:
    rows = []
    for port, expected in ((a, 200), (b, 200), (a, 429)):
        status, hdr, _, _ = call(port, '/api/v1/answers', {'question': CASES[1]['question'], 'dimensions': {}})
        retry = int(hdr.get('Retry-After', 0))
        rows.append(dict(port=port, status=status, retry=retry, ok=status==expected and (expected!=429 or retry>0)))
    status = call(b, '/api/v1/answers/cancel', {'id': str(uuid.uuid4())})[0]
    rows.append(dict(test='cancel lane still accessible', status=status, ok=status==404))
    save('62/functional.json', rows)
