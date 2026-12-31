"""Create one isolated training version. No prompts or identities in Kafka records."""
import time
import uuid
from check import app, call, save

option = '--rerag.ingestion.kafka.bootstrap=192.168.1.8:15447'
route = '/api/v1/platform/jobs'
doc = dict(documentId='scale65-'+uuid.uuid4().hex[:10], version=1, knowledgeSpace='review',
           dimensions={}, filename='scale65.md',
           content='# 任务处理演示\n\n这是开发验证材料。装维、网运和营业厅共同演练异步交接。')


def events(port):
    metrics = call(port, '/actuator/prometheus', user='curator')[2]
    return [line for line in metrics.splitlines() if line.startswith('rerag_ingestion_bus_total')]


with app(18665, option, '--rerag.role=api') as a, app(18675, option, '--rerag.role=worker') as w:
    code, _, accepted, _ = call(a, route, doc, 'curator')
    again = call(a, route, doc, 'curator')[2]
    conflict = call(a, route, dict(doc, content='conflict'), 'curator')[0]
    rows = [dict(test='accepted once', status=code, conflict=conflict,
                 ok=code==202 and accepted.get('id')==again.get('id') and conflict==409)]
    history = []
    if code == 202:
        for _ in range(85):
            items = call(a, route, user='curator')[2]
            current = next(item for item in items if item['id']==accepted['id'])
            state = current['state']
            if not history or history[-1]!=state:
                history.append(state)
            if state in ('DONE','FAILED'):
                break
            time.sleep(1)
        rows.append(dict(test='processed', states=history, attempts=current['attempts'],
                         error=current.get('error'), ok=state=='DONE' and current['attempts']==1))
    counters = events(a)+events(w)
    rows.append(dict(test='broker', counters=counters,
                     ok=all(any('event="'+e+'"' in c for c in counters) for e in ['sent','claimed'])))
    save('65/functional.json', rows)
