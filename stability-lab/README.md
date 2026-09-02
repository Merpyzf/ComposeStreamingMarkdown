# Stability Lab

`stability-lab` is a JVM-only, deterministic replay tool for Markdown parser and streaming invariants. It is not packaged into the Android library or Sample.

The accepted corpus contains versioned, human-reviewed fixtures. Every seed expands to 50 reproducible replay plans covering transport, cadence, Unicode boundaries, structure mutation, lifecycle events and safety limits. The module has no network client, remote generation command or credential input.

## Commands

```bash
./gradlew :stability-lab:run --args="validate"
./gradlew :stability-lab:run --args="mutate"
./gradlew :stability-lab:verifyQuick
./gradlew :stability-lab:run --args="minimize --case <case-id>"
./gradlew :stability-lab:run --args="promote --case <case-id>"
```

`verifyQuick` runs the committed 20-seed corpus as 1,000 isolated cases with a 256MiB worker heap. Failures are replayable and can be minimized before a reviewed regression is promoted into the accepted corpus.

The current evidence and remaining release matrix are documented in [`deterministic-markdown-stability-hardening.md`](../docs/migration/reports/deterministic-markdown-stability-hardening.md).
