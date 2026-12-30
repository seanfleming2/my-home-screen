# Lists anything the build uses that is newer than an Android version. Only lines from Old and Speed are fine, as those check first.
# Run after a build: python3 scripts/check-android.py <sdk>/platforms/android-30/data/api-versions.xml launcher/build/out/classes 25
import sys,re,subprocess,glob,xml.etree.ElementTree as ET
X,C,MIN=sys.argv[1],sys.argv[2],int(sys.argv[3])
api={}
for c in ET.parse(X).getroot().iter('class'):
    s=int(c.get('since','1')); api[c.get('name')]=(s,[e.get('name') for e in c if e.tag in('extends','implements')],{e.get('name'):int(e.get('since',s)) for e in c if e.tag in('method','field')})
def find(c,m,seen=()):
    if c not in api: return None
    s,p,ms=api[c]; best=ms.get(m)
    for q in p:
        r=find(q,m)
        if r is not None: best=r if best is None else min(best,r)
    return None if best is None else max(best,0)
own=set()
import os
for f in glob.glob(C+'/**/*.class',recursive=True):
    t=subprocess.run(['javap','-v','-p',f],capture_output=True,text=True).stdout
    n=re.search(r'this_class: #\d+\s+// (\S+)',t).group(1); sup=re.search(r'super_class: #\d+\s+// (\S+)',t).group(1)
    h=re.search(r'^(?:.*?)(?:class|interface) .*?(?: implements (.*)|extends (.*))?$',t,re.M)
    line=[l for l in t.splitlines() if re.match(r'^(public |final |abstract |static )*(class|interface|enum) ',l)][0]
    line=re.sub(r'<[^<>]*>','',re.sub(r'<[^<>]*>','',line))
    ifs=re.search(r'implements (.*)',line); ifs=[x.strip().replace('.','/') for x in ifs.group(1).split(',')] if ifs else []
    ms={}
    for m,d in re.findall(r'^  \S.*?([\w<>$]+)\(.*\n    descriptor: (\S+)',t,re.M): ms[m+d]=1
    api[n]=(1,[sup]+ifs,ms); own.add(n)
out={}
for f in sorted(glob.glob(C+'/**/*.class',recursive=True)):
    t=subprocess.run(['javap','-v','-p',f],capture_output=True,text=True).stdout
    me=f.split('/')[-1][:-6]
    for k,cl in re.findall(r'= (Class)\s+(\S+)',t):
        if cl in api and api[cl][0]>MIN: out.setdefault((api[cl][0],cl),set()).add(me)
    for k,cl,n,d in re.findall(r'= (Methodref|InterfaceMethodref|Fieldref)\s+\S+\s+// ([^.\s]+)\.("?[^:\s]+"?):(\S+)',t):
        n=n.strip('"'); key=n if k=='Fieldref' else n+d
        r=find(cl,key)
        if r and r>MIN: out.setdefault((r,cl+'.'+key),set()).add(me)
for k,v in sorted(out.items()): print(k[0],k[1],'<-',', '.join(sorted(v)))
