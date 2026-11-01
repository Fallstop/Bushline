# Download core sloop ledger

Scope: shared and Android `download` packages, their tests and download-core.md. Scheduler, foreground-service integration, UI and production hosting are subsequent sections.

## Validation

Implementation ran the shared JVM and Android unit test targets successfully. Parent inspected the XML results: 22 shared tests and 39 Android tests, zero failures or errors. These include 31 new download-core tests. Physical storage failure, device power-loss behavior and cold offline renderer integration remain separate validation gates.

## Round 1 — GPT-6.1 Sol High

LGTM. Reviewer checked resume validation, crash ordering, deduplication, atomic activation, reader leases and deletion, accounting, and Android API compatibility. No builds were run during review to avoid concurrent Kotlin cache collisions with the native foundation build.

Loop stopped after one round. Fixes: none. Declined: none. Deferred findings: none. Code will be committed with its reviewed native foundation dependencies.
