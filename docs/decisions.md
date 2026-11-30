# Decisions

## D1: Telegram library (T2)

**Decision:** use `org.telegram:telegrambots-springboot-longpolling-starter` 10.3.0, plus
`telegrambots-client` 10.3.0 for sending. No fallback is needed.

**Evidence (Java 27.0.1, Spring Boot 4.1.2):**
- The starter's auto-configuration (`TelegramBotStarterConfiguration`) loads on Boot 4. It finds our
  `TelegramBot` bean (a `SpringLongPollingBot`) and registers it at startup.
- Started with a fake token, the app reaches Telegram (`deleteWebhook`) and fails fast with
  `401`. A real token proceeds to long polling.
- `telegrambots-client` is not pulled in by the starter, so it is declared explicitly.

**Consequences:**
- The bot token is validated at startup: a wrong token stops the application with a 401 error
  instead of failing quietly later.
- The Telegram integration is disabled in tests with `app.telegram.enabled=false`
  (`src/test/resources/application.properties`), so tests never reach the network. It is on by
  default (`TELEGRAM_ENABLED`). With the bot enabled, a missing token fails with a clear message.
- The rest of the code talks to Telegram only through `TelegramGateway`. `TelegramClientGateway` is
  tested against WireMock using `TelegramUrl` to point the client at a local server.
- The Telegram client lower-cases method names in request paths (`/sendmessage`). Telegram accepts
  this, and the WireMock stubs rely on it.

## D2: Allowlist persistence

**Decision:** `allowed-users.json` is read and written with Jackson 2 (`jackson-databind` and
`jackson-datatype-jsr310`, already on the classpath through the Telegram libraries, now declared
explicitly). Writes go to `<file>.tmp`, are flushed, then renamed over the target (atomic move).

**Why Jackson 2:** Spring Boot 4 defaults to Jackson 3, but the Telegram client needs Jackson 2
anyway. Using it avoids a second JSON stack. Switching later only touches `AccessStore` (and
`JobStore` from T7).

**Fail closed:** a corrupt file is renamed aside and the bot starts with an empty allowlist, so an
unreadable file can never grant access. Only the owner (from `ADMIN_USER_ID`) works until users are
approved again. Denials are persisted too, so the cooldown survives restarts.

## D3: Job state on disk

**Decision:** each job has a directory `<WORK_DIR>/<jobId>/` with a `job.json` that is the only
source of truth about it. `JobStore` changes a job only under that job's own lock and writes the
file atomically (the same `AtomicFiles` helper the allowlist uses). `transition(jobId, kind,
expected, next)` is a compare-and-set, so when two taps race exactly one gets `APPLIED`.

**Job ids** are random UUIDs (36 characters, so `transcript:<jobId>` stays under Telegram's 64-byte
callback limit). An id is validated against `[A-Za-z0-9_-]{1,40}` before it is turned into a path, so
a forged callback can never point outside the work directory. File names inside `job.json` must be
plain names without separators.

**File states:** `AVAILABLE -> SENDING -> SENT`, `SENDING -> AVAILABLE` (failed send or restart
recovery), and `AVAILABLE -> EXPIRED`. `SENT` and `EXPIRED` are final. A `job.json` that is missing,
not valid JSON or incomplete is reported as "no such job" so the buttons answer "expired".

**Queue:** `JobQueue` is one worker thread. A task that throws is logged and its future fails, and
the next task still runs. `close()` waits up to 30 seconds for queued tasks.


## D4: Media wrappers (T8)

**Decision:** `yt-dlp` and `ffmpeg` run only through the `ProcessRunner` interface (argument list,
no shell, timeout, process tree killed on timeout). Failures are `JobFailure(Kind, safeMessage)`;
raw stderr goes to the log only. Metadata comes from `yt-dlp --dump-json`, the URL always follows
`--`, and `UrlValidator` runs inside `YtDlpClient` so no caller can skip it.

**Consequences:** the functional harness (T4a/T11) replaces `ProcessRunner` with a fake. Live
streams (no duration) are `UNSUPPORTED`. DNS names are not resolved, so a public name that points
to a private address is not caught by the validator (accepted; the container has no access to
private services other than the host ones it is meant to reach).

**Approved exception (T8):** the owner approved one SpotBugs exclusion, `COMMAND_INJECTION` in
`DefaultProcessRunner` only (`config/spotbugs-exclude.xml`), because find-sec-bugs flags any
non-constant argument list and a typed command did not help (spike in T8). No PMD suppression is
approved. The exclusion is tracked as technical debt in `tasks/todo.md` (TD1).

**Narrowed (TD1, 2026-11-23):** the owner replaced the class-wide filter file with one
`@SuppressFBWarnings("COMMAND_INJECTION")` on `DefaultProcessRunner.Child.start`, with a
justification in the code. `config/spotbugs-exclude.xml` is gone. The newest find-sec-bugs
(1.14.0) and SpotBugs (4.10.5) still flag the call, so the one suppression stays.

## D5: Queue size is updated before the future completes (TD2, 2026-11-17)

**Decision:** `JobQueue.run` removes a task from `open` before it completes the task's future, on all
paths (success, `RuntimeException`, `Error`). Fixed in production code, not with a bounded wait in the
test, because `size()` is the queue position T11 shows to users.

**Consequences:** a caller that reads `size()` after `get()` or inside a `whenComplete` callback never
sees the finished task. Callbacks run on the worker thread, so they must not block.

## D6: Transcription client (T9, 2026-11-17)

**Decision:** `WhisperClient` makes one `POST /inference` call with the JDK `HttpClient` (no new
dependency) and reports `WhisperException(connection)`. `TranscriptionClient` owns the policy: one
immediate retry per chunk, the retry's failure decides `SERVICE_UNREACHABLE` or `FAILED`, an
all-empty transcript is `NO_SPEECH`. `transcript.txt` is written atomically only after every chunk
succeeded; then `audio.wav` and `chunks/` are deleted best effort (a deletion error is logged and
does not fail the job). `source.*` stays. On failure nothing is deleted; the pipeline cleans the
job directory.

**Consequences:** `JobFailure.Kind` gains `NO_SPEECH` and `SERVICE_UNREACHABLE`; transcription
`FAILED` has its own message through `JobFailure.transcriptionFailed`. `SERVICE_UNREACHABLE` is the
typed hook for the future dead-letter-queue task. There is no per-chunk resume: a rerun sends all
chunks again.

## D7: Mutation testing with PIT in a separate profile (TD3, 2026-11-17)

**Decision:** `pitest-maven` runs only in the Maven profile `mutation`, over `com.video2podcast.*` in `src/main`, with the unit tests of `src/test` only (`com.video2podcast.functional.*`, the ITs and Cucumber steps, is excluded). The build fails when the mutation score is below 85% (`pit.mutation.threshold`). Default `./mvnw verify` and `-Dno-it` do not run PIT.

**Why:** JaCoCo (90%) shows which lines run; PIT shows whether a test notices a wrong result. A separate profile keeps the default build fast. `src/it` is left out because it is owned by the Tester, runs the whole application and would make a PIT run very slow.

**Consequences:** unit tests must assert behaviour, not only execute lines. Exclusions of classes from PIT are listed in `pom.xml` with a reason and need the owner's approval.

## D8: Summary client and map-reduce (T10, 2026-11-17)

**Decision:** `SummaryService` talks to a backend-neutral `LlmClient`; `OllamaClient` (JDK `HttpClient`) sends `num_ctx`, `num_predict`, `think:false` and the model on every request. Chunk size comes from one formula (`numCtx - 1024 output reserve - longest prompt - 32 template overhead`, 3 characters per token, deliberately high). Truncation is detected by comparing `prompt_eval_count` (measured: the cached count is a subset of it, so it is not added) with the same estimate: below half of it fails the job. When the partial summaries do not fit one request they are grouped in order and reduced in rounds (at most 8); every intermediate answer is clipped to a character bound so a group always fits. Only the final answer is normalized to `• ` bullets and capped at 1,500 UTF-16 units. There is no retry in T10.

**Consequences:** new settings `OLLAMA_NUM_CTX` (8192) and `OLLAMA_TIMEOUT` (PT10M). `JobFailure.Kind` gains `SUMMARY_UNREACHABLE`; an answer timeout is `TIMEOUT`, everything else `FAILED` with its own summary message. A `numCtx` below about 3,300 is rejected at start. The estimate is a heuristic: if T17 shows real prompts far below the estimate, only the constants change.

## D9: Summary pipeline and status messages (T11, 2026-11-19)

**Decision:** `PipelineService` (in `job/`) runs the stages in one fixed order and owns the cleanup: any failure deletes the job directory, and `job.json` is written only after the summary exists. It reaches Telegram only through two small interfaces (`JobProgress`, `SummaryPublisher`), so `job/` does not import `bot/`. `UrlMessageHandler` validates the link before queueing (a rejected link costs no queue slot and no status message), sends the first status message (which is the acknowledgement) with `Queued: position N` where N is `JobQueue.size()` read right after `submit`, and edits it through the stages. The worker task waits for that message id before it starts. Progress edits are best effort: a failed edit never aborts a job. The failure message and the final `Done.`/`Failed.` edit are sent after the job has left the queue (from the future's completion on a virtual thread), so a user's next link never counts a job that has already reported its result. The summary is a new message (an edit sends no notification, and a long job needs one). The title in the message is cut to 200 UTF-16 units, which keeps the parsed text far below Telegram's 4,096 without touching T10's 1,500-character summary cap.

**Consequences:** the delivery buttons exist from T11 but do nothing until T12 and T13. A `job.json` is absent while a job runs; T14's startup scan removes directories left that way by a crash. Status texts are fixed strings (`Queued: position N`, `Downloading…`, `Transcribing n/N…`, `Summarizing…`, `Done.`, `Failed.`).

## D10: SpotBugs exclusion for `PipelineService` (T11, 2026-11-19; superseded in T12, 2026-11-19)

**Superseded:** in T12 the owner chose to remove the cause instead of adding a second exclusion. `JobStore.delete` was renamed to `discard` (SpotBugs treats a class as mutable by method-name heuristics such as `delete`), so no class that stores a `JobStore` is flagged, and the `PipelineService` exclusion was deleted from `config/spotbugs-exclude.xml`. The text below is the original decision.

**Decision:** `config/spotbugs-exclude.xml` excludes `EI_EXPOSE_REP2` for `com.video2podcast.job.PipelineService` only. The class keeps a reference to `JobStore`, a shared service; SpotBugs treats it as a mutable value object because it has a `delete` method. The owner approved this exclusion on 2026-11-19 (SPEC.md requires approval for every suppression).

**Consequences:** no other class or pattern is excluded. A new `EI_EXPOSE_REP2` finding elsewhere still fails the build.

## D11: Button taps split into state and Telegram parts (T12, 2026-11-19)

**Decision:** `job/DeliveryService` owns the rule that a file is sent once: `claim` moves `AVAILABLE` → `SENDING` through `JobStore.transition` (one winner per race), `complete` and `release` finish or undo it. `bot/DeliveryCallbackHandler` does the Telegram calls and never touches `job.json`. The buttons on the summary message are changed with a new `TelegramGateway.editButtons` (`editMessageReplyMarkup`), because `job.json` does not keep the summary text and `editMessage` would need it. A tap is answered once ("Sending transcript…" or a refusal); a failed send is reported with a separate message.

**Consequences:** T13 adds the `audio:` branch and calls the same `claim`/`complete`/`release` and `Keyboards.delivery(jobId, audio, transcript)`. If the bot dies between `claim` and `complete` the file stays `SENDING` until T14's startup recovery.

## D12: Audio preparation rule details (T13, 2026-11-19)

**Decision:** The Telegram limit is taken as 50 MiB (52 428 800 bytes), because the SPEC target of 48 MiB already exceeds 50 000 000 bytes. A source is sent unchanged when it is at most the limit and its extension is `mp3` or `m4a`; an encoded result must be strictly under the limit. Bitrate is `floor(48 MiB × 8 / seconds / 1000)` kbps clamped to 8..128; the retry uses 80% of it. A conversion at 128 kbps that comes out too big falls through to the compression path. `AudioPreparer` uses the duration from `job.json`, with no ffprobe. The compression note is the `sendAudio` caption, so the gateway signature gains `fileName` and `caption`. The performer is the constant `Video2Podcast`: the job stores no uploader.

**Consequences:** audio preparation runs on the shared `JobQueue`; a claim made before expiry finishes after it, so T14's sweeper must skip a job with a `SENDING` file. If the owner wants the real uploader as performer, a later task adds `uploader` to `job.json`.

## D13: Retention sweeper and restart recovery (T14, 2026-11-21)

**Decision:** `job/RetentionSweeper` runs `JobStore.recover` once at startup (bean init method, so before long polling starts) and `JobStore.sweep` every `app.jobs.sweep-interval` (default `PT1M`, `fixedDelay`). Both store operations run under the job lock, so a tap and the sweeper never interleave; any `SENDING` file protects the whole directory. There is no persisted job status: a directory without a usable `job.json`, or with `expiresAt == null`, is a job still being processed at runtime (left alone) and an orphan at startup (removed). Expiry uses each file's stored `expiresAt` and never `createdAt`, because `createdAt` is the request time and a long pipeline would otherwise lose its retention. Buttons are refreshed through the `ButtonRefresher` interface (best effort) from the stored file states, so a sent file keeps its "sent" label. A directory whose files are all `SENT`/`EXPIRED` is removed on the next pass, not at the moment of the last send.

**Consequences:** a job directory lives up to one interval longer than strictly needed. A crash orphan lives until the next restart. `AppProperties.Jobs` gains `sweepInterval`. If Telegram is disabled the sweeper still runs with a no-op refresher.

## D14: Health checks at startup and before every job (T16, 2026-11-22)

**Decision:** `job/HealthChecks` probes Whisper (`GET /`) and Ollama (`GET /api/version`) in parallel with one timeout (`app.health.timeout`, default `PT3S`). Any HTTP status counts as reachable; no health route is required and the body is ignored. At startup it only logs one line per service, on a virtual thread after the context is ready, so the bot starts either way. Before every job `PipelineService.execute` calls `requireReachable()` as its first statement, on the job worker: it is after queueing, before any directory or download, and never blocks the single Telegram polling thread. A down service gives the existing `JobFailure` messages; both down gives one message with both sentences and kind `SERVICE_UNREACHABLE`. There is no periodic check.

**Consequences:** the user sees `Queued: position N` first and then the failure within the timeout. A down job holds the worker for at most the timeout. A service that answers HTTP but is broken is still found by the T9/T10 failure paths. Mid-job failures are unchanged.

## D15: Codec check before sending audio unchanged (T17, 2026-11-23)

**Decision:** D12's "send unchanged by extension" is narrowed: a source at most the limit goes out unchanged only as `m4a` with codec `aac` or `mp3` with codec `mp3`. The codec comes from `ffprobe` (first audio stream) through `FfmpegRunner.probeAudioCodec`. Any other small source, or one whose codec cannot be read, is converted to M4A at 128 kbps, and `encodeM4a` now always passes `-ac` (1 for mono, 2 otherwise), so 5.1 sources come out as stereo.

**Consequences:** the smoke test found YouTube serving `.m4a` with an E-AC-3 5.1 track that Telegram's player cannot play. The cost is one short `ffprobe` call for small `mp3`/`m4a` sources. Oversized sources and other extensions are not probed.

## D16: Deferred jobs on a service outage (T18, 2026-11-23)

**Decision:** a job that fails with `SERVICE_UNREACHABLE` or `SUMMARY_UNREACHABLE` (preflight or mid-job) is parked in `deferred-jobs.json` (next to `ACCESS_FILE` on the data volume, atomic write, same corrupt-file rule as `allowed-users.json`) with only the URL, owner, chat, status message id, attempt count and park time. Working files are already deleted by `PipelineService`, so a retry starts from scratch with a new job id. `DeferredJobRunner` runs a `@Scheduled` pass every `DEFERRED_RETRY_INTERVAL` (`PT2H`, first pass one interval after start). A pass does not wait on the scheduler thread: it submits one entry to the shared `JobQueue`, and the completion submits the next, so entries run one at a time, user jobs interleave, and `RetentionSweeper` is not blocked on Spring's single scheduler thread. `attempts` counts retries that ended in an outage; the entry is dropped with one message when it reaches `DEFERRED_MAX_ATTEMPTS` (12). Any other failure closes the entry at once; a user who lost access is dropped silently. `job/` reaches Telegram through `DeferredNotifier` and access through a `LongPredicate`.

**Consequences:** a restart delays the next pass by up to one interval. A crash after the summary was sent and before the entry was removed can send the summary twice; so can a failed write of the queue file after a successful retry, on every pass until a write succeeds. The URL is stored on disk until the entry ends; logs never print it. Entries are not de-duplicated.

## D17: Ollama through Spring AI (TD12, 2026-11-24; updated by TD13, 2026-11-25)

**Decision:** `LlmClient` is implemented by `OllamaLlmClient` on Spring AI's `OllamaChatModel`; the hand-written `HttpClient` `OllamaClient` is removed. New dependency: `org.springframework.ai:spring-ai-ollama` (TD13: the plain module, not `spring-ai-starter-model-ollama`), version **2.1.0** from `spring-ai-bom` (property `spring-ai.version` in `pom.xml`). It is the current GA of the Spring AI line for Spring Boot 4. Its POM declares Spring Framework 7.1, but Boot 4.1.2's BOM resolves Framework 7.0.10 and Jackson 3.1.7; this combination compiles and passes all tests. Every request carries `model`, `num_ctx`, `num_predict`, `temperature` 0.2, `keep_alive` 10m and `think:false` as per-request `OllamaChatOptions`; `prompt_eval_count` is read from `Usage.getPromptTokens()` and a missing or zero value is still a failure. `SummaryConfig` builds `OllamaApi` and `OllamaChatModel` itself from `app.ollama.*` (`OLLAMA_BASE_URL`, `OLLAMA_MODEL`, `OLLAMA_NUM_CTX`, `OLLAMA_TIMEOUT` as before): a JSON converter that does not coerce scalars (a number where text is expected is an invalid answer, as before), a JDK `HttpClient` forced to HTTP/1.1 with a 5 s connect timeout and no redirects, the answer timeout as the read timeout of the request factory, and a `RetryTemplate` with no retries (Spring AI's default retries 10 times). Failures keep the three kinds: a refused or unresolved connection or a connect timeout is `CONNECTION` (`SUMMARY_UNREACHABLE`), a read timeout is `TIMEOUT`, everything else is `OTHER`; the kind comes from the cause chain of Spring's `ResourceAccessException`. The health check (`GET /api/version`) moved unchanged into `OllamaProbe`; Whisper is untouched.

**Consequences:** no Spring AI auto-configuration is on the classpath (TD13 replaced the starter, which needed 11 exclusions in `application.yml` and would have picked up any new auto-configuration of a later version), so Spring AI adds no bean except `ollamaApi` and `ollamaChatModel`, and the model is never pulled (`SpringAiWiringTest` is the guard). `OllamaLlmClient.failure()` treats an `InterruptedException` in the cause chain as an `OTHER` failure and does not set the caller's interrupt flag: it was raised in the call's own virtual thread. Only the caller-side interrupt in `callWithin` sets the flag. Spring AI needs `Content-Type: application/json` on the answer (real Ollama sends it); a stub without it fails. The request body has an extra `"tools":[]`. Our own JSON parsing is replaced by Spring AI's; the invalid-answer cases of T10 still fail (`OllamaLlmClientTest`).

## D18: Language auto-detection, English and Russian (T19, 2026-11-25)

**Decision:** Whisper detects the language: the bot sends `language=auto` with `response_format=verbose_json` until a chunk returns text, reads the top-level `language` (a full name such as `russian`, normalized to an ISO code by `WhisperLanguages`), and sends every later chunk pinned to that code with `json`. `detect_language=true` is not used because it returns no text. Only `en` and `ru` are accepted; any other code stops the job as `JobFailure.Kind.UNSUPPORTED_LANGUAGE` (not a service outage: not parked, no further chunks, no Ollama call). The detected language is a `job.Language` value passed from `TranscriptionClient` through `PipelineService` to `SummaryService.summarize(text, language)`; it is not stored in `job.json`. Summary prompts stay in English and ask for bullets in the language of the video. The token estimate depends on the language (3 characters per token for English, 2 for Russian) so that a Russian chunk cannot overflow `num_ctx`. The bot's own texts stay English.

**Consequences:** the language of a silent first chunk is not trusted, so a long silent intro costs one extra detect-mode request per chunk until speech starts. A video that mixes languages is processed in the language of its first speech. Russian chunks are about a third smaller, so long Russian videos take more map steps. A deferred retry detects the language again.

## D19: Egress proxy and blocked address ranges (TD14, 2026-11-26)

**Decision:** every `yt-dlp` run goes through an HTTP proxy inside the bot (`media/EgressProxy`, `127.0.0.1`, random port, started with the application). yt-dlp gets `--proxy http://egress:<token>@127.0.0.1:<port>`, with a random token per run (`Lease`) so no other process in the container can use the proxy. The proxy resolves the host name itself, checks **every** resolved address against `AddressPolicy`, and connects to the address it checked, so yt-dlp never resolves a name (no rebinding window) and every redirect is a new checked request. `CONNECT` (https) and plain `http://` requests (one request per connection, `Connection: close`) are supported; the TLS bytes are not inspected. A block sets a flag on the lease and answers `403`; `YtDlpClient` then fails the call with `UNSUPPORTED` ("This link is not a supported video.") whatever yt-dlp's exit code, and a download's `source.*` files are removed. `UrlValidator.validateResolved` does the same check before yt-dlp starts, so a link to an internal name fails early; the proxy is the authoritative check. A recorded block outranks a runner `TIMEOUT`/`FAILED` and any exit code. yt-dlp is started with `--downloader native --hls-prefer-native`, so HLS and DASH use yt-dlp's own HTTP stack. ffmpeg honours `HTTP_PROXY` only for http(s), and sends no proxy credentials there (installed ffmpeg and yt-dlp 2026.10.26 checked); its own protocols (`rtmp`, `rtsp`, `ftp`, ...) ignore the proxy and connect directly (checked with a loopback RTMP listener). So the download call also allow-lists the format protocol in `-f` (`https?|m3u8|m3u8_native|http_dash_segments`) and passes `--match-filter '!is_live'`: a format that would need ffmpeg's non-HTTP protocols is never selected and no connection is made. With no running proxy `YtDlpClient` fails with `FAILED` and never starts yt-dlp unproxied.

**Blocked ranges:** IPv4: `0.0.0.0/8`, `10/8`, `100.64/10`, `127/8`, `169.254/16`, `172.16/12`, `192.0.0.0/24`, `192.0.2.0/24`, `192.88.99.0/24`, `192.168/16`, `198.18/15`, `198.51.100/24`, `203.0.113/24`, `224/4`, `240/4`. IPv6 is an allow-list, only `2000::/3` except `2001::/23`, `2001:db8::/32`, `3fff::/20` and `2002::/16`; IPv4-mapped addresses (`::ffff:a.b.c.d`) are checked as IPv4; IPv4-compatible addresses (`::a.b.c.d`) are always blocked as non-global. A host with one blocked address among its answers is refused.

**Consequences:** only yt-dlp's traffic is filtered; Whisper, Ollama and Telegram calls of the bot itself are not (their URLs are operator configuration, and Whisper/Ollama are internal by design). Any port on a public address is allowed. NAT64-only networks (`64:ff9b::/96`) are blocked. The name is resolved twice per link (pre-check and proxy) and a failed lookup in the pre-check is not an error. The proxy adds one local hop to every download. On a client half-close the proxy half-closes the upstream and keeps copying the answer; both sockets close when the upstream finishes or the lease or proxy closes. yt-dlp honours `NO_PROXY`/`no_proxy`, so the bot's environment must not set them, or those hosts would skip the proxy. yt-dlp needs to honour `--proxy` for all its requests; a yt-dlp update that bypassed it would be caught by the manual real-link check, and a container network policy is the optional second layer (`docs/host-setup.md`). Rejected: a validator-only check (no redirects, no rebinding), a Java-level socket filter (yt-dlp is a separate process), and relying on the container network alone (cannot be tested in `verify`).

## D20: Deliveries on their own executor; buttons from the current job (TD16, 2026-11-28)

**Decision:** a download-button tap is claimed and answered on the Telegram update thread, and the work (transcript upload; audio preparation and upload) runs as a task on `job/DeliveryExecutor`: a fixed pool of 2 threads (a constant; not configurable) with an unbounded FIFO queue, for all users, so tasks start in tap order. It is separate from `JobQueue` (one worker for jobs and deferred retries), so an audio tap does not wait for a video job and a video job does not wait for a delivery. Every button edit goes through `ButtonRefresher.refresh`, which loads the job from `JobStore` inside a per-job lock held until the Telegram edit returns, so an edit is never built from a snapshot taken earlier and edits of one job reach Telegram in load order. If the job is already removed, the keyboard is built from the caller's record only when all its files are SENT or EXPIRED (terminal states never change); otherwise no edit is made, and the sweeper always refreshes with the final record when it removes a job, so the terminal keyboard is shown without guessing. The restart release is the existing startup recovery (`RetentionSweeper.recoverAtStartup`: SENDING to AVAILABLE, then the refresh): the in-memory delivery queue is lost, nothing is resent and no message is sent (owner, 2026-11-28).

**Consequences:** audio conversion (ffmpeg) can now run beside a Whisper/Ollama job; the owner accepted this. With two slow uploads running, a third tap is answered at once but starts only when a thread is free. A shutdown waits up to 30 s for deliveries; the rest stay SENDING and are released at the next start. The per-job lock is held across one Telegram edit call, so a slow edit delays the next edit of the same job only. Rejected: running deliveries on `JobQueue` (the reported wait), one thread per delivery (unbounded ffmpeg and uploads), a `JobStore` lock around the edit (network I/O under the store lock).

## D21: One yt-dlp run with a size limit (TD17, 2026-11-29)

**Decision:** `YtDlpClient.download` is the only yt-dlp call of a job: the metadata is printed at `pre_process` (`--no-simulate --print`), the 3-hour limit is a `--match-filters "!is_live & duration>0 & duration<=N & !playlist_index"` so a too-long video is skipped before any download, and a collection is recognised by a tagged `playlist:` print (its entry is filtered before `pre_process`), the user-visible failure is decided from the printed metadata, not from yt-dlp's text. `MAX_DOWNLOAD_SIZE` (Spring `DataSize`, binary units, default `2GB`) is passed as `--max-filesize <bytes>` (known size: exit 0, no file and a `File is larger than max-filesize` line on stdout, which is the evidence for the message; any other missing file stays the generic failure; it does not stop HLS, checked) and enforced by a watchdog that `ProcessRunner.run(args, timeout, watchdog)` polls every 250 ms: the sum of the sizes of `source.*` in the job directory above the limit kills the process tree and fails the job with the new `Kind.TOO_LARGE` ("The video file is larger than 2 GB."). `TOO_LARGE` is not a service outage, so there is no retry button and no deferred entry. `METADATA_TIMEOUT` is removed; `DOWNLOAD_TIMEOUT` bounds the single run.

**Consequences:** a rejected video costs one yt-dlp start, not two; a too-long link now fails after extraction inside the download timeout rather than within 1 minute. The size limit is checked about every 250 ms: the overshoot is what is written in that interval plus scan, scheduling and kill time, with no strict byte bound. The size of an audio+video merge is not summed separately: the format list selects one format, so the limit applies to that file. Rejected: `--max-filesize` alone (does not stop HLS or chunked HTTP of unknown length), a size check only after the download (fills the disk first), a separate `--skip-download` metadata call (two runs per job).

## D22: Bot-check refusals are retried (TD22, 2026-11-29)

**Decision:** yt-dlp's "Sign in to confirm you're not a bot" is its own `JobFailure.Kind.BOT_CHECK` ("YouTube temporarily refused the download. Please try again later."), no longer `PRIVATE`; `StderrClassifier` tests it before the `sign in` marker, and matches `private` only as a standalone word that is not part of a path (`/private/...`). `PipelineService` retries the download of the same job after the pauses in `BOT_CHECK_RETRY_PAUSES` (default `PT30S,PT1M,PT2M`: three retries, three and a half minutes at most), silently: the status keeps "Downloading…". If the last retry is refused, `BOT_CHECK` leaves the pipeline; `isDeferrable()` (service outage or `BOT_CHECK`) makes `UrlMessageHandler` park the link in `deferred-jobs.json` with the text "YouTube temporarily refused the download. I will try again later.", and `DeferredJobRunner` counts it like an outage (`DEFERRED_RETRY_INTERVAL`, `DEFERRED_MAX_ATTEMPTS`, the same `gaveUp` message). Any other failure ends the job with its own message. `isServiceOutage()` keeps its meaning.

**Consequences:** the quick retries run on the single job worker, so other users' jobs wait up to three and a half minutes behind a refused link; a deferred retry runs them too, so a link still refused costs up to three and a half minutes of worker time per pass. The parked entry does not record the reason, so the retry text is not tied to it. A video the user must really sign in for is still `PRIVATE`. Rejected: retrying inside `YtDlpClient` (holds the proxy lease across the wait and has no clock or progress), re-queueing the job after each pause (needs a scheduler for minutes of delay), a flag to skip quick retries in deferred passes (second code path for little gain).

## D23: Chunks straight from the source (TD18, 2026-11-29)

**Decision:** `FfmpegRunner.toChunks` makes `chunks/chunk-NNN.wav` (16 kHz, mono, pcm_s16le, 600 s) from the source in one ffmpeg run (`-vn -ar 16000 -ac 1 -c:a pcm_s16le -f segment -segment_time 600 -reset_timestamps 1`). `audio.wav` is no longer written, so `toWav`, `split` and the `-c copy` step are gone, and `TranscriptionClient` deletes only `chunks/`.

**Consequences:** peak disk use drops by one full-length WAV (about 690 MB for the longest allowed video). The segment muxer cuts a re-encoded stream at about 600 s (no keyframe dependence); exact boundaries are not promised. One ffmpeg timeout covers the whole conversion. Supersedes the `audio.wav` clause of D6.

## D24: Limit on waiting access requests (TD19, 2026-11-29)

**Decision:** `AccessService.requestAccess` refuses a new user with `RequestOutcome.TooManyRequests` when `pending().size() >= MAX_PENDING_REQUESTS` (default 20, an integer of at least 1, anything else stops the bot at start). The check comes after "allowed", "already pending" and "deny cooldown", so those users are unaffected; nothing is stored and the owner is not notified. The user gets "Too many access requests right now, please try again later." through the existing `replyLimited`, so it shares the one-reply-per-minute-per-user map with the other refusals; extra `/start` messages in that minute are ignored silently. The refusal is logged with the user id only. Approve and deny already remove the entry from `pending`, so a place frees up with no extra code.

**Consequences:** the number of stored requests and owner messages from strangers is bounded by the limit until the owner answers. A stranger who is refused is not queued: they must send `/start` again later. If the owner lowers the limit below the current count, existing requests stay and only new users are refused. The limit is a count, not a rate: 20 accounts can still fill it; the owner clears it with `/deny` or Deny. Rejected: a check in the handler (not atomic with the insert), a separate rate-limit map for this reply (one user could get several different replies a minute), expiring old pending requests (changes the access flow, not asked).

## D25: A failure at or after the answer deadline is a TIMEOUT (TD20, 2026-11-30)

**Decision:** `OllamaLlmClient` has two deadline mechanisms with the same value: its own `Future.get(timeout)` and Spring's `JdkClientHttpRequest.TimeoutHandler` (read timeout from `SummaryConfig`), which at the deadline cancels the request, or, if the response headers arrived, closes the response body. The body is therefore bounded by that read timeout (confirmed in the spring-web 7.0.10 bytecode). It is not yet confirmed (the Developer checks this first, `tasks/TD20/audit.md` section A) that a body closed this way reaches the client as a plain `IOException` (`RestClientException`, no `HttpTimeoutException`) and that under load Spring's timer acts before `Future.get`; the baseline log of the failing run (OTHER with `Error while extracting response` at the deadline) fits both. If the check shows otherwise, this entry is revised. Now the call thread records the time a call failed; a failure at or after `timeout` from the start of `complete` is `TIMEOUT`, whichever timer fired, unless a connection type (`HttpConnectTimeoutException`, `ConnectException`, `UnresolvedAddressException`) is in the cause chain: that stays `CONNECTION` at any time. A failure before the deadline stays what it was (`CONNECTION`, `OTHER`, or `TIMEOUT` for a timeout type in the cause chain). The clock is injectable (package-private constructor) so the rule is tested without waiting.

**Consequences:** if the unconfirmed part holds, an Ollama stall was reported as "summary failed" and now is "timed out", in production too (`SummaryService.failureOf` maps `TIMEOUT` and `OTHER` to different job failures); a server that closes the connection exactly at the deadline counts as a timeout. The read timeout in `SummaryConfig` stays (it guards the header wait). Rejected: removing or enlarging the read timeout (leaves two timers whose order depends on the scheduler), a test-only fix (the defect is real), automatic reruns of flaky tests (hides the cause, forbidden by the task).

Test rules that go with it (R1-R4 in `tasks/TD20/api.md`): no race of two timers with less than a 10x margin in tests, an upper time bound only guards against a hang, a shared logger is asserted through the events of the test itself.

## D26: A rejected queued message releases its queue position at once (TD20, 2026-11-30)

**Decision:** `JobQueue.withdraw(future)` releases the position of a submission nobody waits for, idempotently. `JobQueue` keeps its unfinished submissions and the count under one private lock, held only for a few field updates and never across `task.run()` or a wait. Not started: `withdraw` removes the entry, releases the count and cancels the future in one step, so the worker's claim finds no entry and completes nothing, and `close()` has no "withdrawn but pending" state to miss. Already running: `withdraw` only releases the count; the task is not cancelled or interrupted and ends by itself, because `UrlMessageHandler` completes `statusId` exceptionally right after, and until it returns it does not count in `size()`. The worker completes its future outside the lock; `close()` cancels what is still in the map, including a withdrawn running task, in one sweep: after a graceful drain, and, when the wait ran out, **before** `shutdownNow` interrupts the running task, so that the task's end caused by the interrupt cannot complete its future first (found by the PIT baseline hunt: `JobQueueTest.closeStopsATaskThatNeverFinishesWhenInterrupted` saw `IllegalStateException(InterruptedException)` instead of a cancelled future). `UrlMessageHandler` calls `withdraw` when Telegram rejects the "Queued: position N" message; no pipeline run, job directory or extra message follow.

**Consequences:** `size()` means "submissions that will still do work": the next user's position is no longer inflated by a rejected link, neither on an empty queue (the T11 flake under load: position 2 instead of 1) nor behind a long job. The only reader of `size()` is `UrlMessageHandler`. A withdrawn running task still occupies the single worker for the moment it needs to return. `cancel` runs the dependents of the future under the lock: they must not block or wait for another thread that needs the queue (the two dependents in the code, `DeferredJobRunner` and the `whenCompleteAsync` of `UrlMessageHandler`, do not). Rejected: `future.cancel` alone (the entry stays counted; a cancel also reads as "queue stopped" to `DeferredJobRunner`), counting a withdrawn running task (reproduces the flake), a compare-and-set state machine with separate claim and cancel steps (leaves a "withdrawn, not yet cancelled" state that needs test-only seams and a sweep to find it), cancelling outside the lock (same state), a drain wait in the T11 scenario (hides the defect).
