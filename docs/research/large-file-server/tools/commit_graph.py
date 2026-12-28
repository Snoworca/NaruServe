# usage: commit_graph.py "<subject>" <pathspec>...   commits run artifacts and journals the commit with the current graph digest
import sys; sys.path.insert(0,__file__.rsplit('/',1)[0]); from common import *
gd=sha(G); app({"event":"intent","verb":"commit-run-artifacts","inputs_digest":"sha256:"+gd})
c=commit(sys.argv[1],[("Orch-Run",R),("Orch-Verb","commit-run-artifacts")],sys.argv[2:])
app({"event":"result","verb":"commit-run-artifacts","proof":{"kind":"git-trailer","ref":f"{c} Orch-Run={R} Orch-Verb=commit-run-artifacts"},"outputs":{"commit":c},"graph":{"path":G,"digest":gd}})
print(c)
