# TD16 tester — Step 1 design review

Reviewed tester/common role rules, SPEC.md, tasks/plan.md, TD16 brief and backlog acceptance, requirements R1–R8, research, components, data-flow, flows F1–F10, api.md, existing question resolution, and TD16/T13/T14 feature changes against the current integration harness.

The contracts support observable tests through real Spring wiring, sequential Telegram updates, independently held Telegram/Whisper HTTP responses, process-boundary fixtures, persisted job.json and scheduled retention. No production-only test API is required. Existing TranscriptWorld parallel per-update dispatch must not be reused for responsiveness proof: enqueue through the normal single-thread consumer/list entry point. Capture edit request arrival separately from completion, and wait for completion before interpreting the displayed keyboard. For cleanup during a held edit, trigger/observe the registered scheduled pass asynchronously so the test can observe deletion and then release the HTTP barrier. A crash-restart case needs a disposable application process rather than orderly context.close(), which drains the delivery executor.

Developer unit-test obligations remain executor FIFO/configuration/lifecycle/rejection, stale nonterminal fallback after removal, current-record reads under edit ordering, load failures, and persistence failure after successful upload. Functional scenarios cover external delivery behavior. Synchronous tap-time keyboard waits and lock striping are explicitly documented limits; the held-upload responsiveness tests must leave edit/answer endpoints responsive.

Open: Q-tester-1 requests the R3 scenario with both delivery slots occupied; the current one-held-upload video case cannot exclude accidental sharing of a two-thread pool. No other blocking contract/scenario question found. Approval pending that answer/update. No tests written and no implementation build run in Step 1.

## Review closure — 2026-11-28

Reviewed A: Q-tester-1 and the added @R1 @R3 scenario `A new video publishes at position one while both delivery slots are occupied`. It holds both upload responses, establishes an empty video queue, asserts acknowledgement position 1 and summary publication before either release, and explicitly verifies both uploads remain held afterward. This closes the coverage gap. The scenario is testable through the existing contracts and boundary fixtures. No open tester design questions remain; design approved. Scoped git diff --check passed. No tests written or implementation build run; Step 2 awaits the orchestrator.

## Approval renewed after reset — 2026-11-28

Rechecked the final TD16 feature, requirements.md and research.md after the approval reset. The both-slots-held scenario and its queue position 1, acknowledgement, summary and responses-still-held assertions consistently close Q-tester-1; the requirements and research reflect the same scope and 38-case analyst validation. No open tester design questions. Renewed approval below the reset marker. Scoped git diff --check passed; no tests written or run.

## Step 2 in progress

Added TD16 Cucumber boundary fixtures/steps. Responsiveness uses the library's list-based single-thread consumer, with a following /whoami marker on the same stream to prove that handling advanced before an upload is released. Uploads are independently gated by method/chat. A disposable child JVM supports actual queued-intent loss without orderly executor draining. Shared retained-file fixtures are being adapted for asynchronous transcript completion and the updated T13/T14 occupied-delivery steps. Maven slots are coordinated through comms/maven-slots.md; no tester Maven run yet.

Validation checkpoint: scoped Spotless apply and Maven test-compile pass. A sandbox Cucumber check hit the documented local-port restriction (WireMock bind: Operation not permitted), so it provides no scenario evidence. Full verification is running outside the sandbox with the exact pre-approved tester command. The first run uses the compiled fixture version before removal of the obsolete pending-update-future assertion; that assertion has been corrected in source to observe the held HTTP boundary instead. Final evidence will distinguish this intermediate run from the final one.

Focused TD16 run 1: 38 cases executed, 34 passed, 3 assertion failures and 1 timeout; no undefined or ambiguous steps. All four failures localize to tester synchronization/selection: the first document hold assertion checked receipt before the delivery worker reached HTTP, two post-recovery audio checks asserted before asynchronous upload receipt, and the crash recovery keyboard assertion selected the last edit across all recovered jobs instead of message 701. Corrected these boundaries in source; awaiting the explicitly reserved Maven window before revalidation. The scheduler-barrier teardown correction reduced the focused run to 58.754 s (including the 30 s failed keyboard assertion). Initial full run was interrupted after units/standalone ITs and substantial inherited Cucumber execution because the fixture scheduler's shutdown barrier added 30 s per longer scenario; preserved as target/td16-tester-intermediate-verify.log. No production failure is established by these intermediate results.

Focused TD16 run 2: all 38 TD16 cases passed in 25.896 s, with no undefined/ambiguous steps and no failures/errors. Failsafe reports 522 discovered cases with 484 excluded by the deliberate @TD16 filter; this is focused evidence, not the full regression gate. Passed XML preserved at target/td16-tester-focused-passed.xml. Scoped formatting and test compilation passed immediately beforehand. Starting the exact pre-approved full verify next; no production fix was required for the focused failures.

Full regression run: one tester failure in inherited T12 `A missing summary message id does not prevent transcript delivery`. TranscriptWorld.awaitTranscript waited for two keyboard edits after a successful upload because JobStore omits null summaryMessageId on save, yielding a missing JSON node rather than a null node. Changed the guard to hasNonNull("summaryMessageId"), so both absent/null ids suppress only the edit expectation. All TD16 cases passed in this full run; no production failure identified. Five @manual_media scenarios were excluded by the repository's existing cucumber.filter.tags configuration, not by this change. Preserved failed full log/XML at target/td16-tester-full-null-summary-failure.{log,xml}. Scoped formatting/compile and a focused T12+TD16 rerun precede the final full verification.

Focused retained-delivery rerun: all 84 T12+TD16 cases passed (46 T12, 38 TD16) in 29.085 s; no failures/errors. The other 438 discovered cases were deliberately excluded by the focused expression, not disabled in source. XML preserved at target/td16-tester-retained-focused-passed.xml. Maven handed directly to developer for review-fix verification per orchestrator; final full verification waits for the developer's explicit release.

## Step 2 complete — 2026-11-28

Implemented all 38 TD16 acceptance cases through DeliveryConcurrencySteps/DeliveryConcurrencySupport and the disposable DeliveryCrashApplication child JVM. Shared T12–T14 fixtures now await asynchronous transcript delivery, use occupied delivery slots for the changed audio queue scenarios, support normal single-thread update consumption and per-job keyboard observations, and shut down fixture scheduler barriers before context teardown. Tests use local WireMock endpoints, disk records and process-boundary fixtures; the crash case kills its own child JVM without draining accepted deliveries. Production code and features remain owned by their respective roles; no index/branch/commit operation was performed.

Final verification ran after the developer's explicit Maven release for review-fix checks, with the exact approved command:
`JAVA_HOME="$HOME/.sdkman/candidates/java/current" ./mvnw verify > target/tester-verify.log 2>&1`

Result: BUILD SUCCESS in 09:32 min. 1,203 unit tests passed, with zero skipped. Failsafe discovered 612 integration/scenario cases: 607 passed, zero failures/errors, and the five existing @manual_media cases were excluded by the checked-in filter. Cucumber accounted for 522 discovered cases; all 38 TD16 cases passed with zero skipped. Scoped spotless:apply, the full Spotless check, JaCoCo line/branch gates, SpotBugs and PMD all passed. Final src/it whitespace check passed. No failures remain, including missing-implementation failures.

Evidence: target/tester-verify.log, target/td16-tester-final-cucumber.xml, target/td16-tester-focused-passed.xml, target/td16-tester-retained-focused-passed.xml. The intermediate failed/aborted logs are explicitly identified above and are not final passing evidence.

Maven released to developer/orchestrator. Tests are ready for review; Step 3 awaits the orchestrator's instruction after the code commit.

STATUS: DONE

## Test review round 1 fixes — in progress

- reviewer-codex Important (inherited T13 SENDING race): tester-side transcript observation now awaits the HTTP response and durable transcript completion. Q-tester-2 requests Analyst-owned feature changes to hold the audio upload explicitly through the SENDING and sibling observations, release that upload, then await audio completion independently of the held video.
- reviewer-claude negative observations: fixed; recovery/message/upload absence checks now use remainsAbsent, including process absence in the crash-recovery window. Existing already-windowed callers use immediate helper assertions to avoid nesting observation windows.
- reviewer-claude cross-thread reject setting: fixed; rejectNextEditMessage is volatile (heldEditIndex also volatile).
- reviewer-claude held-edit index: fixed; the captured arrival count filters the held message id, matching the later assertion.
- reviewer-claude missing audio fixture diagnostic: fixed; TD16 model-success setup asserts the audio fixture exists before dereferencing it.

Maven has not been started: pgrep outside the sandbox confirmed the orchestrator's existing full run is active. Source-only changes continue while waiting for that run and the Analyst's feature update.

## Test review round 1 fixes — complete — 2026-11-28

- reviewer-codex Important (T13 audio SENDING relied on video queue): fixed. The analyst's revised scenario explicitly holds the audio HTTP response through upload receipt, transcript completion, transcript SENT and keyboard observations; it asserts AUDIO remains SENDING/null sentAt, releases the upload and observes successful sendAudio before releasing Whisper. Tester-side transcript assertions now await both successful HTTP response and persisted completion. The revised scenario passed in the full Cucumber run (1.702 s; listed in `target/failsafe-reports/TEST-com.video2podcast.functional.CucumberIT.xml`).
- reviewer-claude negative assertions: fixed. `DeliveryConcurrencySteps` absence assertions use a remainsAbsent observation window, with immediate helpers for already-windowed checks.
- reviewer-claude cross-thread reject setting: fixed; `rejectNextEditMessage` is volatile.
- reviewer-claude held-edit request index: fixed; the captured count is scoped to the held message, matching the later comparison.
- reviewer-claude audio fixture diagnostic: fixed; setup asserts the TD16 audio fixture is initialized before dereferencing it.

Scoped Spotless applied to `src/it/java`; BUILD SUCCESS. Full verification ran with the exact required command:
`JAVA_HOME="$HOME/.sdkman/candidates/java/current" ./mvnw verify > target/tester-verify.log 2>&1`

Result: BUILD SUCCESS in 09:42 min. All 1,203 unit tests passed. Failsafe discovered 612 tests: 607 passed, zero failures/errors, and the same five existing `@manual_media` cases were skipped by the repository's configured filter. Cucumber discovered 522 cases: 517 passed, zero failures/errors, five skipped by that filter. The revised T13 scenario and all 38 TD16 cases passed. Spotless check, JaCoCo coverage gates, SpotBugs, and PMD passed. Evidence: `target/tester-verify.log`, `target/failsafe-reports/TEST-com.video2podcast.functional.CucumberIT.xml`, and `target/td16-tester-review-format.log`.

Maven released to the orchestrator. Review fixes are ready for the next test review; no reviewer approval is claimed.

STATUS: DONE
