# Prototype review ledger

Scope: three self-contained simulated interaction prototypes before native implementation. Generated HTML bundles are build artifacts; maintained source files stay under 400 lines. Real navigation, map services, durable downloads and battery measurements are outside this section.

## Concept 03 — Fieldbook

Independent parent smoke run: passed at 360 px, including map layers, route plotting, download pause/resume/completion, storage delete/update, follow/arrival, GNSS and keyboard tabs. No console errors or external network requests.

### Sloop round 1 — GPT-6.1 Sol, High

All four findings accepted for local fixes. No external contracts, dependencies or deployable services change.

| Finding | Judgment | Status |
| --- | --- | --- |
| P2: corridor width can change during a job, so stored pack label disagrees with captured cells/bytes | Correct and reachable through the slider; coverage honesty is in scope. Locking configuration and/or capturing job metadata is proportionate and preserves semantics. | Accepted; fix pending |
| P2: route IDs reuse list length after deletion, allowing deletion of the wrong route | Correct and reachable by save/save/delete/save. Unique session identifiers are local and low risk. | Accepted; fix pending |
| P2: repaint after arrival replaces arrival actions with the moving-state alert | Correct and reachable through orientation control. Preserving terminal state in rendering is in scope and local. | Accepted; fix pending |
| P3: calibration timeout mutates a cleared or replacement follow session | Correct and reachable through calibrate/end/restart. Timer cancellation and session identity checks are local lifecycle fixes. | Accepted; fix pending |

Declined: none. Deferred: none. Review loop remains open.
