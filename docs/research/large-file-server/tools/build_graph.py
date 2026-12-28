#!/usr/bin/env python3
"""Builds waves/waves.json for the run: coherent nodes per issue, edges from the depends_on rows of the SRS. argv: full SRS list JSON."""
import json, sys
RUN = '2026-12-27.NaruServe.large-file-server'; W = 'docs/research/large-file-server/waves/'
N = [
 ('Build: tinyhttpd-core as api, longRunningTest task', [67, 70], ['CON-BUILD-022', 'CON-BUILD-023'], []),
 ('Precondition evaluator and req.checkPreconditions', [72], ['FR-HTTP-039', 'IR-HTTP-017'], []),
 ('Auth: extension methods, CSRF methods, basicAuth paths', [71], ['FR-AUTH-011', 'SEC-FLOW-018', 'IR-APIKEY-006', 'SEC-APIKEY-012'], []),
 ('TLS on the TinyHttpd adapter over real sockets', [67], ['IR-HTTP-015', 'FR-ENGINE-015', 'FR-ENGINE-016', 'SEC-FLOW-017'], []),
 ('Raw body, proxy and multipart maxima of 1 TiB', [68, 70], ['IR-APP-010', 'FR-HTTP-038', 'FR-PROXY-023', 'IR-MULTIPART-003'], [2]),
 ('https URL and bootstrap entry points that take an adapter', [67], ['FR-DX-015', 'FR-DX-016'], [5, 7]),
 ('ContentSource and shared Range processing', [69], ['IR-HTTP-016', 'FR-STATIC-013', 'FR-STATIC-014'], []),
 ('Auth: Basic credential, challenge and Origin rule', [71], ['SEC-APIKEY-013', 'IR-FLOW-004', 'SEC-FLOW-019'], []),
 ('Multipart parts beyond 4 GiB and failure clean-up', [70], ['FR-MULTIPART-007', 'OPS-MULTIPART-002'], []),
 ('ContentSource close rules, 412 on files, source pages', [69, 72], ['REL-STATIC-001', 'FR-STATIC-012', 'OPS-DX-013'], []),
 ('Auth: Basic beside other credentials, auth pages', [71, 67], ['SEC-FLOW-016', 'FR-FLOW-010', 'OPS-AUTH-034', 'OPS-AUTH-035'], [10]),
 ('throttle and onProgress API and coverage', [73], ['IR-HTTP-018', 'FR-HTTP-040'], [6]),
 ('Throttle accuracy, progress calls, waits and aborts', [73], ['PERF-HTTP-001', 'FR-HTTP-041', 'REL-HTTP-001'], []),
 ('Docs: TLS, limits, preconditions, throttle, progress', [67, 68, 72, 73], ['OPS-ENGINE-003', 'OPS-DX-012', 'OPS-DX-014', 'OPS-DX-015'], [9, 11]),
 ('Migration notes, servlet adapter and release readiness', [66], ['OPS-REL-018', 'OPS-REL-019'], []),
]
C = {
 1: ['The full build resolves TinyHttpd from Maven (-PtinyHttpdFromMaven=true). Narrow checkDependencyRules; do not delete a check.'],
 2: ['FileResponder already parses entity-tag lists; there must be one parser afterwards.'],
 3: ['Auth.java has 4968 lines: put new logic in new classes and give Auth only the builder method, delegating calls and the method-token correction (design D-005).'],
 4: ['Test keys are generated at test time; no key file is committed. Wait for real socket events, not for fixed sleeps.'],
 5: ['LimitedInputStream.MAX_LIMIT is shared with jsonLimit and formLimit, which keep 1 GiB. DefaultRestApp has 1484 lines (limit 1500).'],
 6: ['DefaultRestApp has 1484 lines (limit 1500): move code out rather than adding to it.'],
 7: ['Do not weaken the repeated check of a changed File and its single retry.'],
 8: ['Basic must not inherit the CSRF exemption of the API-key scheme. No test or log may hold a credential value that is not generated in the test. java.util.Base64 is absent on API 21.'],
 9: ['The test that spools more than 4 GiB is a *LongRunningTest and deletes its files in every outcome.'],
 10: ['sendBody and startBody close the input on failure and rethrow, then FileResponder closes again: close exactly once.'],
 11: ['Auth.java: delegating calls only.'],
 12: ['SSE and WebSocket are not covered by throttle or onProgress.'],
 13: ['Never wait while holding the exchange or response lock. Accuracy tests use an injected clock; at most one short real-time socket test.'],
 14: ['Korean and English pages state the same facts; every Java and Kotlin example compiles in a test.'],
 15: ['Do not change version in build.gradle, do not publish, do not write any key or credential (design D-004).'],
}
COMMON = ['Write the failing test citing `<REQ-ID> AC-<n>` before the implementation (TDD); never weaken an existing test.',
 'Build and test in Maven mode: ./gradlew -PtinyHttpdFromMaven=true build.',
 'Do not touch docs/spec, docs/sds, docs/prd or docs/research/large-file-server; SRS mutations go to the deferred queue.']
v = json.load(open(sys.argv[1])); v = v.get('value', v); R = {r['id']: r for r in (v.get('records') or v['requirements'])}
F = json.load(open(W + 'expected-files.json'))
home = {q: i + 1 for i, n in enumerate(N) for q in n[2]}
assert set(home) == set(R), set(home) ^ set(R)
paths = lambda q: [p if isinstance(p, str) else p['path'] for p in F[q]]
nodes, edges = [], {}
for i, (title, issues, reqs, after) in enumerate(N, 1):
    acs = [f"{q} {a['id']}" for q in reqs for a in R[q]['acceptanceCriteria'] if 'EXPIRED' not in a['text']]
    nodes.append({'wave': f'wave-{i}', 'title': title, 'purpose': '; '.join(f"{q} {R[q]['title']}" for q in reqs)[:300], 'acs': acs,
      'done_when': [{'id': 'DW-1', 'text': f"Every live acceptance criterion of {', '.join(reqs)} is cited by a test that was red before its implementation commit and is green now."},
                    {'id': 'DW-2', 'text': './gradlew -PtinyHttpdFromMaven=true build passes with no failing test beyond the P.4 baseline (none).'}],
      'files': sorted({p for q in reqs for p in paths(q)}),
      'description': 'Requirements: ' + '; '.join(f"{q} — {R[q]['title']}" for q in reqs), 'cautions': COMMON + C[i],
      'on_complete': [], 'github_issues': issues})
    for j in after: edges.setdefault((j, i), []).append('serialised: the nodes edit the same files')
    for q in reqs:
        for t in R[q]['traceLinks']:
            d = t['reference']
            if t['relation'] == 'depends_on' and d in home and home[d] != i: edges.setdefault((home[d], i), []).append(f'{q} depends on {d}')
bad = [e for e in edges if e[0] > e[1] and e != (7, 6)]
assert not bad, bad
json.dump({'schema_version': '2.0.0', 'run_id': RUN, 'title': 'NaruServe 0.13.0 large file server support', 'scope': {'target': '0.13.0'}, 'prd': 'docs/prd/2026-12-27.large-file-server.prd.md',
  'nodes': nodes, 'edges': [{'from': f'wave-{a}', 'to': f'wave-{b}', 'reason': '; '.join(dict.fromkeys(r))} for (a, b), r in sorted(edges.items())]}, open(W + 'waves.json', 'w'), ensure_ascii=False, indent=1)
print([len(n['acs']) for n in nodes])
