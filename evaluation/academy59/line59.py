"""Synthetic enterprise circuit lab. Put run46.py and run51.py next to this file on the teaching host."""
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import sys

ROOT = Path(__file__).parent


def encode(value):
    return json.dumps(value, ensure_ascii=False)


def corpus():
    return json.loads((ROOT/'lines.json').read_text('utf8'))


def documents():
    for case in corpus():
        name = case["name"]
        sections = [f'## {field}\n\n【{name}】{field}：{value}。' for field, value in case["facts"]]
        yield dict(documentId=case['doc'], filename=case['doc']+'.md', dimensions={}, version=1,
                   content=f'# {name}\n\n'+'\n\n'.join(sections))


def jobs():
    for case in corpus():
        for i, (question, required) in enumerate(case['questions'], 1):
            item = dict(id=case['id']+str(i), question=question, doc=case['doc'],
                        expected=[case['facts'][index][1] for index in required], unsupported=not required)
            for strategy in ('RERAG', 'ADVANCED'):
                for stream in (False, True):
                    yield item, strategy, stream


def execute(job):
    from run51 import run
    return run(job)


if __name__ == '__main__':
    if sys.argv[1:] == ['publish']:
        from run51 import publish
        for doc in documents():
            print(encode(publish(doc)), flush=True)
    elif sys.argv[1:] == ['test']:
        with ThreadPoolExecutor(max_workers=3) as pool:
            for row in pool.map(execute, jobs()):
                print(encode(row), flush=True)
    else:
        sys.exit('Choose publish on an empty lab, or test')
