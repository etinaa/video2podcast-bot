# TD17 tester — step 2 evidence (in progress)

## Implementation

- Added BoundedDownloadSteps / BoundedDownloadSupport for TD17's new acquisition, duration/size boundaries, final-size race, terminal failure, cleanup, preserved messages, retained-job isolation and subsequent-job scenarios.
- Added BoundedMediaServer, a loopback streaming upstream reached through the real guarded proxy and injected DNS/connector boundary. WireMock serves the metadata page; the streaming upstream serves real local media, finite HLS/DASH manifests and unfinished chunked responses. It records payload requests/bytes and holds a response after an oversized prefix. Generated assets remain under target or the existing src/it media fixture directory.
- Adapted PipelineWorld and tester-owned ProcessRunner doubles to the approved watchdog SAM and tagged single-run metadata. Reused shared step phrases, with fixture-aware dispatch for existing T16/T18 language.
- Adapted T8 argument assertions, MetadataProjectionIT, ScenarioFixtureIT and EgressGuardIT to a single acquisition. The existing local playlist fixture now also checks no media GET request.
- No production/unit-test/feature files modified by tester; no index/branch/commit changes.

## Verification so far

1. `./mvnw test-compile` passes after the new production contracts became available.
2. A focused runtime attempt inside the sandbox failed to bind WireMock's localhost sockets (`Operation not permitted`), not on a product assertion.
3. Full verify uses the exact tester-role pre-approved external command. The first run overlapped a developer build and lost generated test classes; developer confirmed the overlap. Preserved at target/td17-verify-concurrent-build.log.
4. A serialized full run passed unit tests but failed the standalone real-playlist regression and exposed duplicate Cucumber glue introduced by reused phrases. The playlist evidence was diagnosed on the next runtime run (Q-tester-4). Fixed by reusing the existing step bindings; preserved at target/td17-verify-step-binding-errors.log.
5. Cucumber **binding-only** dry run with DefaultObjectFactory passes 563 scenarios / 9092 steps. This starts no application context and does not establish runtime correctness. target/td17-glue-check.log.
6. Next full verify stopped at the existing TD20 flake: OllamaLlmClientTest.aStallAfterTheHeadersAndPartialBodyTimesOut expected TIMEOUT, got OTHER (1205 unit tests, one failure). Developer confirms no TD17 changes under summary and attributes the 2.5s fixture close to the known flake. target/td17-verify-ollama-flake.log; Q-tester-3.
7. Test files formatted with scoped Spotless; subsequent source-review changes still need formatting and runtime verification. No failing test or gate has been skipped/relaxed.

## Pending

Developer requested an exclusive Maven interval for a unit verification; tester acknowledged. After it completes: format final tester files, run the exact full verify serially, inspect every TD17 and regression failure, and report final counts. Real held-response and eligibility fixtures are implemented but have not yet had a valid complete runtime pass.

## Runtime finding Q-tester-4

The existing real XSPF playlist emits no pre_process metadata tag when the playlist_index filter skips early. MetadataProjectionIT therefore sees generic FAILED instead of the required unsupported message. Sent process evidence to architect/developer; retained the assertion. This is a production contract issue, not missing implementation or a fake-process artifact.

## First complete runtime execution

`target/td17-verify-runtime-first.log`: 1205 unit tests passed; Cucumber executed 563 scenarios (531 passed, 32 failed). Integration aggregate: 658 test cases, 25 failures / 8 errors (includes the standalone playlist regression). Every failing case was inspected:

- 20 existing T9/T19 failures came from an accidental tester migration edit changing the shared "exactly twice" Whisper assertion to one attempt. Restored the original two-attempt assertion; unrelated unit/production behavior unchanged.
- Four new real duration cases had an unnecessary extractor media probe because the tester page omitted encodingFormat. Added MIME metadata to give the extractor a direct media result; strict no-payload assertions retained.
- Five held-stream cases did not get actual file bytes across the threshold before the downloader's next blocking read. Increased finite prefix to 4 MiB; the held remainder and active-cancellation expectations remain.
- Real collection cases (standalone and TD17) found the production playlist evidence regression (Q-tester-4). Architect/developer added same-run playlist:v2p-playlist; tester re-reviewed api.md/D21 after this run, renewed design approval, and aligned fake collection metadata / argument assertion.
- One stderr example unintentionally contained a legacy private marker in a path (Q-tester-5). Analyst corrected it to /tmp/secret and added raw-output privacy assertion; documented legacy classification stays unchanged.

Test source corrections are ready. Waiting for the developer's exclusive unit verification interval to finish before formatting/running tests. No test has been skipped or relaxed.
