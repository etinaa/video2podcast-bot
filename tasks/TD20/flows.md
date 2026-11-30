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

## Rejected queued acknowledgement (D26)

```mermaid
sequenceDiagram
  participant H as UrlMessageHandler
  participant Q as JobQueue
  participant W as job-worker
  participant T as Telegram
  H->>Q: submit(runJob) , count 1
  H->>T: sendMessage "Queued: position 1"
  T-->>H: rejected
  H->>Q: withdraw(future): count released at once
  H->>H: statusId.completeExceptionally(e), return
  alt worker has not started the task
    Q->>Q: entry removed and future cancelled in one step; the worker's claim finds no entry and skips
  else task running, waiting on statusId
    W-->>W: statusId.get throws, runJob returns: no pipeline, no directory, no message
  end
  H->>Q: next link: submit, count is 1 again (not 2)
```

## Withdraw racing the worker (D26, one private lock)

```mermaid
sequenceDiagram
  participant H as withdraw
  participant L as lock
  participant W as worker
  H->>L: enter: entry present, not running
  H->>H: remove, count--, cancel(false)
  H->>L: leave
  W->>L: claim: no entry: skip, complete nothing
  Note over H,W: if the worker claimed first, withdraw sees running: only count--, no cancel
```

## close(): cancel before interrupt (D26)

```mermaid
sequenceDiagram
  participant C as close()
  participant L as lock
  participant R as running task
  C->>C: shutdown(), awaitTermination times out
  C->>L: cancel all futures in open, clear, count 0 (dependents run here, task not yet interrupted)
  C->>R: shutdownNow(): interrupt
  R-->>R: ends with InterruptedException; finally: no entry, complete() is a no-op on the cancelled future
```
Before: `shutdownNow()` first, so a fast task could end and complete its future with the interrupt's exception before the cancel.
