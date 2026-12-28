#!/bin/zsh
# commit_artifacts.sh "<subject>" <pathspec>...   Commits run artifacts with the run trailers and journals the commit.
set -e
R=2026-12-27.NaruServe.large-file-server; subject=$1; shift
git add -- "$@"
git commit -q -m "$subject" -m "Orch-Run: $R
Orch-Verb: commit-run-artifacts

Co-Authored-By: Claude Opus 5.6 <noreply@anthropic.com>" -- "$@"
sha=$(git rev-parse HEAD)
speckiwi orchestrate journal append --run-id $R --json --payload "{\"schema_version\":\"2.0.0\",\"run_id\":\"$R\",\"engine\":\"kiwi-orchestrator\",\"event\":\"result\",\"verb\":\"commit-run-artifacts\",\"proof\":{\"kind\":\"git-trailer\",\"ref\":\"$sha Orch-Run=$R Orch-Verb=commit-run-artifacts\"}}" >/dev/null
echo $sha
