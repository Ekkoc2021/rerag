"""Count real, approved synthetic questions only. No provider payloads are logged."""
import uuid
from check import app, call, CASES, save


def counters(port):
    text = call(port, '/actuator/prometheus', user='curator')[2]
    return [s for s in text.splitlines() if s.startswith(('rerag_model_admitted_total',
            'rerag_model_rejected_total','rerag_model_settled_total','rerag_model_settlement_failed_total'))]


def challenge(port, case, stream):
    body = dict(question=case['question'], dimensions={})
    path = '/api/v1/answers' + ('/stream' if stream else '')
    code, _, data, ms = call(port, path, body, headers={'X-Rerag-Strategy': 'ADVANCED'})
    row = dict(id=case['id'], stream=stream, code=code, ms=ms, ok=False)
    if code != 200:
        return row
    if stream:
        if not data or data[-1][1]!='final':
            return dict(row, failure=data[-1][1] if data else 'empty')
        final = data[-1][2]
        data = final['answer']
    cites = [c for c in data['citations'] if c['chunkId'].startswith(case['doc']+':')]
    return dict(row, outcome=data['outcome'], references=len(cites), cached=data['cached'],
                ok=data['outcome']=='ANSWER_READY' and bool(cites) and not data['cached']
                   and all(any(v in c['text'] for c in cites) for v in case['expected']))


if __name__ == '__main__':
    flags = ['--rerag.model-budget.enabled=true', '--rerag.model-budget.pool=check-'+uuid.uuid4().hex[:10]]
    with app(18667, *flags) as a, app(18677, *flags) as b:
        rows = [challenge(a, CASES[0], False), challenge(b, CASES[1], True), challenge(a, CASES[2], True)]
        for port in (a,b):
            metrics = counters(port)
            rows.append(dict(port=port, metrics=metrics, ok=all(any(k in line for line in metrics)
                            for k in ('admitted_total','settled_total')) and not any('failed_total' in line for line in metrics)))
        save('67/functional.json', rows)
