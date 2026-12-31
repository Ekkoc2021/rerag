"""Check the teaching breakpoint tables against actual statements, including the interview deck."""
from pathlib import Path
import json
import re
import sys

ROOT = Path(__file__).resolve().parents[2]
REFERENCE = Path(__file__).with_suffix('.json')
TARGET = re.compile(r'\[([^]\n]+)\]\(\.\./\.\./(rerag-(?:app|parser)/[^)]+)#L(\d+)\)')


def collect():
    result = {}
    for folder, count in [('backend28', 86), ('interview29', 30), ('stack70', 60)]:
        found = 0
        for doc in sorted((ROOT / 'docs' / folder).glob('*.md')):
            for index, (label, path, number) in enumerate(TARGET.findall(doc.read_text('utf8'))):
                line = int(number)
                if folder != 'stack70':
                    assert re.search(rf'(?:· |第 ){line}(?: 行)?$', label), label
                key = f'{folder}/{doc.name}/{index}'
                statement = (ROOT / path).read_text('utf8').splitlines()[line - 1].strip()
                assert statement, (label, path)
                result[key] = [path, statement]
                found += 1
        assert found == count, (folder, found)
    return result


if __name__ == '__main__':
    if not __debug__:
        sys.exit('Do not disable assertions')
    values = collect()
    if sys.argv[1:] == ['--accept-reviewed']:
        REFERENCE.write_text(json.dumps(values, ensure_ascii=False, indent=2) + '\n', 'utf8', newline='\n')
    original = json.loads(REFERENCE.read_text('utf8'))
    bad = [key for key in original.keys() | values.keys() if values.get(key) != original.get(key)]
    if bad:
        sys.exit('Inspect changed teaching breakpoints before accepting: ' + ', '.join(sorted(bad)))
    print(f'PASS {len(values)} source statements')
