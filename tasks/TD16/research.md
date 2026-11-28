# TD16 research — 2026-11-28

## Official documentation consulted

| Source | Fact taken | Relevance | Accessed |
|---|---|---|---|
| [Telegram CallbackQuery](https://core.telegram.org/bots/api#callbackquery) and [answerCallbackQuery](https://core.telegram.org/bots/api#answercallbackquery) | Clients keep displaying progress until the callback is answered. Callback data can arrive independently of the message's current buttons. | Answer accepted/duplicate callbacks promptly; durable state decides whether work can run. | 2026-11-28 |
| [Telegram editMessageReplyMarkup](https://core.telegram.org/bots/api#editmessagereplymarkup) | This endpoint edits the keyboard alone and accepts chat/message identifiers and replacement markup. | Preserve summary text and stored destination; derive and order complete keyboard replacements. The endpoint does not supply application-level state ordering. | 2026-11-28 |
| [JDK 27 ThreadPoolExecutor](https://docs.oracle.com/en/java/javase/27/docs/api/java.base/java/util/concurrent/ThreadPoolExecutor.html) | Equal core/maximum sizes produce a fixed-size pool. Busy core workers cause submissions to queue. Rejection can occur at shutdown or saturation. CallerRunsPolicy executes on the submitting thread, while discard policies can lose work. | Two shared slots are feasible independently of the video worker. Caller-runs would violate R1; silent discard would strand claims. Exact lifecycle/wiring remains Architect-owned. | 2026-11-28 |

These sources establish API/executor facts, not product decisions. The global limit, tap ordering and recovery text/no-resend policy come from the approved brief. Documentation was read for existing contracts; no dependency upgrade is proposed.

## Repository evidence

| Source | Observed fact and implication | Read date |
|---|---|---|
| [brief.md](brief.md), TD16 in [todo.md](../todo.md) | Owner chose two deliveries globally, remaining work in tap order, startup release with normal button labels and no automatic resend or extra message. | 2026-11-28 |
| [SPEC.md](../../SPEC.md), [plan.md](../plan.md) | Private chats/allowlist/job ownership, explicit-tap files, retained job.json, one-hour expiry, one video worker and media/summary limits form the inherited contract. TD16 explicitly supersedes the shared audio/video queue. | 2026-11-28 |
| [DeliveryCallbackHandler.java](../../src/main/java/com/video2podcast/bot/DeliveryCallbackHandler.java) | Transcript upload currently runs inline; audio is submitted to JobQueue. Edits mix claim-time sibling snapshots and completion records. Failure paths can restore stale siblings. | 2026-11-28 |
| [DeliveryService.java](../../src/main/java/com/video2podcast/job/DeliveryService.java), [JobStore.java](../../src/main/java/com/video2podcast/job/JobStore.java) | Claims persist AVAILABLE→SENDING; SENT is recorded after upload. Store has per-job locking, atomic saves, startup SENDING reset, and whole-directory SENDING protection during sweeping. Preserve these guarantees across the new queue. | 2026-11-28 |
| [RetentionSweeper.java](../../src/main/java/com/video2podcast/job/RetentionSweeper.java), [JobConfig.java](../../src/main/java/com/video2podcast/config/JobConfig.java) | Startup already resets, sweeps and refreshes reset jobs during bean initialization. TD16 needs regression evidence for that policy rather than inventing replay or a second retention period. | 2026-11-28 |
| [T12 feature](../../src/features/T12-transcript-button.feature), [T13 feature](../../src/features/T13-audio-button.feature), [T14 feature](../../src/features/T14-retention.feature), [whoami.feature](../../src/features/whoami.feature) | Existing wording supplies clock/disk fixtures, private callbacks, held upload replies, failures and restart assertions. T13 has a directly obsolete shared-queue scenario plus a queued-expiry fixture; T14 has a queued-expiry fixture tied to held Whisper. Update those fixtures to the approved new behavior. | 2026-11-28 |

## Analysis and test implications

1. **An asynchronous test caller can hide the actual bug.** Sending a second update on a separate test thread directly to a callback bypasses the sequential consumer. R1 scenarios must feed the normal update stream and observe acknowledgement before the held upload ends.
2. **Two kinds do not mean two pools.** Hold one audio and one document upload across different users; a third and fourth tap must queue. Free only one slot, hold the next upload, and prove the fourth cannot overtake the third. Unit tests additionally cover two-audio preparation occupancy and two-transcript occupancy.
3. **Fresh reads alone cannot prevent late stale writes.** An older keyboard request can be held while another file finishes. Ordering must include HTTP completion; a later edit reads current state when its turn arrives. Do not hold the upload itself under a per-job edit lock: both buttons must still be able to transfer concurrently.
4. **Success and failure races both matter.** A failed transcript restoration can resurrect an already-sent audio button just as a success snapshot can strand a progress label. Exercise each finishing order, mixed outcomes, and audio preparation failure while the transcript is held.
5. **Recovery is already a product contract in T14.** Startup releases both queued and active durable SENDING entries. Include persisted labels and no sendMessage/no upload assertions. An interrupted send past expiry follows ordinary startup expiry, and a missing summary id does not invalidate state release.
6. **Best effort must remain honest.** If Telegram rejects markup edits, state safety and subsequent work must hold, but actual keyboard repair cannot be guaranteed. Storage-after-upload failure and executor rejection are deterministic unit-test obligations rather than scenarios naming internal methods.

## Verification

See the appended validation record after artifacts are checked. This research does not claim implementation or functional tests have run.

## Architecture alignment and validation — 2026-11-28

Read [components.md](components.md), [data-flow.md](data-flow.md), [api.md](api.md) and [flows.md](flows.md). Raised [Q-analyst-1](comms/questions.md): mapping a missing/unreadable record's stale SENDING state to SENT cannot establish the sibling's final state. Architect accepted the issue and changed the contract: the sweeper refreshes an authoritative all-terminal record whenever it removes a job; delayed refreshes with nonterminal fallbacks skip the edit if the job is gone; load failures log and skip. Added a held-edit/scheduled-removal acceptance case. Low-level stale fallback/read-fault interleavings remain unit obligations.

Tap-time progress refresh stays synchronous in the architecture. A held keyboard edit can therefore delay another same-job tap on the single update consumer (and updates queued behind that tap); R1 does not claim resilience to arbitrary held edit/answer HTTP calls. Upload/preparation work remains independent, which is the approved task's responsiveness case.

GherkinParser 42.0.1 validation: TD16 37, T13 74, T14 46 concrete scenarios, syntax and requirement tags valid. TD16 covers R1–R8. Local Markdown links, external-boundary wording and scoped whitespace checks passed. No Maven build or executable Cucumber/IT run was performed by Analyst.

Tester review Q-tester-1 (2026-11-28): strengthened the video independence evidence to occupy both delivery slots, observe the new video's queue position 1, and require summary publication before either upload is released. The earlier single-held-upload cases remain useful for each upload kind's update responsiveness. GherkinParser 42.0.1 now compiles 38 TD16 cases from 22 definitions; requirement tags and scoped whitespace checks pass. No new external research or executable IT run was needed for this scenario clarification.

Tester review Q-tester-2 (2026-11-28): renamed the inherited T13 sibling-delivery scenario to describe a held audio upload during a running video. Added the existing audio response hold/arrival steps before checking SENDING. Transcript success must show `Preparing audio…` / `Transcript sent` with AUDIO still SENDING/null sentAt. Release the audio response and await successful sendAudio before releasing Whisper and awaiting its summary; preserve the final both-sent keyboard and retained files. This replaces the obsolete assumption that a held video queues audio, using external HTTP barriers without changing product requirements. No new external research was needed.

Q-tester-2 artifact validation: GherkinParser 42.0.1 compiles T13 / TD16 / T14 into 74 / 38 / 46 concrete cases with valid syntax and requirement tags; scoped `git diff --check` passes. Analyst did not run executable integration tests or Maven; asynchronous fixture/assertion changes remain Tester-owned.
