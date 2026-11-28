# TD16 flows

Participants: `UPD` = the Telegram update thread, `DEL` = a `delivery-N` thread, `BR` = `ButtonRefresher`, `DS` = `DeliveryService`, `GW` = `TelegramGateway`.

## F1 Transcript tap (main)

```mermaid
sequenceDiagram
  participant U as User
  participant UPD as DeliveryCallbackHandler (update thread)
  participant DS as DeliveryService / JobStore
  participant BR as ButtonRefresher
  participant DE as DeliveryExecutor
  participant DEL as delivery task (delivery-N)
  participant GW as TelegramGateway
  U->>UPD: tap transcript:<jobId>
  UPD->>DS: claim(jobId, userId, TRANSCRIPT)
  DS-->>UPD: GRANTED (file now SENDING)
  UPD->>GW: answerCallback("Sending transcript…")
  UPD->>BR: refresh(job)  (reads SENDING)
  UPD->>DE: submit(task)
  UPD-->>U: returns at once; next update is handled
  DE->>DEL: run when a thread is free (FIFO)
  DEL->>GW: sendDocument (slow)
  DEL->>DS: complete(jobId, TRANSCRIPT) (SENT)
  DEL->>BR: refresh(job)  (reads current state)
  BR->>GW: editButtons("Transcript sent", audio as stored)
```

## F2 Audio tap (main)

Same as F1 with `AUDIO`, answer "Preparing audio…", and the task does `AudioPreparer.prepare` then `sendAudio`, deletes the prepared file when it differs from the source, `complete(AUDIO)`, `refresh`. It never touches `JobQueue`, so a running video job does not delay it, and a video job does not wait for it.

## F3 Both buttons tapped at once (ordering)

```mermaid
sequenceDiagram
  participant T1 as delivery thread A (audio)
  participant T2 as delivery thread B (transcript)
  participant S as JobStore (job.json)
  participant BR as ButtonRefresher (per-job lock)
  participant GW as TelegramGateway
  T1->>S: complete(AUDIO)  [audio SENT, transcript SENDING]
  T2->>S: complete(TRANSCRIPT)  [both SENT]
  T1->>BR: refresh(job)
  BR->>BR: lock(jobId)
  BR->>S: load current
  S-->>BR: audio SENT, transcript SENT
  BR->>GW: editButtons(both sent)
  BR->>BR: unlock
  T2->>BR: refresh(job)
  BR->>BR: lock(jobId), load current: both SENT
  BR->>GW: editButtons(both sent)
```

Whichever thread takes the lock first, each edit is built from the record loaded **under the lock**, so the last edit sent always shows the last stored state. Old behaviour (T1's snapshot said transcript SENDING and was sent after T2's edit) cannot happen.

## F4 Slow upload, other updates

While `DEL` is inside `sendDocument`, `UPD` consumes the next updates: a new link (queued in `JobQueue`), `/whoami`, Approve/Deny, other users' taps (claimed, answered, submitted; they wait in the delivery queue if both threads are busy and get the same immediate answer and "…ing" button).

## F5 Third tap while two deliveries run

`UPD` claims, answers, edits the button to "Sending…/Preparing…" (file is `SENDING`), submits. The task waits in the FIFO queue. A repeated tap on the same button gets "Already being sent." (`IN_PROGRESS`).

## F6 Send fails (failure)

```mermaid
sequenceDiagram
  participant DEL as delivery task
  participant GW as TelegramGateway
  participant DS as DeliveryService
  participant BR as ButtonRefresher
  DEL->>GW: sendDocument / sendAudio
  GW-->>DEL: RuntimeException
  DEL->>DS: release(jobId, kind) (SENDING to AVAILABLE)
  DEL->>BR: refresh(job)  (normal text again)
  DEL->>GW: sendMessage("Could not send the … Tap the button to try again.")
```

An audio preparation failure takes the same path. If `release` itself throws, it is logged and the refresh still runs (it shows whatever is stored). If `complete` throws after a successful send, it is logged and no refresh runs (unchanged T12/T13 behaviour; the file stays SENDING until the next restart recovery).

## F7 Executor refuses the task (failure)

`DeliveryExecutor.submit` throws `RejectedExecutionException` (only after shutdown began). The handler logs it, releases the file, refreshes the buttons and sends the "Could not send…" message, as `failAudio`/`fail` do today. Applies to both kinds (new for the transcript).

## F8 Restart with sends in progress

```mermaid
sequenceDiagram
  participant APP as Application start
  participant RS as RetentionSweeper.recoverAtStartup
  participant JS as JobStore
  participant BR as ButtonRefresher
  participant GW as TelegramGateway
  APP->>RS: init (before the bot is registered)
  loop every job directory
    RS->>JS: recover(jobId): SENDING to AVAILABLE
    RS->>JS: sweep(jobId, startup rules)
    RS->>BR: refresh(job) when a send was reset or a file expired
    BR->>JS: load current
    BR->>GW: editButtons(normal text)
  end
  APP->>APP: register the bot, updates start
```

Nothing is resent; no `sendMessage`/`sendDocument`/`sendAudio` call. If the edit fails (message deleted, Telegram down), it is logged and the state is already AVAILABLE; a tap works. A job without `summaryMessageId` is not edited.

## F9 Job removed or unreadable during a refresh (race)

Removal happens only when every file is SENT or EXPIRED and none is SENDING, and the sweeper then refreshes with the final record (`Swept.job()`, `removed`).

```mermaid
sequenceDiagram
  participant DEL as delivery task (delayed refresh)
  participant RS as RetentionSweeper
  participant BR as ButtonRefresher
  participant JS as JobStore
  participant GW as TelegramGateway
  DEL->>JS: complete(TRANSCRIPT)  [audio SENT, transcript SENT]
  RS->>JS: sweep: all terminal, directory removed
  RS->>BR: refresh(final record: both terminal)
  BR->>JS: load: gone
  BR->>GW: editButtons("Audio sent", "Transcript sent")  (fallback all terminal)
  DEL->>BR: refresh(old record: AUDIO SENT, TRANSCRIPT AVAILABLE)
  BR->>JS: load: gone
  BR->>BR: fallback has a non-terminal file: no edit
```

Rules: job present -> keyboard from the loaded record. Gone and the fallback is entirely SENT/EXPIRED -> keyboard from the fallback (terminal states never change, so an old copy is still right). Gone and the fallback has any AVAILABLE/SENDING file -> no edit and no guess. `JobStoreException` on load -> no edit, WARN. Nothing ever infers SENT from missing data, and a stale sibling cannot be shown after removal. The removal's own refresh by the sweeper is what shows the final labels when the delivery's refresh is skipped.

## F10 Shutdown with queued deliveries

`DeliveryExecutor.close()` stops accepting tasks, waits up to 30 s for running and queued tasks, then interrupts and drops the rest. Dropped tasks leave their file `SENDING`; the next start recovers them (F8). An interrupted upload goes through F6 (best effort).

## Known limit

The tap-time refresh runs on the update thread and takes the per-job lock. If an earlier edit of the **same job** is stuck in a slow Telegram call, that tap waits for it (bounded by the OkHttp call timeouts), and because there is one update thread, every update queued behind that tap waits too, whatever its job or user. The upload itself never holds the update thread or the lock, so the responsiveness promise (R1) is about held uploads only, not about a held keyboard edit. Chosen over moving the edit into the delivery task, because a waiting delivery must show "…ing" at once (R2).
