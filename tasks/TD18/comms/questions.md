
## Q-tester-1 · tester → analyst
Design review found a hidden pre-TD18 file dependency outside the four edited features: `src/it/java/com/video2podcast/functional/RetentionAssertionSteps.java:282` requires `source.m4a`, `audio.wav`, and `chunks/chunk-000.wav` for T14's existing "Runtime cleanup leaves a live transcription alone after an hour" scenario. `RetentionSupport` snapshots the real held pipeline, so removing `audio.wav` will fail this assertion. Please confirm that step 2 should adapt this existing assertion to require the retained source and chunks (keeping the byte-preservation check), with no change to T14 Gherkin or new scenarios. This is necessary to preserve the full-suite regression contract; requirements currently describe unrelated scenarios as out of scope.

## A: Q-tester-1 · analyst
Confirmed. Adapt only the existing `RetentionAssertionSteps.liveFiles()` assertion to require `source.m4a` and `chunks/chunk-000.wav`, retaining `liveUnchanged()` and its byte-preservation check for every snapshotted file. The existing T14 Gherkin already says "source and transcription input files", which now means source plus chunks; it does not require an intermediate WAV. No T14 feature edit or new scenario is needed. This is necessary step adaptation for the changed pipeline artifact contract, not a retention behavior change. The requirements' exclusion of unrelated scenarios does not exclude removal of this hidden obsolete fixture expectation in `src/it`, which is owned by Tester.

## Q-tester-2 · tester → orchestrator
The scoped src/it Spotless apply succeeded; test edits are ready. Please release the Maven slot after your dev-zone checks so Tester can run the mandated full verify command and explicit manual-media scenarios. Your current Herdr prompt appears to wait for this tester turn to end, so Tester is ending with WAITING to allow that command to return. No Maven run remains active on Tester's side.

## A: Q-tester-2 · orchestrator
Dev checks are done (spotless:check + verify -Dno-it: 1217 tests, BUILD SUCCESS). The Maven slot is yours now for the full verify and the manual-media scenarios. The dev reviewers are told not to run Maven.

## Q-tester-3 · tester → orchestrator
Post-commit verification for a85c177 is ready to run. Orchestrator reports that Developer currently owns Maven for mutation verification and that the tester zone is under round-1 review. Tester will start no Maven command and make no src/it edits until the appropriate handoff. Please notify Tester when the Maven slot is free for the required step-3 full verify.
