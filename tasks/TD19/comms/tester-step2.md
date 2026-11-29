# TD19 tester Step 2 — complete

## Changes

- Added PendingAccessWorld: reuses PipelineWorld's local HTTP fixtures and real Spring application wiring with a separate scenario context, owner 101, seeded access file and controlled Clock. Captures AccessService audit events after startup logging initialization; closes context/servers and detaches the appender after each TD19 scenario.
- Added PendingAccessSteps for all 32 expanded TD19 cases: default/configuration binding, invalid startup, persisted capacity, concurrent admission, Telegram reply and notification failures, exact refusal/cooldown deadlines, shared limiter, precedence, immediate capacity release, callbacks, audit privacy and restart behavior.
- Consolidated overlapping expressions from FailureModeSteps, BoundedDownloadSteps, DeferredSteps and DeliveryConcurrencySteps. Shared wording dispatches to the original fixture outside TD19; existing assertions retain their behavior. No feature or production files edited by Tester.
- Silence/callback-only checks filter Telegram events so asynchronous startup health checks cannot cause unrelated failures.

## Verification

- First full verify: all 1,234 unit tests passed; 591 of 593 executed Cucumber scenarios passed. 31 of 32 TD19 cases passed. Two tester defects were found and fixed: Spring startup reset detached the audit appender; the generic allowed-membership step overlapped an older feature's specific step. The original log is target/td19-tester-first-verify.log.
- Initial Telegram User setter compile error was corrected to the installed library's setUserName before the first full verification run.
- Ran own-files Spotless successfully with an absolute-path-compatible regex selector: ./mvnw spotless:apply '-DspotlessFiles=.*src/it/.*\.java'. Earlier narrower selectors matched no files; an Ant-style selector was rejected because this option takes a regex. The successful invocation reported the changed files cleaned.
- Static binding checks find one definition per TD19 feature step and no new-step overlap on concrete existing feature lines. These scans supplement Cucumber execution.
- Final full verification: BUILD SUCCESS, finished 2026-11-29 21:50:21 +02:00, using the exact approved command:
  `JAVA_HOME="$HOME/.sdkman/candidates/java/current" ./mvnw verify > target/tester-verify.log 2>&1`.
- Final result: 1,234 unit tests passed; Failsafe completed 689 cases with zero failures/errors and 5 existing manual-media skips. Cucumber reports 593 scenarios passed, including all 32 TD19 cases. Parsed the Cucumber XML to confirm TD19 has zero failures/errors.
- Spotless check, JaCoCo coverage gates, SpotBugs/FindSecBugs, PMD and Failsafe verification passed. `git diff --check -- src/it` passed.
- Maven was coordinated with Developer and Orchestrator and run serially. The Maven slot is released; both roles were notified. No missing-implementation failures or production defects remain from this run.

Mutation verification remains a developer/team gate from the brief; Tester has not run PIT.

## Handoff

Tester changes are the two new PendingAccess Java files and shared-step registration/dispatch changes in FailureModeSteps, BoundedDownloadSteps, DeferredSteps and DeliveryConcurrencySteps. Production code, unit tests, features and Git index remain owned by their respective roles. No tests were disabled or assertions weakened to obtain the passing result.

Step 2 is complete. After the developer commit, run Step 3 when instructed by the orchestrator. Test-review findings will be addressed when supplied.
