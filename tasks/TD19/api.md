# TD19 contracts

## `access.AccessService` (public)

Constructor, changed (one new argument, before `clock`):

```java
public AccessService(
    AccessStore store, long ownerId, Duration cooldown, int maxPendingRequests, Clock clock);
```
`maxPendingRequests` is at least 1. The service does not validate it (`AppProperties` does); a unit test may pass any positive value.

`RequestOutcome` gets one more case:

```java
/** The limit of waiting requests is reached; nothing was stored. */
record TooManyRequests() implements RequestOutcome {}
```

`requestAccess(long userId, String username, String displayName)` order of checks, the first match wins:

1. `isAllowed(userId)` → `AlreadyAllowed`
2. a pending request of this user → `AlreadyPending`
3. an active denial of this user → `CoolingDown(until)`
4. **new** `state.pending().size() >= maxPendingRequests` → `TooManyRequests`: no state change, no `store.save`, one log line `LOG.info("Access request from user {} refused: too many pending requests ({} pending, limit {})", userId, size, max)` (user id and the reason, no username, no display name; logged on every refused `/start`, also when the reply is suppressed)
5. otherwise store and return `Created`

`allow`, `deny`, `recordRequestMessage`, `shouldSendRefusal`, `pending()` are unchanged. A free place is `pending().size() < max`, so `allow` and `deny` free it by removing the entry, and `Created` for the owner-less restart case needs no code.

## `bot.UnknownUserHandler` (package-private)

New branch in the `switch` of `handle` for command `/start`:

```java
case RequestOutcome.TooManyRequests _ ->
    replyLimited(sender, "Too many access requests right now, please try again later.");
```
Exact text (plain, no HTML tags): `Too many access requests right now, please try again later.` Sent with `gateway.sendMessage(chatId, text, List.of())`. At most one per minute per user through `access.shouldSendRefusal`; the extra `/start` gets no reply. `admin.notifyOwner` is not called. A non-`/start` message from an unknown user is unchanged ("No access. Send /start ...").

## Configuration

| Env var | Property | Default | Rule |
|---|---|---|---|
| `MAX_PENDING_REQUESTS` | `app.access.max-pending-requests` | `20` | integer, at least 1; any other value (`0`, negative, fractional, text, empty, blank) stops the bot at start. Text and fractions fail in the binder; an empty or blank value binds to 0 (or fails to convert) and is rejected by the `Access` constructor. The Developer proves each case in a unit test of the real binding. |

`application.yml`:
```yaml
  access:
    file: ${ACCESS_FILE:/data/allowed-users.json}
    request-cooldown: ${ACCESS_REQUEST_COOLDOWN:PT24H}
    max-pending-requests: ${MAX_PENDING_REQUESTS:20}
```

`config.AppProperties`:
```java
public record Access(Path file, Duration requestCooldown, int maxPendingRequests) {
  public Access {
    if (maxPendingRequests < 1) {
      throw new IllegalArgumentException("MAX_PENDING_REQUESTS must be at least 1");
    }
  }
}
```
`AccessConfig.accessService` calls `new AccessService(store, adminUserId, requestCooldown, maxPendingRequests, clock)`.

A record built by hand in a test must pass the third argument (`new AppProperties.Access(file, cooldown, 20)`); the Developer fixes every existing call in `src/test`. The Tester sets `MAX_PENDING_REQUESTS` (or the property) in `src/it` for the scenarios.

## Files and messages

- `allowed-users.json`: format unchanged.
- Telegram: one new reply text (above). No new button, no change to the owner message.
- Log: the line in step 4; nothing else.

## Documentation the Developer updates

- `SPEC.md`: add `MAX_PENDING_REQUESTS` (default `20`, positive integer) to the env var list; in the access flow step 1 add: at most `MAX_PENDING_REQUESTS` requests wait; beyond it a new user gets "Too many access requests right now, please try again later." (rate-limited like the refusal), nothing is stored and the owner is not told; the unit test list mentions the limit.
- `docs/host-setup.md`: the env var with default and rule.
- `docs/decisions.md` D24 is written by the Architect (below).

## Traceability to `requirements.md` and `src/features/TD19-pending-access-limit.feature`

| Requirement | Where in the design |
|---|---|
| R1 validated at start | `AppProperties.Access` constructor, binder; flows.md 5 |
| R2 admit within capacity, no overfill | `requestAccess` step 4, `synchronized`; flows.md 1, 3, 5 |
| R3 reply, nothing stored, no owner message | `TooManyRequests` branch in `UnknownUserHandler`; flows.md 1 |
| R4 shared one-minute limiter, exact 60 s allowed again, freed place admits at once | `replyLimited` and `shouldSendRefusal` (unchanged; `last + 1 min` is not after `now` at 60 s); `Created` is sent with `tell`, never limited; flows.md 2, 3 |
| R5 precedence, retry of a missing owner message at full capacity, `/whoami`, groups | checks 1 to 3 come before the limit; the `AlreadyPending` branch retries the notification whether or not its reply is suppressed; startup retry does not call `requestAccess`; `/whoami` and group handling are before `UnknownUserHandler.handle`, unchanged; flows.md 4 |
| R6 owner command or valid callback frees a place | `allow` and `deny` remove the entry (unchanged); a stale callback changes nothing; flows.md 3 |
| R7 audit without names | log line in step 4 |
| R8 persisted pending counts, no eviction | the count is read from the loaded `state`; nothing deletes entries; data-flow.md |
