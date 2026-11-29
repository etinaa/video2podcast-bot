# TD17 tester — step 2 complete

## Result

The final role-approved full verification command completed with **BUILD SUCCESS** (2026-11-29, 7m55s):

```sh
JAVA_HOME="$HOME/.sdkman/candidates/java/current" ./mvnw verify > target/tester-verify.log 2>&1
```

- Unit tests: **1206**, zero failures/errors/skips.
- Cucumber: **563 automated scenarios / 9098 steps passed**, including every **48 TD17** case.
- Failsafe aggregate: **658 test cases**, zero failures/errors, five existing `@manual_media` exclusions from src/it/resources/junit-platform.properties. Those exclusions predate TD17 and are unchanged.
- Unit coverage: **98.17% lines (3053 covered / 57 missed)**; **92.96% branches (1333 covered / 101 missed)**. Both independent 90% gates pass.
- Spotless, PMD and SpotBugs pass (zero BugInstances); scoped tester formatting and git diff --check pass.
- No failures remain attributed to missing code. No open tester questions.

The focused runtime check also passed: MetadataProjectionIT **2/2** and TD17 **48 scenarios / 617 steps**, in target/td17-focused.log. That explicitly filtered run was used during development; the final regression result above uses the repository's full configured suite.

## Changes for review

New tester-owned files in src/it/java/com/video2podcast/functional/:

- **BoundedDownloadSteps.java**: step definitions for single-run acquisition, duration/size boundaries, final-size race, safe terminal failure, cleanup, unrelated-job isolation and worker recovery.
- **BoundedDownloadSupport.java**: deterministic fake-process growth/final-size/refusal arrangements, durable snapshots and deferred scheduler control.
- **BoundedMediaServer.java**: loopback streaming upstream reached through the real guarded proxy with injected fixture DNS/connector. WireMock serves the metadata page; local native HTTP, finite HLS and static DASH fixtures deliver media bytes and hold the unfinished response. Server diagnostics record requests/bytes and whether release happened.

Adapted existing harness/steps: PipelineWorld, PipelineSetupSteps, PipelineAssertionSteps, MediaAssertionSteps, FailureModeSteps, EgressWorld, AudioSupport, RetentionSupport, DeliveryConcurrencySupport and TranscriptWorld. They now use the three-argument watchdog process seam and tagged single-run metadata; existing shared step phrases are reused. A scenario environment property source supplies the stale METADATA_TIMEOUT value.

Adapted existing integration tests: MetadataProjectionIT, EgressGuardIT and ScenarioFixtureIT. Playlist rejection now proves one acquisition plus no media GET; proxy and pipeline assertions follow the single-run contract. Existing Whisper retry assertions still require two attempts.

Tester changed no production code, unit tests, feature files, dependencies, coverage thresholds, index or branch. The orchestrator owns commits.

## Runtime evidence and corrections

- Real XSPF regression exposed missing pre_process metadata on an early playlist filter skip. Q-tester-4 led the architect/developer to add the same-run `playlist:v2p-playlist` marker. Re-reviewed api.md/D21 and renewed approval. Existing real playlist test passes with the fix.
- Q-tester-5 exposed an analyst diagnostic fixture containing a legacy private marker in a path. Analyst corrected the generic fixture to /tmp/secret and added raw-stderr privacy assertions; the existing classifier contract remains unchanged. Re-reviewed the revised feature and renewed approval after its reset.
- Corrected tester fixtures to expose JSON-LD encodingFormat, allowing pre-download eligibility assertions without an extractor payload probe. Held responses send a 4 MiB prefix so yt-dlp's buffered reads place bytes above the 1 MiB disk limit before the remainder is held. No no-payload or cancellation assertion was relaxed.
- Restored the shared Whisper "exactly twice" assertion after an invocation migration edit accidentally changed it to one. All T9/T19 regressions now pass.
- Earlier overlapping builds lost test class files; subsequent builds were serialized. The known TD20 Ollama timeout-fixture flake occurred in an intermediate unit run but passed in the final full run without skipping or changing it.

All four real unknown-size transports (audio HTTP, combined MP4 HTTP, HLS and DASH), plus underestimated HLS, prove refusal/cleanup and observed downloader-tree exit while the remaining response is still held, before the download deadline. Exact/under-size successes, known-size refusal before payload bytes, retained messages, no deferred retry, preserved unrelated files and the following successful job all pass.

Representative focused diagnostics (under target; not committed assets):

- HTTP audio: target/pipeline-it-8253014438881574251/bounded-upstream.log
- Combined MP4: target/pipeline-it-17270798760974177238/bounded-upstream.log
- HLS: target/pipeline-it-8878907123276840024/bounded-upstream.log
- DASH: target/pipeline-it-5899606933409109950/bounded-upstream.log
- Underestimated HLS: target/pipeline-it-5649652607177183430/bounded-upstream.log

Each records 4,194,304 bytes sent, held=true, released=false and no fixture failure. Final suite reports and logs are in target/failsafe-reports, target/surefire-reports and target/tester-verify.log.

Intermediate evidence is preserved in target/td17-verify-concurrent-build.log, td17-verify-step-binding-errors.log, td17-verify-ollama-flake.log and td17-verify-runtime-first.log. These are superseded by the final successful verification.

STATUS: DONE
