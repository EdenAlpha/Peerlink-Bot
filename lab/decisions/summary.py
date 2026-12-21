"""Report the two totals and the order effect for a verified paired run."""
import csv
from pathlib import Path
import sys

def summarize(file):
    lines = Path(file).read_text().splitlines()
    start = lines.index('pair,decisions,first,original_ns,revised_ns')
    rows = list(csv.DictReader(lines[start:]))
    if len(rows) != 16:
        raise ValueError('Expected 16 pairs')
    for i, r in enumerate(rows):
        if int(r['pair']) != i or int(r['decisions']) != 2048 or r['first'] != ('original','revised')[i % 2]:
            raise ValueError(f'Unexpected block {i}')
        if min(int(r['original_ns']),int(r['revised_ns'])) <= 0:
            raise ValueError('Bad CPU counter')
    for order in ('original', 'revised', 'all'):
        selected = [r for r in rows if order == 'all' or r['first'] == order]
        total = sum(int(r['decisions']) for r in selected)
        old = sum(int(r['original_ns']) for r in selected)
        new = sum(int(r['revised_ns']) for r in selected)
        wins = sum(int(r['revised_ns']) < int(r['original_ns']) for r in selected)
        print(f'{order:8}  decisions={total}  original_us={old/total/1000:.2f}  '
              f'revised_us={new/total/1000:.2f}  change={(new/old-1)*100:+.2f}%  '
              f'faster_pairs={wins}/{len(selected)}')

if __name__ == '__main__':
    summarize(sys.argv[1])
