# TD22 evidence

Technical task: the Developer collected these results; the orchestrator recorded them.

| Check | Command | Result |
|---|---|---|
| Unit tests | `./mvnw test` | 1223 tests, 0 failures (developer) |
| Quality gates | `./mvnw spotless:check && ./mvnw verify -Dno-it` | BUILD SUCCESS: JaCoCo 90% gates met, SpotBugs and PMD clean (developer; repeated by the orchestrator before review and before commit: 1223 tests, BUILD SUCCESS) |
| Mutation | `./mvnw verify -Pmutation -Dno-it` | BUILD SUCCESS, 85% gate held. One surviving mutant in new code: `PipelineService` retry log text (`i + 1`), log only, accepted by both reviewers |
| Full suite | `./mvnw verify` | BUILD SUCCESS (developer): 1223 unit, 563 scenarios passed, Failsafe 658 with 5 `@manual_media` skipped |

New unit tests: `StderrClassifierTest` (bot-check text with `'` and `’`, bot check wins over "sign in", `/private/...` and `C:\private\...` are not PRIVATE, "Private video" is), `JobFailureTest` (`BOT_CHECK`, `isDeferrable`), `AppPropertiesTest` (default pauses, empty list, negative rejected), `PipelineServiceTest` (success after two refusals, all refused, no pauses, another kind mid-retry, interrupt during a pause, the real-sleep constructor), `UrlMessageHandlerTest` (parked with the bot-check text), `DeferredJobRunnerTest` (counted as an outage, give-up message).

Changed existing test: `YtDlpClientTest.aMarkerInsideALinkStillClassifiesButIsNotLogged` used `private-videos` inside a URL as its marker; a word inside a path is no longer PRIVATE, so it now uses `members-only-videos`.

Accepted deviation: the bot-check pattern `confirm you.{1,3}re not a bot` (as in api.md) also matches "confirm you are not a bot"; yt-dlp's text always uses the apostrophe form (reviewer-claude: suggestion, no change).

Review: dev round 1, reviewer-claude and reviewer-codex `VERDICT: APPROVED`, no Critical or Important findings.
