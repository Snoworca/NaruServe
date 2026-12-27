import json,re,subprocess,sys
rng=sys.argv[1:3]; inv=json.load(open(sys.argv[3])); den=dict((l.split()[0],int(l.split()[1])) for l in open(sys.argv[4]))
ok=True
for f,n in den.items():
    d=subprocess.run(["git","diff","-U0",*rng,"--",f],capture_output=True,text=True).stdout
    hs={}; cur=None
    for l in d.split("\n"):
        if l.startswith("@@"): cur=[]; hs[len(hs)]=cur; continue
        if cur is not None and l[:1] in "+-" and l.strip() and l[1:].strip(): cur.append(l[1:].strip())
    hunks=[list(x) for x in {tuple(h):0 for h in hs.values() if h}]
    row=[r for r in inv["coverage_rows"] if r["file"]==f]
    if len(row)!=1: print("ROW",f); ok=False; continue
    a=row[0]["anchors"]; norm=[re.sub(r"^[+-]","",x.strip()).strip() for x in a]
    def m(x,n_,h): return any(n_==l or x.strip()==l or (re.fullmatch(r"\w+",n_) and re.search(r"(?<!\w)"+re.escape(n_)+r"(?!\w)",l)) for l in h)
    adj=[[j for j,h in enumerate(hunks) if m(x,y,h)] for x,y in zip(a,norm)]
    match={}
    def aug(i,s):
        for j in adj[i]:
            if j in s: continue
            s.add(j)
            if j not in match or aug(match[j],s): match[j]=i; return True
        return False
    c=sum(aug(i,set()) for i in range(len(a)))
    good=len(a)==n==len(hunks)==c and len(set(norm))==len(norm)
    print(f,n,len(hunks),len(a),c,"ok" if good else "BAD",[x for x,k in zip(a,adj) if not k]); ok&=good
print("COVERAGE","PASS" if ok else "FAIL")
