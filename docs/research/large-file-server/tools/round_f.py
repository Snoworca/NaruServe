# usage: round_f.py <loop-f output> <round> <fixApplied 0/1> [--dry]   Records one loop F round.
import sys; sys.path.insert(0,__file__.rsplit('/',1)[0]); from common import *
f=sys.argv[1]; rd=int(sys.argv[2]); fix=sys.argv[3]=="1"; d=json.load(open(f)); rows=[]
for r in d['rows']:
  k=bool(r.get('kept')); row={"id":r['id'],"verdict":"fail" if k else "pass","kept":k,"verifier":d['verifier']}
  if k: row["evidence"]=(r.get('evidence') or '')[:500]
  rows.append(row)
p={"loop":"F","scope":"run","roundIndex":rd,"mode":"normal","cap":20,"streakBefore":0,"frozenDenominator":len(rows),"verifiers":[d['verifier']],"rows":rows,"fixAppliedThisRound":fix,"regression":{"failingTests":[],"baselineFailingTests":[],"exitCode":0},"residual":[]}
a=["speckiwi","orchestrate","round","record","--run-id",R,"--payload",json.dumps(p),"--proof",json.dumps({"kind":"digest","ref":f"{f}@sha256:{sha(f)}"}),"--json"]
print(sh(*(a+(["--dry-run"] if "--dry" in sys.argv else [])),check=False)[:900])
