"""A fixed effective time lets the verified public course answer be reused."""
from datetime import datetime, timezone
from check import app, probe, CASES, save, call

with app(18661) as port:
    stamp = datetime.now(timezone.utc).isoformat()
    rows = []
    for case in CASES:
        for stream in (False, False, True):
            answer = probe(port, case, stream, asOf=stamp)
            rows.append(answer)
    metrics = call(port, '/actuator/prometheus', user='curator')[2]
    counts = [line for line in metrics.splitlines() if line.startswith('rerag_hot_')]
    rows.append(dict(test='hot-hit', ok=all(row.get('cached') == (i%3 == 1) for i,row in enumerate(rows) if not row['stream']), counters=counts))
    save('61/functional.json', rows)
