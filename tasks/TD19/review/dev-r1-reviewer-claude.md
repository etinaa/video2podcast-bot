VERDICT: APPROVED

## Findings
- [Suggestion] src/test/java/com/video2podcast/access/AccessServiceTest.java (new tests), config/AppPropertiesTest.java - fully qualified names (`java.nio.file.Files`, `java.util.concurrent.*`, `org.springframework...Binder`, `org.junit.jupiter.params.*`) inline instead of imports - readability only; spotless passes.
- [Suggestion] AccessServiceTest `parallelRequestsForTheLastPlaceAdmitExactlyOne` - the race is not forced (`requestAccess` is `synchronized`, so the test passes mostly by construction) - fine as a regression guard, not a proof; the Tester's IT covers the race end to end.
- [Suggestion] AccessService.java:116 - the refusal log carries the counts and limit besides user id and reason; this matches api.md step 4 and R7 (no name), so no change needed.

## Checks done
- Order of checks in `requestAccess` matches api.md: allowed, pending, cooldown, then the limit. The refusal does not call `store.save` and does not touch `state` (unit test compares the file before and after). A failed save leaves `state` unchanged (`update` saves before assigning).
- `UnknownUserHandler`: the new branch uses `replyLimited`, so it shares the one-minute limiter. No `notifyOwner` call. The `Created` reply is `tell` (unlimited), so a freed place admits at once. The `AlreadyPending` retry of a missing owner message is unchanged and runs at full capacity.
- `AppProperties.Access` rejects values below 1. The binding test covers `0`, `-3`, `1.5`, `abc`, empty, blank and an int overflow. Default 20 is in `application.yml`. `AccessConfig` passes the value.
- The patch touches no file in `src/it`, `src/features` or `docs/decisions.md`.
- SPEC.md diff (tools zone): the env var is listed with its default and rule, access flow step 1 states the limit, the exact reply text, the rate limit, nothing stored, owner not told, id-only log, the unaffected users and that approve/deny frees a place, and the unit test list mentions the limit. It matches api.md and the brief. docs/host-setup.md is consistent (lowered limit keeps existing requests, log line text matches the code).

## Requirements
- R1: met - validated in the `Access` constructor and the binder, default 20, unit-tested including empty and blank
- R2: met - count of `state.pending()` inside a `synchronized` method, no overfill
- R3: met - exact text, no buttons, nothing stored, no owner message
- R4: met - shared `shouldSendRefusal`; handler test checks 0, 59 and 60 s and the freed-place case
- R5: met - precedence of checks 1 to 3 unchanged, retry of the owner notification unchanged
- R6: met - `allow` and `deny` remove the entry; tested
- R7: met - log line with user id and reason, no name
- R8: met - the count is read from the loaded state; the lowered-limit test shows no eviction and a restart keeps the count
