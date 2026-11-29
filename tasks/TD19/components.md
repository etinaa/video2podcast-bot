# TD19 components

Goal: at most `MAX_PENDING_REQUESTS` access requests wait for the owner. A new user beyond that gets one polite refusal and nothing is stored.

## What changes

| Component | Change | Why there |
|---|---|---|
| `access.AccessService` | New constructor argument `int maxPendingRequests`. `requestAccess` gets a new outcome `RequestOutcome.TooManyRequests` and a last check: after allowed, already pending and deny cooldown, if `state.pending().size() >= maxPendingRequests` it logs and returns `TooManyRequests` without changing the state. | It already owns the pending list, the cooldown and the single lock, so the count and the insert stay atomic. Approve and deny already remove the entry from `pending`, so places free up with no new code. |
| `bot.UnknownUserHandler` | New `case RequestOutcome.TooManyRequests` that calls `replyLimited(sender, "Too many access requests right now, please try again later.")`. The owner is not notified. | It maps every outcome to a reply; `replyLimited` already gives one reply per minute per user (`shouldSendRefusal`). |
| `config.AppProperties.Access` | New field `int maxPendingRequests`; the compact constructor rejects a value below 1. | Same place and style as the other start-time checks (`Jobs`, `Deferred`). |
| `config.AccessConfig` | Passes `props.access().maxPendingRequests()` to `AccessService`. | Wiring. |
| `application.yml` | `app.access.max-pending-requests: ${MAX_PENDING_REQUESTS:20}`. | Configuration. |
| `SPEC.md`, `docs/host-setup.md` | Env var list, the access flow (step 1) and the host env list. | Documentation of the new property and reply. |
| `docs/decisions.md` | New entry D24. | The decision outlives the task. |
| `src/test`, `src/it`, `src/features` | Developer: unit tests (`AccessServiceTest`, `UnknownUserHandler` through `BotUpdateHandlerTest`, `AppProperties` validation), and the other tests that call `new AccessService(...)` get the new argument. Analyst: scenarios. Tester: steps. | Owned by their roles. |

No new component, no change in `allowed-users.json`, `AccessStore`, `AdminCommands`, `AccessAdmin`, or the owner message.

```mermaid
flowchart LR
  BH[BotUpdateHandler] --> UH[UnknownUserHandler]
  UH -->|requestAccess| AS[AccessService]
  UH -->|replyLimited: shouldSendRefusal| AS
  UH -->|sendMessage| TG[TelegramGateway]
  UH -->|notifyOwner, Created only| AA[AccessAdmin]
  AC[AccessConfig] -->|maxPendingRequests| AS
  AP[AppProperties.Access] --> AC
  AS -->|save| ST[(allowed-users.json)]
```

## Decisions inside the design

- The limit is checked **last**, so a user who is allowed, already pending, or cooling down gets the same answer as before (the brief says they are not affected).
- The count is `pending().size()`, taken inside the existing `synchronized` method: two parallel `/start` cannot both take the last place.
- The refusal reply shares the `lastRefusal` map with the other limited replies ("No access", "already waiting", "declined"). So a stranger gets at most one limited reply of any kind per minute. This is how the three existing replies already behave; a second map would let one user get several different replies per minute.
- A lowered limit at restart with more pending requests than the new limit changes nothing for them; only new users are refused until the count falls below the limit.
- Alternatives rejected: a check in `UnknownUserHandler` (not atomic with the insert); counting the denials too (they are not waiting for the owner); a separate rate-limit map for this reply (see above).
