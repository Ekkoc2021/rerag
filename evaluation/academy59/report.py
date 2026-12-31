"""Derive the anonymized incident cards from the actual request receipts."""
import json
from math import ceil
from pathlib import Path
import sys

HERE = Path(__file__).parent
OLD = HERE.parent/'quality52/locked'
TARGET = HERE.parents[1]/'rerag-admin/academy/incidents.json'


def load(path):
    return [json.loads(line) for line in path.read_text('utf8').splitlines()]


def latency(rows):
    def percentile(key, n):
        return sorted(r[key] for r in rows)[ceil(len(rows)*n/100)-1]
    return dict(passed=sum(r['ok'] for r in rows), waited=sum(bool(r['waitSeconds']) for r in rows),
                p95=percentile('clientMs',95), p99=percentile('clientMs',99), http99=percentile('ms',99))


def one(rows, name):
    return next(r for r in rows if r['id']==name and r.get('strategy','RERAG')=='RERAG')


def keys(rows):
    return {(r['id'], r['sse'], r.get('strategy')) for r in rows}


def report():
    old, paced = load(OLD/'caller-v525.jsonl'), load(HERE/'paced.jsonl')
    assert len(old)==len(paced)==len(keys(old))==300 and keys(old)==keys(paced)
    assert sum(r['sse'] for r in paced)==150
    for r in paced:
        assert (r['sentMs'] >= r['plannedMs']-1 and r['endMs'] >= r['sentMs']
                and abs(r['endMs']-r['sentMs']-r['clientMs'])<=2)
    delay = max(r['sentMs']-r['plannedMs'] for r in paced)
    end = max(r['endMs'] for r in paced)
    print('Burst', latency(old), 'Paced', latency(paced), 'max drift',delay,'duration',end)
    cards = {}
    for source, target, names, size in [
        (HERE/'before.jsonl', HERE/'after.jsonl', ['S1','S5','N5','F5'], 72),
        (OLD/'blind-v525.jsonl', HERE/'x-after.jsonl', ['X12','X48'], 96),
        (OLD/'caller-v525.jsonl', HERE/'paced.jsonl', ['R285'], 300)
    ]:
        before, after = load(source), load(target)
        assert len(before)==len(after)==len(keys(before))==size and keys(before)==keys(after)
        for name in names:
            cases = []
            for dataset in (before,after):
                row=one(dataset,name)
                cases.append({k:row[k] for k in ('id','sse','ok','outcome','reason','text','steps',
                             'ms','clientMs','waitSeconds','trace') if k in row})
            cards[name]=cases
    return dict(before=latency(old),paced=latency(paced),wall=end,drift=delay,cards=cards)


if __name__=='__main__':
    output=json.dumps(report(),ensure_ascii=False,indent=2)+'\n'
    if sys.argv[1:]==['--write']:
        TARGET.write_bytes(output.encode())
    assert TARGET.read_text('utf8')==output
