# TD20 flows

## Stall in the body: before and after (the "before" branch is hypothesis H1/H2 until confirmed)

```mermaid
sequenceDiagram
  participant U as caller (complete)
  participant V as call thread
  participant H as Spring TimeoutHandler
  participant S as Ollama / stub
  U->>V: submit, start = clock()
  V->>S: POST
  S-->>V: headers + partial body, then silence
  Note over U,H: both timers are due at start + timeout
  alt Future.get wakes first
    U-->>U: TimeoutException, cancel(true): TIMEOUT
  else TimeoutHandler first (hypothesis H1/H2, to be confirmed)
    H->>V: body.close() -> IOException
    V-->>V: failedAt = clock()
    U-->>U: ExecutionException: before: OTHER, now: no connection type in the chain and failedAt - start >= timeout: TIMEOUT
  end
```

## Failure before the deadline (unchanged)

```mermaid
sequenceDiagram
  participant U as caller
  participant V as call thread
  U->>V: submit, start
  V-->>V: IOException (server closed, 500, reset), failedAt < start + timeout
  U-->>U: ExecutionException: CONNECTION / TIMEOUT by cause type / OTHER
```

## PIT baseline candidate B1

```mermaid
sequenceDiagram
  participant A as other queue worker
  participant L as logger JobQueue
  participant B as victim test
  B->>L: attach appender
  A-->>L: ERROR "Queued task failed" (another test's task)
  B->>B: hasSize(1) fails
```
