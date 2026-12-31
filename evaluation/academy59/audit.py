"""Recompute the strict course score and publish only synthetic fields in the teaching UI."""
import hashlib
import json
from math import ceil
from pathlib import Path
import sys
from line59 import ROOT, jobs, corpus

TARGET = ROOT.parents[1]/'rerag-admin/academy/lineReplay.json'


def audit(name):
    rows = [json.loads(line) for line in (ROOT/f'{name}.jsonl').read_text('utf8').splitlines()]
    public = []
    for row, (case, strategy, stream) in zip(rows, jobs(), strict=True):
        key = case['id'], strategy, stream
        assert key == (row['id'], row['strategy'], row['sse']), key
        assert row['trace'] and row['ms'] >= 0, key
        n = len(case['expected'])
        assert n == len(row['said']) == len(row['found'])
        if n:
            ok = (row['outcome'] == 'ANSWER_READY' and all(row['said']) and all(row['found'])
                  and all(chunk.startswith(case['doc']+':') for chunk in row['refs']))
        else:
            ok = (row['outcome'] == 'REFUSED' and row['reason'] == 'NO_EVIDENCE'
                  and not row['text'] and not row['refs'])
        assert row['ok'] == ok, key
        public.append({k: row[k] for k in ('id','strategy','sse','ok','ms','steps','reason','text','refs')})
    ms = sorted(r['ms'] for r in rows)
    print(name, sum(r['ok'] for r in rows), len(rows), 'P95', ms[ceil(.95*len(ms))-1],
          'failures', sorted(set(r['id'] for r in rows if not r['ok'])))
    return public


if __name__ == '__main__':
    if not __debug__:
        sys.exit('Run with assertions enabled')
    for line in (ROOT/'freeze.sha256').read_text().splitlines():
        digest, name = line.split()
        if name.endswith(('.json','.py')):
            assert digest == hashlib.sha256((ROOT/name).read_bytes()).hexdigest(), name
    sets = {name: audit(name) for name in ('before','after','final','release') if (ROOT/f'{name}.jsonl').exists()}
    assert len(sets) == 4 and len(corpus()) == 3
    output = json.dumps(sets, ensure_ascii=False, separators=(',', ':'))+'\n'
    if sys.argv[1:] == ['--write']:
        TARGET.write_bytes(output.encode())
    assert TARGET.read_text('utf8') == output, 'Review data then regenerate with --write'
