import glob,re
t=f=s=0; bad=[]
for d in glob.glob("build/test-results/*/")+glob.glob("*/build/test-results/*/"):
    for x in glob.glob(d+"TEST-*.xml"):
        h=re.search(r"<testsuite [^>]*>",open(x,errors="replace").read()).group(0)
        g=lambda k:int(re.search(k+r'="(\d+)"',h).group(1))
        t+=g("tests"); s+=g("skipped"); n=g("failures")+g("errors"); f+=n
        if n: bad.append(x)
print("tests",t,"failures",f,"skipped",s,bad)
