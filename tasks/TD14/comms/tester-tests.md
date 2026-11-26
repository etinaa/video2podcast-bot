# TD14 Tester — Step 2

## Implementation

- `EgressGuardIT`: internal/mixed DNS pre-checks; real 302 redirect rejection in metadata and download; public-to-internal rebinding and reverse ordering; blocked CDN requests across exit 0/1 and runner TIMEOUT/FAILED; direct-client partial cleanup; checked-address pinning; ordinary unblocked runner/DNS failures; successful summary and security arguments.
- `EgressProtocolIT`: unchanged HTTP body and CONNECT tunnel payload, removal of proxy credentials before forwarding, 407 before DNS for missing/wrong/revoked credentials, all-answer checks before connection, lease socket cleanup, and unavailable proxy without starting yt-dlp.
- `EgressWorld` / `EgressHttp`: controlled DNS sequences, recorded connect destinations, local-only upstream mapping, proxy-aware fake process and a bounded raw HTTP client.
- Existing `MediaAssertionSteps` now requires the original format preference with the approved TD14 protocol filter on each alternative; the T8 feature text is unchanged.
- Existing `PipelineWorld`, `TranscriptWorld`, and `AudioSupport` fixtures now keep production proxy arguments and map checked fixture addresses to the local media server through the approved resolver/connector seams. Their real yt-dlp calls no longer replace the guard with an unfiltered fixture proxy.

No production code, unit tests, Gherkin, POM, index or branch changes by Tester.

## Verification so far

1. First test-compile failed on missing HostResolver/UpstreamConnector before implementation (expected contract-first red). A fixture forward-reference error was fixed locally.
2. While Developer adapted YtDlpClient constructors, a subsequent compile failed in src/test constructor callers. Tester did not edit those files.
3. Compilation later succeeded. A standalone Failsafe invocation found no matching IT classes after shared test-output changes during Developer unit runs; it did not execute the new tests. Runtime verification must include test-compile in an exclusive Maven window.
4. The initial restricted Spotless invocations returned success but selected no files: this plugin matches absolute-path regular expressions. Full verification exposed the missed formatting. Corrected to `-DspotlessFiles=.*/src/it/java/com/video2podcast/functional/(Egress.*|PipelineWorld|TranscriptWorld|AudioSupport)[.]java`; Spotless reported 7 selected files and formatted the 4 dirty files. git diff --check passes.
5. Focused runtime verification in isolated snapshot `/tmp/td14-tester-fb52rgb8` passed: EgressGuardIT 30 cases; EgressProtocolIT 10 cases; zero failures, errors or skips. Command included test-compile then the two focused Failsafe goals. Reports and output copied to `target/td14-focused-snapshot/`.
6. Developer confirmed its Maven runs were stopped and promised to hold further runs. A separately observed verify process was allowed to finish; elevated `pgrep -fl 'Launcher verify'` then returned no matches. Orchestrator notified of the exclusive Tester window.
7. Required exact full command is running from repository root: `JAVA_HOME="$HOME/.sdkman/candidates/java/current" ./mvnw verify > target/tester-verify.log 2>&1`. First full run: all 1142 units and 40 new TD14 cases passed, but Cucumber discovery rejected EgressWorld inheriting hooks from PipelineWorld, and Spotless found formatting differences. Preserved log: `target/td14-first-verify.log`. Fixed EgressWorld to compose PipelineWorld via the ProcessRunner seam, so Cucumber no longer sees an inherited hook class. Exact full command started again after fixes; final result pending.

## Validation boundaries

The proxy-aware fake proves the application's policy, error mapping and real proxy socket behavior; it does not execute yt-dlp's real format selector. Existing public fixture ITs retain real yt-dlp execution through the proxy. The documented real-selector/non-HTTP and real YouTube/T17 checks remain separate acceptance evidence.

## Second full run and final compatibility fix

Second full run (log archived as `target/td14-second-verify.log`): 1142 unit tests passed, both new TD14 suites passed all 40 cases, 478 of 479 existing Cucumber scenarios passed. The sole failing scenario was T8's exact assertion of the previous unfiltered `-f` value. Updated the Tester-owned `MediaAssertionSteps.formatSelector` to require every original preference alternative plus the approved protocol allow-list. This strengthens the assertion for TD14 while retaining the original preference order; no Gherkin changed. Spotless, coverage checks, SpotBugs and PMD all passed in that run.

Formatted all 8 affected IT files with the absolute-path regex (including MediaAssertionSteps), then started the required exact full verify command again. Final result pending.

## Final result — Step 2 complete

The required exact full command finished with **BUILD SUCCESS** on 2026-11-26 at 18:27:42 +02:00 (10 min 15 s). Final evidence: `target/tester-verify.log`, `target/surefire-reports/`, `target/failsafe-reports/`, and `target/site/jacoco/`.

- New TD14 tests: EgressGuardIT **30 passed**; EgressProtocolIT **10 passed**; zero failures/errors/skips in either suite.
- Unit tests: **1142 passed**, no failures/errors/skips.
- Failsafe: **574 reported**, no failures/errors; **5 existing @manual_media cases excluded** by the existing Cucumber tag filter (unchanged by Tester).
- Cucumber: **479 scenarios passed**, **7655 steps passed**.
- Spotless, JaCoCo thresholds, SpotBugs and PMD passed. Unit coverage: **98.07% lines**, **92.94% branches**.
- `git diff --check` passed for Tester's files. No skipped/deleted tests, threshold changes or suppressions were introduced by Tester.

The full-run failures found during integration were fixed entirely in Tester-owned code: Cucumber fixture inheritance replaced by composition, absolute-path Spotless filtering corrected, and the legacy selector assertion updated for the approved TD14 protocol restriction. There are no remaining functional failures or missing-code failures.

Developer and orchestrator are being notified that the Maven window is released. Tester has not changed production code, unit tests, Gherkin or the POM and has not staged or committed anything. Step 3 (verification after the Developer's commit) awaits the orchestrator's instruction. Real YouTube/T17 smoke and real-selector/non-HTTP manual validation remain separate task acceptance evidence; this report does not claim to have run them.
