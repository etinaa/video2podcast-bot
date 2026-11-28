# TD16 contracts

No change to `job.json`, callback data, `Keyboards`, `DeliveryService`, `DeliveryService.Claim`, `TelegramGateway` or the user-visible texts. New: one class and one changed interface contract. No configuration property and no environment variable (the worker count is fixed at 2; a configurable count is out of scope in `requirements.md`).

## `com.video2podcast.job.DeliveryExecutor` (new)

```java
public class DeliveryExecutor implements AutoCloseable {
  public static final int THREADS = 2;
  public DeliveryExecutor();                                 // THREADS threads, shutdown wait 30 s
  public DeliveryExecutor(int threads, Duration shutdownWait); // for tests; IllegalArgumentException if threads < 1

  /**
   * Runs the task on one of the delivery threads. Tasks start in the order they were submitted
   * (unbounded FIFO queue); at most `threads` (2 in production) run at once. A task that throws is logged and
   * does not stop the pool. Never blocks.
   * @throws RejectedExecutionException after close() began
   */
  public void submit(Runnable task);

  /** Tasks waiting or running. */
  public int size();

  /** Stops accepting, waits up to shutdownWait for queued and running tasks, then interrupts running ones and drops the rest. */
  @Override public void close();
}
```

Threads are platform threads named `delivery-1`, `delivery-2`, ...; non-daemon is not needed (the pool is closed by the context), so they are daemon threads. No future is returned (the task reports through the store and the buttons).

## `com.video2podcast.job.ButtonRefresher` (contract change, signature kept)

```java
public interface ButtonRefresher {
  /**
   * Best effort, never throws. Shows the stored file states on the summary message of
   * {@code fallback.jobId()}:
   *   1. take the per-job lock (a lock per job id; callers for different jobs do not wait for each other
   *      beyond lock striping),
   *   2. load the job from the store NOW,
   *   3. if it is there, build the keyboard from that record; if it is gone (no job.json) and EVERY file in
   *      {@code fallback} is SENT or EXPIRED, build it from {@code fallback} (terminal states never change, so
   *      even an old such record is correct); if it is gone and any file in {@code fallback} is AVAILABLE or
   *      SENDING, do NOT edit (nothing is guessed; the sweeper's final refresh, see RetentionSweeper, shows
   *      the terminal keyboard); if the load throws {@code JobStoreException}, do NOT edit and log WARN,
   *   4. call the gateway edit, then release the lock.
   * The lock is released in a `finally`, so a failed or interrupted edit never strands later edits of the job. Does nothing when the record used has no summary message id. {@code fallback} is never used when
   * the job is readable, so a caller may pass any record of the job, however old.
   */
  void refresh(JobRecord fallback);
}
```

Order guarantee: for one job, the edit calls reach the gateway in the order of their loads in step 2, because steps 1 to 4 are one critical section. So the last edit shown always matches the last stored state. Failures of the load or the edit are logged at WARN (`Could not update the buttons of job {}`), never thrown. The lock covers the Telegram call; the `JobStore` lock is **not** held during it.

`bot.SummaryButtonRefresher(TelegramGateway gateway, JobStore store)` implements it. Locks: a fixed array of 64 `ReentrantLock`, picked by `Math.floorMod(jobId.hashCode(), 64)` (same scheme as `JobStore`). A file missing from `files` is shown as AVAILABLE (as today).

## `bot.DeliveryCallbackHandler`

```java
public DeliveryCallbackHandler(TelegramGateway gateway, DeliveryService delivery,
    AudioPreparer audio, DeliveryExecutor executor, ButtonRefresher buttons)
void handle(CallbackQuery callback);   // package-private, as now
```

`handle`, on the update thread, in this order:

1. `delivery.claim(...)`; refusals are answered as today (`EXPIRED`, `NOT_OWNER`, `ALREADY_SENT`, `IN_PROGRESS`; `JobStoreException` -> `ERROR`).
2. `GRANTED`: `answerCallback` ("Sending transcript…" or "Preparing audio…"), then `buttons.refresh(claim.job())` (the stored file is already SENDING, so the load shows it), then `executor.submit(task)`.
3. `RejectedExecutionException` from `submit`: log, run the failure path (release, refresh, "Could not send…" message) for the kind.

The task (on a delivery thread) never throws:

- Transcript: `gateway.sendDocument(chatId, file, FileNames.transcriptName(title), null)`; success: `delivery.complete(jobId, TRANSCRIPT)` then `buttons.refresh(done.orElse(job))`; failure: `delivery.release`, `buttons.refresh(job)`, `gateway.sendMessage(chatId, SEND_FAILED, List.of())`.
- Audio: as today (`prepare`, `sendAudio`, delete the prepared file in `finally` when it is not the source), with `AUDIO_SEND_FAILED`; success and failure end with `buttons.refresh(...)` the same way.
- `complete` throwing after a successful send: logged, no refresh (unchanged).

Removed: the `JobQueue` parameter, `editButtons`, `audioState`, `transcriptState` (no keyboard is built in the handler any more). Texts `SENDING`, `PREPARING`, `EXPIRED`, `NOT_OWNER`, `ALREADY_SENT`, `IN_PROGRESS`, `ERROR`, `SEND_FAILED`, `AUDIO_SEND_FAILED` unchanged.

## Wiring

- `JobConfig`: `@Bean DeliveryExecutor deliveryExecutor()` returns `new DeliveryExecutor()` (`AutoCloseable`, so Spring closes it).
- `PipelineConfig`: `summaryButtonRefresher(TelegramGateway, JobStore)`; `deliveryCallbackHandler(gateway, delivery, audio, DeliveryExecutor, ButtonRefresher)`.
- Bean order is unchanged: `telegramBot` still `@DependsOn("retentionSweeper")`, so the startup release (F8) finishes before the first update.

## `RetentionSweeper`, `JobStore`

`JobStore` unchanged. `RetentionSweeper` changes in two places (`recoverAtStartup` and `sweep`): `buttons.refresh(swept.job())` is also called when `swept.removed()` is true, not only when `swept.expired()` is not empty. `Swept.job()` of a removed job is the final record, all files SENT or EXPIRED, so this edit is the authoritative terminal keyboard after removal (it covers a removal in which no file expired in this pass, e.g. both SENT). Still no call for a job whose `Swept.job()` is null.

Unchanged behaviour: `recoverAtStartup` already: `store.recover(id)` (SENDING to AVAILABLE, expiry and `sentAt` kept), `store.sweep(id, now, true)`, `buttons.refresh(...)` once when a send was reset and the job is still there. It sends no message and resends nothing.

## Behaviour table

| Situation | Result |
|---|---|
| Upload in progress, a link/tap/Approve arrives | handled at once on the update thread |
| Audio tap while a video job runs | audio is prepared and sent at once (if a delivery thread is free) |
| Video job queued while deliveries run | the job does not wait for them |
| 3rd and 4th tap while 2 deliveries run | answered and shown "…ing" at once; start in tap order |
| Both buttons tapped | each file moves on its own; the last edit shows both stored states |
| Send finished | file is SENT or AVAILABLE in the store and the button shows exactly that |
| Restart with SENDING files | buttons show normal text again; nothing resent; no message |
