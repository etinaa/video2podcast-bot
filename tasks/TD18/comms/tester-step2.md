# TD18 tester — step 2

Implementation prepared against design commit 3d6dab7:

- MediaAssertionSteps: source/chunk nonempty and PCM checks, one ffmpeg source-to-pattern invocation, PCM segment codec, held-input snapshot checks, and stable pre-cleanup absence checks.
- PipelineWorld/PipelineSetupSteps: one `chunks` stage recognized by `-f segment`; fixtures write chunks directly. Missing-chunk fixtures retain a valid source so failure occurs at ffmpeg rather than download. Existing T11/T18 failure wording maps to the combined operation.
- RetentionAssertionSteps: Q-tester-1 adaptation keeps `liveUnchanged()` and removes only the obsolete WAV requirement.
- Existing manual-media scenarios now have WebM/Opus fixture support, chunk duration checks, and a header-free PCM continuity comparison against an independent source decode outside the job directory. Default manual exclusion is unchanged.

Scoped Spotless apply passed. Runtime verification completed under the Maven slot assigned in A: Q-tester-2. Production code, unit tests, and feature files were not changed by Tester. No claim of a red/green production cycle: Developer implemented production/unit code concurrently before tester runtime validation.


## Verification evidence so far

- Initial full verify (`target/tester-verify-initial.log`): 1217 unit tests passed; all 561 default Cucumber scenarios / 9081 steps passed. The only failure was ScenarioFixtureIT's obsolete `download, WAV, split` expectation, corrected to `download, chunks`.
- ScenarioFixtureIT now additionally guards that the missing-chunks setup reaches ffmpeg after source download, reports the expected safe failure, performs no Whisper/Ollama inference and removes the failed job directory.
- Focused verification (`target/tester-manual.log`): BUILD SUCCESS; 8 ScenarioFixtureIT tests passed and all 5 existing `@manual_media` scenarios passed (including WebM, 600/600/50-second chunks, byte-identical concatenated PCM, and 59/45/600-second single chunks). 561 default scenarios were excluded by this focused tag selection.
- Final exact-command full verify (`target/tester-verify.log`): BUILD SUCCESS, exit 0. All 1217 unit tests passed. Integration report: 657 cases, 0 failures/errors, 5 manual-tag exclusions; all 561 default Cucumber scenarios / 9081 steps passed. All 8 ScenarioFixtureIT tests passed. Spotless, JaCoCo coverage gates, SpotBugs/FindSecBugs and PMD passed.
- No test is failing because production code is missing; Developer's implementation was available for validation.
- `git diff --check -- src/it` passed. No feature scenario was added, removed or edited by Tester. The only added JUnit test guards the no-chunks fixture against failing at the wrong stage.
- Maven slot returned to Orchestrator after all tester commands exited. The required task-level mutation run remains for Developer/Orchestrator to coordinate; Tester did not run it in this step.

STATUS: DONE
