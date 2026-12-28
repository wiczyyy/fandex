# Same choice as the app's Setup.kt rubyMode: modern games 0, old RGSS games 2.
import os,re,sys
d=sys.argv[1];n=[x.lower() for x in os.listdir(d)]
loose=any(f.lower().endswith('.rb') for r in('Data/Scripts','Scripts') for p,ds,fs in os.walk(os.path.join(d,r)) if p[len(d):].count('/')<=4 for f in fs)
modern=any(re.search(r'ruby\d+.*\.dll$',x) for x in n) or loose
old=not modern and any(re.match(r'^rgss\d.*\.dll$',x) for x in n)
want=0 if modern else 2 if old else None
c=os.path.join(d,'mkxp.json')
if want is not None:
    if not os.path.isfile(c): open(c,'w').write('{\n  "syntaxTransform": %d\n}\n'%want)
    else:
        t=open(c,encoding='utf-8',errors='surrogateescape').read();m=re.search(r'(?m)^(?!\s*//)(.*?)"syntaxTransform"\s*:\s*-?\d+',t)
        if not m:
            i=t.find('{')
            if i>=0: t=t[:i+1]+'\n  "syntaxTransform": %d,'%want+t[i+1:]
        elif m.group(0).rstrip().endswith('2') and want==0: t=t[:m.start()]+m.group(1)+'"syntaxTransform": 0'+t[m.end():]
        open(c,'w',encoding='utf-8',errors='surrogateescape').write(t)
print('ruby mode',want)
