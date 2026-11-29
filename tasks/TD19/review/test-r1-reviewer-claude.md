VERDICT: APPROVED

## Findings
- [Suggestion] src/it/java/com/video2podcast/functional/PendingAccessSteps.java:378-389 - the shared step "user {long} receives {string}" dispatches on `w.app.active` to hard-coded legacy fixtures (303, 202, 101) and throws "No fixture" for any other user outside TD19. Works today (593/593) but a future feature that reuses this wording with another user fails with a confusing message rather than an ambiguity error. The same pattern is repeated for several steps (allowed, pending, rejectOwner, acceptOwner, notification, successful...).
- [Suggestion] FailureModeSteps.java:11,61 and :733 - `capacity != null` guard plus a new `PendingAccessSteps(capacity)` created by hand in `ownerTap`. It works, but it hides the coupling between the two classes. A single shared step with explicit dispatch would be clearer.
- [Suggestion] PendingAccessSteps.java:645-654 - `privateAudit` only checks entries containing "too many pending requests". That is enough for R7 as the log is now written. It would still pass if a name were written in a separate log line. Acceptable.
- [Suggestion] PendingAccessSteps.java:391-395 - `noButtons` hard-codes user 303 and passes when `reply_markup` is missing. That is the intended meaning, but the step text does not say "user 303".

## Checks done
- Patch read in full. The feature `src/features/TD19-pending-access-limit.feature` has a step definition for every line. `@Then/@Given/@When` removals in the legacy classes are matched by the consolidated definitions that delegate to the same legacy methods, so existing assertions are unchanged.
- Assertions check persisted state (access file bytes and parsed state), Telegram HTTP events and captured logs, not service return values. No network use: local mocks only.
- `Event` is a record with a byte[] and a nanosecond stamp, so `events.indexOf(e) >= submissionOffset` (noLastReply, successful) identifies the event itself and cannot match an earlier equal one. No false pass there.
- Concurrency scenario: two threads start behind a latch with a timeout, and the result is judged without assuming a winner. Fake time is used for the 59/60 s and the deny-cooldown deadline (cooldown ends exactly at +60 s).
- The audit text in production (`AccessService.java:119`: "Access request from user {} refused: too many pending requests ...") matches the step's expectations. It does not log the name.
- The first rejected `sendMessage` is one-shot (AtomicBoolean), so the failed-reply and failed-notification scenarios exercise a single failure, as specified.
- Tester's full verify: BUILD SUCCESS, 593/593 Cucumber scenarios including all 32 TD19 cases (not re-run, per instructions).

## Requirements
- R1: met - default, 0/-1/1.5/abc/empty/whitespace startup failure and no getUpdates are checked; valid 1 and 2 are used.
- R2: met - last place, full default, concurrency, duplicate /start, failed-notification places.
- R3: met - exact text, no buttons, file unchanged, no owner notification, failed reply creates nothing.
- R4: met - 59/60 s boundary, independent users, shared interval in both orders, refusal does not block admission (/allow, /deny).
- R5: met - pending user, silent retry, allowed/owner help, cooldown precedence and deadline, /whoami, group.
- R6: met - /allow, /deny, valid callbacks free a place; stale callback does not.
- R7: met - audit entry has the user id and reason and neither name nor username.
- R8: met - restart with 1 and 2 pending at cap 1, originals preserved; startup retry at capacity.
