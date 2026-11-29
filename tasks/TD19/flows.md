# TD19 flows

## 1. Main: the limit is reached, a new user sends `/start`

```mermaid
sequenceDiagram
  actor U as New user
  participant UH as UnknownUserHandler
  participant AS as AccessService
  participant TG as TelegramGateway
  U->>UH: /start
  UH->>AS: requestAccess(id, username, name)
  Note over AS: not allowed, not pending, no cooldown, pending.size() >= limit
  AS-->>UH: TooManyRequests (log: user id, count, limit; no save)
  UH->>AS: shouldSendRefusal(id)
  AS-->>UH: true
  UH->>TG: sendMessage("Too many access requests right now, please try again later.")
  Note over UH: no notifyOwner
```

## 2. Same user sends `/start` again within a minute

```mermaid
sequenceDiagram
  actor U as Refused user
  participant UH as UnknownUserHandler
  participant AS as AccessService
  U->>UH: /start
  UH->>AS: requestAccess
  AS-->>UH: TooManyRequests (logged again)
  UH->>AS: shouldSendRefusal(id)
  AS-->>UH: false
  Note over UH: silent, no reply, no owner message
  Note over U,AS: after one minute the next /start is answered again
```

## 3. A place frees up (approve or deny), the next `/start` is accepted

```mermaid
sequenceDiagram
  actor O as Owner
  participant AA as AccessAdmin
  participant AS as AccessService
  actor U as New user
  participant UH as UnknownUserHandler
  O->>AA: Approve or Deny (button or /allow, /deny)
  AA->>AS: allow(...) or deny(...)
  Note over AS: the entry leaves pending (existing code)
  U->>UH: /start
  UH->>AS: requestAccess
  Note over AS: pending.size() < limit
  AS-->>UH: Created
  UH->>U: "Access requested. The owner will review it."
  UH->>AA: notifyOwner(request)
```

## 4. Not affected (unchanged flows)

```mermaid
sequenceDiagram
  actor U as User
  participant UH as UnknownUserHandler
  participant AS as AccessService
  U->>UH: /start
  UH->>AS: requestAccess
  alt allowed or owner
    AS-->>UH: AlreadyAllowed (help text)
  else already pending
    AS-->>UH: AlreadyPending (limited reply, re-notify owner if the message id is missing)
  else in deny cooldown
    AS-->>UH: CoolingDown (limited reply with the date)
  end
  Note over AS: the limit is never looked at in these cases
```

## 5. Failure flows

- Start with `MAX_PENDING_REQUESTS` = `0`, negative, or not an integer: `AppProperties.Access` (or the binder) throws, the application context fails, the bot does not start (same as `MAX_DOWNLOAD_SIZE`).
- The refusal reply cannot be delivered (user blocked the bot): `UnknownUserHandler.tell` logs a warning and goes on; nothing was stored, so there is nothing to undo.
- Two `/start` from two new users at the last free place: `requestAccess` is `synchronized`; the first gets `Created`, the second `TooManyRequests`.
