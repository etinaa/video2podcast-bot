# TD19 data flow

| Data | From → to | Format | Stored |
|---|---|---|---|
| `MAX_PENDING_REQUESTS` | environment → `application.yml` → `AppProperties.Access.maxPendingRequests` → `AccessService` | positive integer, default `20` | not stored; read at start |
| New user's `/start` | Telegram → `BotUpdateHandler` → `UnknownUserHandler.handle` | `Sender(userId, username, displayName, chatId)`, command `/start` | no |
| `RequestOutcome.TooManyRequests` | `AccessService.requestAccess` → `UnknownUserHandler` | record without fields | no |
| Refusal text | `UnknownUserHandler` → `TelegramGateway.sendMessage(chatId, html, List.of())` | `Too many access requests right now, please try again later.` | no |
| Last-reply time of the user | `AccessService.shouldSendRefusal` | in-memory `Map<Long, Instant>` `lastRefusal` (not persisted, as now) | memory only |
| Pending request count | `AccessService.state.pending()` | list in `allowed-users.json` | file, unchanged format |
| Log line | `AccessService` → SLF4J | `Access request from user {} refused: too many pending requests ({} pending, limit {})` (user id only) | log |

On a refusal: `allowed-users.json` is not written, `lastRefusal` is touched only by the reply check, the owner gets no message.

```mermaid
flowchart LR
  ENV[MAX_PENDING_REQUESTS] --> AP[AppProperties.Access] --> AS[AccessService]
  TG[Telegram /start] --> UH[UnknownUserHandler] -->|requestAccess| AS
  AS -->|TooManyRequests| UH
  AS -. pending.size read .-> F[(allowed-users.json)]
  UH -->|reply once a minute| TGOUT[Telegram sendMessage]
  AS -->|log user id| LOG[(log)]
```
