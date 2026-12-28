"""Append one intent or result line to the run journal through speckiwi.

jot.py intent <verb> <file>            inputs_digest = sha256 of the file
jot.py result <verb> <file> [json]     proof = digest of the file; json = extra fields
"""
import hashlib, json, subprocess, sys
RUN = "2026-12-27.NaruServe.large-file-server"

def main():
    event, verb, path = sys.argv[1:4]
    digest = "sha256:" + hashlib.sha256(open(path, "rb").read()).hexdigest()
    line = {"schema_version": "2.0.0", "run_id": RUN, "engine": "kiwi-orchestrator", "event": event, "verb": verb}
    if event == "intent":
        line["inputs_digest"] = digest
    else:
        line["proof"] = {"kind": "digest", "ref": path + "@" + digest}
    if len(sys.argv) > 4:
        line.update(json.loads(sys.argv[4]))
    r = subprocess.run(["speckiwi", "orchestrate", "journal", "append", "--run-id", RUN,
                        "--payload", json.dumps(line, ensure_ascii=False), "--json"], capture_output=True, text=True)
    print(verb, event, r.returncode, (r.stdout + r.stderr)[:300] if r.returncode else "ok")
    sys.exit(r.returncode)

main()
