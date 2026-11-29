# TD19 brief

## Owner's words

2026-11-29: "начни TD19" (the task was in the backlog from the review of 2026-11-26, finding 3; the limit, default and reply text were agreed with the owner on 2026-11-26).

## Questions and answers

1. Task type? The new reply is user-visible. Owner: product task ("Product").
2. A user who got "Too many access requests…" keeps sending `/start`: reply each time, or rate-limit? Owner: the same limit as the refusal, one reply per minute per user; extra `/start` messages are ignored silently.
3. The task entry below. Owner: "да, записывай".

## Type and roles

Product task: full team (Architect, Analyst, Developer, Tester, reviewer-claude, reviewer-codex). Design approvals: developer, tester, orchestrator.

## Agreed task

- [~] **TD19 [debt]: Limit pending access requests** (S)
  - Why: review 2026-11-26, finding 3. Every new account's `/start` adds a stored request and a message to the owner; the rate limit is per user only.
  - Type: product task (owner, 2026-11-29): full team.
  - Acceptance:
    - At most `MAX_PENDING_REQUESTS` (default 20; a positive integer, any other value stops the bot at start) pending requests. Beyond it a new user's `/start` gets "Too many access requests right now, please try again later.", nothing is stored and the owner gets no message (owner, 2026-11-26).
    - That reply is rate-limited like the refusal: at most one per minute per user; extra `/start` messages are ignored silently (owner, 2026-11-29).
    - Not affected: a user who already has a pending request (their `/start` still re-sends a failed owner notification), allowed users, the owner, users in the deny cooldown.
    - When a request is approved or denied, a place frees up and the next new `/start` is accepted.
    - The refused request is logged (user id, no name).
  - Verify: `./mvnw verify` (unit test for the limit; functional test for the reply); `./mvnw verify -Pmutation`.
  - Depends on: T4, T6
  - Files: `access/AccessService.java`, `bot` (reply), config, `SPEC.md`, tests

