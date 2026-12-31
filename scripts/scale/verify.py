"""Offline evidence check. Never request an identity or contact an external service."""
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DATA = ROOT/'evaluation/scale'


def results(report):
    snapshot = json.loads((DATA/report).read_bytes())
    assert re.fullmatch('[0-9a-f]{64}', snapshot['jar']), report
    assert snapshot['results'] and all(row['ok'] for row in snapshot['results']), report
    return snapshot['results']


def verify():
    for number in range(61,71):
        book, = (ROOT/'docs/learn').glob(f'{number}-*.md')
        for link in re.findall(r'\]\(([^)]+)\)',book.read_text(encoding='utf8')):
            if not link.startswith(('https://','http://','#')):
                assert (book.parent/link.split('#')[0]).resolve().exists(), (book,link)
    scenarios = {(q,s) for q in ['R201','R038','R126'] for s in (True,False)}
    for report in ['60/before.json','60/after.json','66/functional.json','69/failover.json','69/confirmation.json']:
        rows = results(report)
        assert {(r['id'],r['stream']) for r in rows if 'id' in r} == scenarios
        assert all(r['citations']>0 for r in rows if 'id' in r)
    assert sum(r.get('cached',False) for r in results('61/functional.json'))>=3
    assert [r['status'] for r in results('62/functional.json')]==[200,200,429,404]
    assert [r['status'] for r in results('63/functional.json')]==[200,404,404]
    assert any(r.get('status')==403 for r in results('64/functional.json'))
    assert results('65/functional.json')[1]['states'][-1]=='DONE'
    assert 'cluster_slots_ok:16384' in (DATA/'66/redis.txt').read_text()
    assert sum(r.get('references',0)>0 for r in results('67/functional.json'))==3
    for report in ['68/live.json','69/monitor.json']:
        assert results(report)[-1]['up']==2
    rows = {r['test']:r for r in results('69/failover.json') if 'test' in r}
    assert rows['verified cross-node cache']['hot']['cached']
    assert len(rows['peer only']['checks'])==3 and len(rows['rejoin']['nodes'])==2
    replicas = (DATA/'69/replicas.txt').read_text()
    assert 'ES after: 2 nodes' in replicas and 'PG after: old writer stopped' in replicas
    print('10 chapters, ordinary/SSE cases, role isolation, quota, handoff, monitoring and rejoin verified')


if __name__ == '__main__':
    verify()
