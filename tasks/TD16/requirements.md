# TD16 requirements — Independent deliveries and current-state buttons

Status: analyst handoff, 2026-11-28. Requirement ids are local to TD16.
Sources: [brief.md](brief.md), TD16 in [todo.md](../todo.md), [SPEC.md](../../SPEC.md), [plan.md](../plan.md), [T12](../T12/requirements.md), [T13](../T13/requirements.md), [T14](../T14/requirements.md). External findings are in [research.md](research.md).

## Objective and scope precedence

Let users request retained audio and transcripts without blocking incoming Telegram updates or waiting for video processing. A shared delivery executor runs at most two deliveries across all users; waiting deliveries follow accepted tap order. Both summary buttons always reflect the current durable file states, including overlapping deliveries and recovery.

The owner has already approved the task, the global limit of two, and startup release without resend or extra message. TD16 supersedes SPEC assumption 7 and the T13/T14 wording that places audio behind whole video jobs. Video processing remains single-worker FIFO. All other existing product contracts are inherited. No additional product decision is assumed.

## Requirements and checkable acceptance criteria

### R1 — Answer updates while uploads are held

- Both transcript upload and the complete audio preparation/upload run outside the single Telegram update consumer. Accepted callbacks are answered once using existing `Sending transcript…` / `Preparing audio…` text, before waiting for a delivery slot or upload completion.
- While Telegram holds either upload response, later updates fed through the normal sequential polling/update path still receive their responses: an allowed user's link gets its queued acknowledgement; a second callback gets its applicable answer; the owner's Approve and Deny callbacks resolve separate pending requests and notify their users.
- Tests must hold the first upload until these later responses are observed. Feeding the second update through a special concurrent handler invocation would not prove responsiveness.
- No new latency SLA is invented: bounded test waits are harness timeouts, and the evidence is completion before releasing the held dependency.

### R2 — Limit deliveries globally and queue accepted taps in order

- A delivery occupies one of two global worker slots from the beginning of audio preparation or transcript sending until that delivery finishes/fails. Two audio preparations, two transcripts or a mixture share this same limit; it is neither per user nor per file kind.
- With two deliveries held, further eligible taps are acknowledged and persisted as `SENDING` immediately, with null `sentAt`; they wait in tap acceptance order. Their labels use the same progress text as running work. No additional queued-message or queue-position UI is introduced.
- When one slot becomes free the earliest waiting delivery starts; a later accepted tap cannot overtake it. Completion order of the two active deliveries is unconstrained. Concurrent taps with no observed acceptance ordering need no artificial total order beyond the enqueue order established by the implementation.
- Duplicate or refused taps do not occupy a slot or add another waiting delivery. Ordinary saturation queues work; it must neither run an upload on the update thread nor silently drop a claim.

### R3 — Keep delivery and video processing independent

- An eligible audio request starts/completes while another video remains held at Whisper, without waiting for that video to finish. Audio conversion is included in the delivery slot, not submitted behind whole video jobs.
- A newly accepted video reaches its normal processing and can publish a summary while both delivery slots are occupied. Deliveries do not count toward video queue positions. Video FIFO and the single active video limit remain unchanged.
- Transcript delivery likewise uses only delivery capacity, not video-processing capacity.

### R4 — Claim once and preserve retained files while waiting

- The existing authorization, job ownership, valid id, retained-path and inclusive expiry checks happen before work is accepted. `AVAILABLE` becomes `SENDING` durably before enqueueing; only one accepted claim exists for a job/file at a time.
- A repeated tap during queued/preparing/uploading work answers `Already being sent.` with no extra upload. A repeated tap after persisted success answers `Already sent.` while the record is retained. Once cleanup removes the record, the existing downloaded-or-expired answer applies.
- Success records `SENT` and a nonnull `sentAt` no earlier than successful Telegram response. Sibling state is preserved. A claimed delivery remains valid if its deadline passes while waiting; it does not renew that deadline or recheck expiry to cancel accepted work.
- Runtime retention continues to protect the entire directory while either file is `SENDING`, including waiting deliveries, and resumes normal cleanup after resolution. Default retention remains PT1H after summary publication; exact expiry equality rejects a new claim.

### R5 — Build and apply keyboards from current state in order

- Every delivery/retention keyboard edit for a job is derived from the latest authoritative record at its ordered edit turn; no completion/failure may restore a sibling state captured at an earlier tap. Serialize edits for the same job through completion of their Telegram requests so an older held edit cannot land after a newer edit.
- After any already-issued older edit completes and a later state change is reflected, no later edit may regress a `SENT` file to a download/progress label or an `EXPIRED` file to a download label. With successful Telegram edits, quiescence leaves both labels matching current state, with no finished send still labeled in progress. An older request already in flight may temporarily show its older state; convergence is required, not an impossible atomic transaction with Telegram.
- Labels remain AUDIO: `Download audio`, `Preparing audio…`, `Audio sent`, `Audio expired`; TRANSCRIPT: `Download transcript`, `Sending transcript…`, `Transcript sent`, `Transcript expired`. Preserve audio-first order and original `audio:<jobId>` / `transcript:<jobId>` callback data.
- Edits target persisted chat and summary message ids, never callback envelope ids. Do not replace the summary text. For cleanup that removes the record, preserve the final sent/expired state long enough to apply its terminal keyboard rather than resurrecting an older state. A missing summary message id suppresses only the edit, not file delivery/recovery.
- Concurrent success/success, success/failure and preparation failure while the sibling is sending must converge correctly in either completion order. Edit failure must not strand the per-job edit sequence or block other jobs.

### R6 — Release failed work without resending successful uploads

- Rejected upload, lost upload response or failed audio preparation releases only that claim to `AVAILABLE`, with null `sentAt` and original expiry, and makes one best-effort failure notification using the existing audio/transcript text. Rebuild the keyboard from current sibling state. The user may retry explicitly if still eligible; do not automatically retry an ambiguous upload.
- Failure releases delivery capacity so waiting work advances. Audio temporary-output cleanup and retained-source preservation remain as in T13.
- If submission is rejected (for example shutdown), release the claim and use the same safe failure behavior; do not leave `SENDING`, discard it silently or execute it on the caller. Unit tests cover this lifecycle fault.
- Callback-answer or keyboard HTTP failure is best effort: delivery still proceeds and persisted `SENT` prevents duplicate delivery. A failed final edit can leave Telegram visually stale; no guarantee of repair during Telegram failure or new periodic retry policy is introduced.
- A successful upload whose subsequent persistence fails must not be treated as an upload failure: keep the existing conservative `SENDING` behavior, log, and do not resend, release or send a misleading failure message. This storage fault remains unit-tested.

### R7 — Release interrupted deliveries on startup, then apply normal expiry

- Before accepting new updates, recover every durable `SENDING` entry, whether previously queued, preparing or uploading, to `AVAILABLE` without changing the original deadlines or retained bytes. Preserve `SENT`/`EXPIRED` siblings and their timestamps.
- For an unexpired recovered job with a summary id, edit that existing summary to the normal download label(s), preserving terminal siblings. Do not send audio, documents, extra chat messages, rerun media/model work, or reconstruct/replay a delivery queue. A fresh eligible tap is required to send again.
- Recover before the existing startup sweep: expired/null-deadline recovered entries follow T14 expiry rules and show expired labels rather than a renewed download window. Never extend retention. Missing/unusable records keep existing cleanup rules.
- A rejected recovery edit must not undo durable release or stop recovery of the next job. With no summary id, recover state without an edit. Repeated startup must be safe.
- This policy cannot prove whether Telegram received bytes before a crash. Only persisted `SENT` is terminal evidence; a user-requested retry after interrupted-upload recovery may duplicate an ambiguously received file. No exactly-once-across-crashes promise is added.

### R8 — Preserve existing limits and verification gates

- Current allowlist, private-chat-only and job-owner restrictions, safe callback ids/paths, HTML escaping, three-hour source cap, 1500-character summary cap, cloud upload rules, filename/metadata/caption rules and explicit-tap-only delivery remain unchanged. Existing T8/T11/T12/T13/T14 scenarios cover these contracts; TD16 adds focused cross-user, expiry and state-race regressions.
- Audio continues to use the agreed T13 52,428,800-byte source boundary, conversion/compression rules and at most one lower-bitrate retry. TD16 does not change media quality or transfer timeouts.
- Developer unit tests prove executor ownership/configuration, FIFO enqueue ordering, serialization/current-record read ordering, rejection/shutdown safety and persistence faults. These implementation mechanisms are not Gherkin steps. Tester uses real Spring wiring, external HTTP holds and disk fixtures for observable behavior.
- Full implementation verification is `./mvnw verify` from the repository root, retaining unit 90% line/90% branch gates, static checks and functional tests. Analyst verification is syntax, requirement traceability, local links and whitespace only; a written feature is not a passing executable test.

## Scenario coverage and testing notes

[TD16-delivery-concurrency.feature](../../src/features/TD16-delivery-concurrency.feature) uses existing fixture/tap/HTTP/disk wording where possible. Sequential updates are essential to R1. Hold endpoints/process responses with barriers, not guessed sleeps; release one worker at a time for FIFO assertions. For held keyboard edits, the mock must record arrival separately from successful completion. Final keyboard assertions include the journal after the first terminal label, not merely a last-message snapshot. Observe final keyboard before allowing directory reclamation where state assertions require job.json.

Inherited audio queue scenarios in T13 and T14 are updated to reflect delivery capacity instead of a held video. Historical requirements in those task folders describe their original delivery and are superseded by this delta for queue behavior and current-state rendering.

The inherited T13 sibling-delivery scenario holds both an earlier video's Whisper response and the audio upload response. It observes audio upload arrival before the transcript tap; transcript success must leave AUDIO `SENDING` with null `sentAt` and the keyboard `Preparing audio…` / `Transcript sent`. Only then does it release the audio response and await successful sendAudio, followed by releasing Whisper and awaiting the earlier summary. The final both-sent keyboard and retained-file checks remain. A held video alone cannot establish that audio is still in progress under TD16 (Q-tester-2).

## Out of scope

Durable delivery replay, automatic post-restart resend, new queue limits/rejection UI, per-user priorities, configurable worker count, cancellation UI, automatic retry of failed markup edits, upload API changes, parallel video processing, media optimization from TD17/TD18, new dependencies and implementation/commits by Analyst.

## Open questions

None blocking from the approved brief. Architect owns the executor lifecycle and per-job edit mechanism; they must satisfy the above behavior without holding a lock across the upload itself or serializing both deliveries into one worker.

## Architecture alignment and validation — 2026-11-28

[A: Q-analyst-1](comms/questions.md) resolves terminal keyboard authority after deletion. [api.md](api.md) and [flows.md](flows.md) now require the removal pass to refresh using its final all-terminal record. A delayed refresh with a missing record and any nonterminal fallback entry does not edit. A load exception does not infer success or issue a guessed keyboard. Unit tests must exercise delayed stale AVAILABLE and SENDING fallbacks after removal, mixed SENT/EXPIRED terminal fallback and read failure; the feature holds an edit across both successful deliveries and actual scheduled removal.

The architect's synchronous tap-time keyboard refresh can wait behind an earlier same-job edit. R1 acceptance proves independence from held **uploads**, not from arbitrary stalled Telegram keyboard/answer endpoints. No new keyboard transport timeout or asynchronous edit executor is specified by this task.

Validation: GherkinParser 42.0.1 compiled 22 scenario definitions into 38 concrete TD16 cases, all tagged with valid local requirements R1–R8. Updated T13 and T14 features compiled into 74 and 46 concrete cases respectively. All local Markdown targets in requirements/research exist; external-boundary wording and scoped `git diff --check` pass. These are artifact checks only. Developer/Tester still own unit/functional execution and the full Maven verification; no passing implementation test run is claimed.

Tester design review Q-tester-1 (2026-11-28): added a dedicated R1/R3 scenario with both delivery slots occupied, no active/waiting video, and a fresh link fed through the normal sequential update path. It requires queue position 1 and a published summary with both download buttons before either held upload response is released. This closes the gap left by the earlier one-held-upload outline, which alone could pass with an incorrectly shared two-worker executor. Revalidated 22 definitions / 38 concrete TD16 cases; syntax, requirement tags and scoped whitespace checks pass.
