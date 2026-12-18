#!/usr/bin/env python3
# Short summary of a ninja log: for each FAILED target, its first errors with include chains. Linker errors in full.
import re, sys
text = re.sub(r'\x1b\[[0-9;]*m', '', open(sys.argv[1], errors='replace').read())
maxt = int(sys.argv[2]) if len(sys.argv) > 2 else 12
blocks = re.split(r'(?m)^FAILED: ', text)[1:]
print(f"{len(blocks)} failed targets")
seen = set()
for b in blocks[:maxt]:
    lines = b.split('\n')
    print('=== ' + lines[0][:140])
    out = []
    for i, l in enumerate(lines[2:], 2):
        if re.search(r'error|undefined|ld\.lld', l):
            if 'errors generated' in l: continue
            key = re.sub(r'^.*?/(src|binding|subprojects)/', r'\1/', l)[:200]
            if key in seen: continue
            seen.add(key)
            ctx = [x[:200] for x in lines[max(2, i-4):i] if 'included from' in x]
            out += ctx + [key]
            if len(out) > 14: break
    print('\n'.join(out))
