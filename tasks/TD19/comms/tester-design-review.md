# TD19 tester design review — Step 1

Reviewed 2026-11-29: tester/common roles, SPEC, task plan, TD19 backlog entry and brief, requirements R1–R8, research, components, data-flow, flows, api, analyst handoff, the TD19 feature (32 expanded cases), and the existing functional harness and access service/configuration.

## Testability and coverage

- R1: isolated application startup against local HTTP mocks can exercise the YAML environment placeholder and real property binding: absent setting, positive values, zero, negative, fractional, text, empty and whitespace-only values. Assert failure is caused by capacity configuration, not an unrelated missing setting; no polling request is supplementary evidence. Developer unit tests also cover real binding and constructor validation as api.md requires.
- R2–R3: seed the access file before context creation; submit updates through the real bot and inspect Telegram HTTP journals and persisted state. Default 20, limits 1/2, last-place admission, duplicates, rejection without writes/owner notification, and a failed refusal delivery are observable. Concurrent submissions can synchronize their start and join both completions before checking exactly one admission. Developer unit tests additionally prove atomic service admission and save-failure behavior.
- R4: the injected Clock permits deterministic 0/59/60-second assertions without wall-clock sleeps. Count actual replies, verify suppressed attempts do not shift the boundary, alternate ordinary refusal/capacity outcomes, and check independent user ids. Successful admission after a slot frees must remain unthrottled inside the previous refusal interval.
- R5: contract precedence preserves existing pending, allowed/owner and deny-cooldown behavior. WireMock failures and message-id persistence expose notification retry even while the pending reply is suppressed; a fresh context exposes startup retry at full capacity. Existing routing exposes private /whoami and silent group handling.
- R6: owner commands and valid callbacks expose immediate slot release; a mismatched message id exposes stale callback rejection without release. Assert the next request is persisted and the old request removed, alongside user notifications. Existing authorization regressions remain applicable.
- R7: capture AccessService log events around the rejected submission; identify the capacity-refusal event and verify user id/reason and absence of both names. Do not apply that privacy assertion to unrelated existing audit events. The contract explicitly logs each rejected /start, including one whose reply is suppressed.
- R8: real startup with seeded pending records proves counts include persisted entries and failed notifications, including when the new limit is below the loaded count. Assert original records and notification ids survive; no eviction or automatic admission is introduced.

## Step 2 implementation notes

- Use a scenario-owned context with isolated access/work directories and HTTP journals. Existing FunctionalTest uses owner id 1 and a cached access service; TD19 specifies owner 101 and requires fresh state/configuration. Reuse harness helpers where compatible without allowing cached pending requests to consume the new default cap across scenarios.
- Stage all Given access-file fixtures before lazy application startup, including scenarios phrased as a running bot followed by file preconditions. Writing the file after AccessService has loaded it would not update its cached state.
- Supply a test Clock through Spring test configuration, preserving production AccessConfig/AccessService wiring. Freeze at the feature's instant and advance explicitly; no production time seam is missing.
- For the absent-setting case, exercise the application.yml default; for explicit values, retain empty and space strings through property resolution. Overriding only the final numeric property would not prove the environment placeholder wiring.
- Complete startup and any startup notification retry before establishing per-submission HTTP/file baselines. For concurrent submissions await both tasks; for silence assertions observe completion rather than sleeping.
- Owner notifications must be identified by applicant id and callback data, not just total sendMessage counts. Capture successful response message ids separately from failed attempts.

## Decision

No blocking contract defects or unresolved scenario questions. The design covers every scenario through existing public configuration, bot updates, Clock injection, persisted state, HTTP requests and audit output. No additional production seam is required.

Tester approves the design. No tests or production files changed; no build or mutation run performed in this design-only step. Wait for the orchestrator to authorize Step 2.
