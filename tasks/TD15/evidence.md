# TD15 evidence

Collected by the Developer and the orchestrator on 2026-11-26, code commit `c694a6a`.

| Command | Result |
|---|---|
| `./mvnw spotless:check` | passes |
| `./mvnw verify -Dno-it` | BUILD SUCCESS, 1175 unit tests, 0 failures; JaCoCo, SpotBugs, PMD pass |
| `./mvnw verify -Pmutation -Dno-it` | BUILD SUCCESS; 1493 mutations, 1368 killed (92%), test strength 93%, line coverage of mutated classes 97% |

Review: dev round 1, both reviewers `VERDICT: APPROVED` (`review/dev-r1-reviewer-*.md`).

Notes from the review:
- The test examples use `Downloading player` instead of the real `Downloading webpage`. Masking keeps `webpage` (checked by reviewer-codex in JShell: `[youtube] <id>: Downloading webpage`). The swap avoids the existing `StderrClassifier` behaviour: its bare `age` marker, accepted by the owner earlier, also matches `webpage`, so a stderr with that line is classified `PRIVATE`. Not changed by TD15.
- Suggestions not taken (non-blocking): `TAGGED_ID` also masks non-ID words after other tags (`[ExtractAudio] Destination:`), which over-masks but leaks nothing and does not occur with the current arguments; rename `maskNeverShortensTheLimitsOfTheConstants`; pin a real `Downloading webpage` line in `LogMaskTest`.
