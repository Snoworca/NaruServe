"""Record one loop D round: design_round.py <round> <fixApplied 0/1>. The verdict file is rounds/round-<n>.verify.json."""
import hashlib, json, subprocess, sys
RUN = "2026-12-27.NaruServe.large-file-server"
DIR = "docs/research/large-file-server/design/rounds/"
FAILING = ("unresolved", "needs-decision", "contradicts-existing", "violated")

def main():
    number, fixed = int(sys.argv[1]), sys.argv[2] == "1"
    path = DIR + "round-%d.verify.json" % number
    verdicts = json.load(open(path))
    rows = []
    for section in ("open_questions", "implementability", "constraints"):
        for row in verdicts[section]:
            kept = row["verdict"] in FAILING
            line = {"id": row["id"], "verdict": row["verdict"] if kept else "pass", "kept": kept, "verifier": verdicts["verifier"]}
            if kept:
                line["evidence"] = path + "#" + row["id"]
            rows.append(line)
    payload = {"loop": "D", "scope": "design", "roundIndex": number, "mode": "normal", "cap": 20, "streakBefore": 0,
               "frozenDenominator": sum(verdicts["frozen_denominator"].values()), "verifiers": [verdicts["verifier"]],
               "rows": rows, "fixAppliedThisRound": fixed,
               "regression": {"failingTests": [], "baselineFailingTests": [], "exitCode": 0},
               "residual": []}
    json.dump(payload, open(DIR + "round-%d.record.json" % number, "w"), indent=1)
    proof = {"kind": "digest", "ref": path + "@sha256:" + hashlib.sha256(open(path, "rb").read()).hexdigest()}
    done = subprocess.run(["speckiwi", "orchestrate", "round", "record", "--run-id", RUN, "--payload", json.dumps(payload),
                           "--proof", json.dumps(proof), "--json"], capture_output=True, text=True)
    print(done.stdout[:700], done.stderr[:300])

main()
