# video2podcast-bot

A Telegram bot that turns a video link into a short summary, and on request into an audio file and a transcript. Everything runs locally on a Mac: Whisper transcribes, a local LLM in Ollama summarizes, and no paid API is used.

This is a **self-learning project**. The bot is real and works, but the main goal was to try a *software factory*: a team of AI agents that designs, builds, tests and reviews a service under the direction of one human owner. This README describes both: the service, and the agent team that built it.

Setup and run: [SETUP.md](SETUP.md). Product spec: [SPEC.md](SPEC.md). Architecture decisions: [docs/decisions.md](docs/decisions.md).

## The service

### What the user sees

1. The user sends a video link (YouTube or anything else `yt-dlp` supports, up to 3 hours).
2. The bot shows progress in one status message: `Queued: position N`, `Downloading…`, `Transcribing 3/16…`, `Summarizing…`.
3. The bot replies with the title, the duration and a bullet-point summary, with two buttons: **Download audio** and **Download transcript**. No files are sent yet.
4. A tap on a button prepares and sends that file. Each button works once. The working files are deleted when both files are delivered, or one hour after the summary.

The summary decides whether a video is worth an hour of listening, before any audio is produced.

Videos in English and Russian are supported: Whisper detects the language, and the summary is written in it. Access is limited to an allowlist: a stranger's `/start` sends the owner a request with **Approve** and **Deny** buttons.

### How it works

```mermaid
flowchart LR
  TG[Telegram] <-->|long polling| BOT
  subgraph Container [Podman container]
    BOT[bot: Java 27, Spring Boot 4] --> PX[egress proxy]
    PX --> YT[yt-dlp]
    BOT --> FF[ffmpeg]
  end
  subgraph Host [macOS host, GPU]
    WH[whisper-server<br/>large-v3-turbo]
    OL[Ollama<br/>qwen3:32b]
  end
  BOT -->|10-min WAV chunks| WH
  BOT -->|map-reduce prompts| OL
  YT --> NET[(Internet)]
```

- **Download.** One `yt-dlp` run prints the metadata, rejects a too-long video or a playlist before downloading, and downloads the best audio track. A size watchdog stops it above 2 GB.
- **Transcription.** `ffmpeg` cuts the audio into 10-minute 16 kHz WAV chunks, each one goes to `whisper-server` on the host. The first chunk with speech decides the language, and the rest are pinned to it.
- **Summary.** Ollama gets the transcript in chunks that fit its context window (map), then the partial summaries are reduced in rounds to one list of bullets (reduce).
- **Delivery.** The audio goes out unchanged when Telegram can play it and it fits the 50 MB limit. Otherwise it is re-encoded, at a bitrate computed from the duration so that it fits.
- **State.** No database. Each job is a directory with a `job.json` that is the only source of truth, written atomically and changed by compare-and-set, so the buttons survive a restart and two racing taps can't both send a file.
- **Resilience.** Whisper and Ollama are checked before every job. If one is down the link is parked in `deferred-jobs.json` and retried every 2 hours for a day, and the user gets the result when the service is back.

Stack: Java 27, Spring Boot 4.1.2, Spring AI (Ollama), TelegramBots 10, whisper.cpp, Ollama, yt-dlp, ffmpeg, Podman. Tests: JUnit 5, AssertJ, Mockito, WireMock, Cucumber, JaCoCo (90%), PIT (85%), SpotBugs with FindSecBugs, PMD, Spotless.

Why Whisper and Ollama are not in the container: containers on macOS have no GPU access, and both need Metal to be fast. A 2.5-hour talk takes about 15 minutes end to end on an M3 Max.

## The agent team

### Roles

The owner (a human) talks to one agent only, the orchestrator. The other roles are separate agents, each in its own terminal pane of Herdr, a terminal multiplexer for coding agents. Claude and Codex agents are mixed, so every patch is reviewed by both model families.

| Role | Agent | Owns | Job |
|---|---|---|---|
| Orchestrator, Product Manager | Claude Code, main session | `tasks/todo.md`, briefs, all commits | Agrees each task with the owner, runs the stages, the only one who commits |
| Architect | Claude Code, Sonnet | `components.md`, `data-flow.md`, `flows.md`, `api.md`, `docs/decisions.md` | Designs the change: components, Mermaid diagrams, exact Java and HTTP contracts |
| Analyst | Codex, web search on | `requirements.md`, `research.md`, `src/features/*.feature` | Numbered requirements and Gherkin scenarios, research from official docs |
| Developer | Claude Code, Sonnet | `src/main`, `src/test`, `pom.xml`, Dockerfile | Production code and unit tests, test-first |
| Tester | Codex | `src/it` | Cucumber steps and integration tests for the Analyst's scenarios |
| Reviewer ×2 | one Claude Code, one Codex | their own report only | Independent review of each patch before commit |

The rules for each role are in [`.claude/roles/`](.claude/roles/), and the orchestrator's playbook is the [`orchestrate`](.claude/skills/orchestrate/SKILL.md) skill.

Ownership is enforced, not just written down. Each Claude role gets a settings file with deny rules (the Developer cannot edit `src/it`, `src/features` or the task list, and no role but the orchestrator can run `git commit`). Each Codex role is started in a sandbox that can write only to its own directories.

### How a task goes through the team

```mermaid
sequenceDiagram
  actor Owner
  participant PM as Orchestrator
  participant AR as Architect
  participant AN as Analyst
  participant DEV as Developer
  participant TST as Tester
  participant R as 2 Reviewers

  Owner->>PM: idea or bug
  PM->>Owner: questions, one at a time, with a recommended answer
  PM->>PM: task in todo.md and brief.md
  par design
    PM->>AR: design
    PM->>AN: requirements and scenarios
  end
  AR-->>AN: questions (questions.md)
  PM->>DEV: review the design
  PM->>TST: review the design
  DEV-->>AR: questions until approved
  TST-->>AN: questions until approved
  PM->>PM: own design review, commit "T<N>: design"
  par implementation in main
    PM->>DEV: implement (TDD)
    PM->>TST: write acceptance tests
  end
  loop each zone (code, then tests), until both approve
    PM->>PM: verify, snapshot the zone as a patch
    PM->>R: review the patch (fresh agents, blind to each other)
    R-->>PM: VERDICT
  end
  PM->>PM: commit code, then tests, then "T<N>: done"
  PM->>Owner: report
```

1. **Intake.** The orchestrator asks the owner whether it is a product task (full team) or a technical one (no Analyst or Tester), then asks about scope and acceptance criteria one question at a time, with a recommended answer each time. Nothing is written until the owner confirms the task text.
2. **Design.** The Architect and the Analyst work in parallel and ask each other questions.
3. **Design approval.** The Developer and the Tester review the design from their side ("can I build this without guessing?", "can every scenario be tested through these contracts?"). The orchestrator checks it against the brief and the spec. Three approvals, at most three rounds, then the design is committed. Any later change to the design resets the approvals.
4. **Implementation.** The Developer and the Tester work at the same time in `main`, both against `api.md`. The tests are often written before the code exists.
5. **Review.** The working tree is split into *zones* by owner. For each zone the orchestrator runs the build, snapshots the zone into a patch, and starts two fresh reviewers who must not read each other's report. A zone is committed only with `VERDICT: APPROVED` from both, and only if it still equals the reviewed patch (`zone.sh` checks this).
6. **Done.** A clean `./mvnw verify`, the task marked `[x]`, the logs committed, the panes closed, and a report to the owner.

Agents talk through files, not chat: `tasks/T<N>/comms/questions.md` is an append-only log of questions and answers, and each agent ends every turn with a status line (`DONE`, `WAITING`, `NEEDS_OWNER`, `BLOCKED`). A question nobody in the team can answer goes to the owner through the orchestrator. Every task folder in [`tasks/`](tasks/) keeps the full trail: the brief, the design, the questions, the approvals and every review report.

Scripts in [`.claude/scripts/`](.claude/scripts/):

- `role.sh` starts a role agent in the task's Herdr tab, with its model, sandbox and permissions.
- `wait.sh` waits for roles or a review round, and returns at once when an agent is stuck on a permission dialog.
- `zone.sh` snapshots a zone for review and commits it only if nothing changed since the review.

### Quality gates

- `./mvnw verify`: Spotless formatting, unit tests with 90% line and branch coverage (JaCoCo), SpotBugs with FindSecBugs, PMD, then the Cucumber acceptance tests and integration tests (Failsafe). Any suppression of a SpotBugs or PMD finding needs the owner's approval.
- `./mvnw verify -Pmutation`: PIT mutation testing on the production code with the unit tests only, at least 85%. Coverage shows that a line ran; mutation testing shows that a test would notice if it were wrong.
- Two independent reviews of every patch, from two different model families.

### In numbers

Two and a half weeks (2026-11-15 to 2026-12-01), 231 commits, 41 tasks (19 product tasks and 22 debt and hardening tasks), 186 review reports. About 100 production classes, 70 unit test classes, 15 Gherkin feature files with about 300 scenarios.

## Problems found during development

### In the service

Most of these were found by a real run, a reviewer, or a flaky test, not by the first design.

| Problem | How it was found | Fix |
|---|---|---|
| Ollama's `qwen3` is a thinking model: without `think: false` the answer went to the hidden thinking field and the summary came back **empty** | contract spike against the real server (T3) | `think: false` on every request, empty content is a failure |
| Ollama **silently cuts** a prompt that does not fit `num_ctx` and summarizes the fragment | same spike | chunk size computed from `num_ctx`; the bot compares `prompt_eval_count` with its estimate and fails the job if the prompt was cut |
| Whisper got stuck in **repetition loops** on long videos, replacing about 18 seconds of speech with one sentence repeated 14 to 20 times | 2.5-hour smoke test (T17) | `whisper-server -mc 0` (no previous text as context) |
| Russian audio came out as a garbled **English translation** | 3-hour Russian audiobook (T17) | language auto-detection on the first chunk with speech, then pinned (T19) |
| YouTube served `.m4a` with an **E-AC-3 5.1** track that Telegram's player cannot play | real-video smoke test (T17) | check the codec with `ffprobe`; anything but AAC or MP3 is re-encoded to stereo AAC |
| Downloads by link are a **server-side request forgery** risk: a link or a redirect could point to the LAN or the host | security review (TD14) | every `yt-dlp` request goes through a proxy inside the bot that resolves the name itself and refuses non-public addresses, on redirects and on DNS rebinding too |
| User links leaked into the **logs** through `yt-dlp` error output | review (TD15) | error output is classified, never logged raw |
| YouTube's "**confirm you're not a bot**" refusal was reported to the user as a private video | owner's own use (TD22) | its own failure kind, three quick retries, then the deferred retry |
| An unknown-size stream (HLS) could fill the disk: `--max-filesize` does not stop it | design review (TD17) | a watchdog sums the downloaded file sizes every 250 ms and kills `yt-dlp` above the limit |
| A tap on **Download audio** waited behind whole video jobs in the single queue | owner's own use (TD16) | deliveries got their own small executor; button edits are built from the current state under a per-job lock |
| Spring AI's default client **retries 10 times** and pulled in auto-configuration that needed 11 exclusions | review of the migration (TD12, TD13) | plain `spring-ai-ollama` module, beans built by hand, retries off |
| Flaky tests: a queue position off by one under load, a timeout reported as a generic failure | flaky runs (TD2, TD6, TD20) | real race conditions in production code, fixed there; test-only fixes and automatic reruns were forbidden |

The flaky tests turned out to be the most useful find: three of them were real bugs in production code, two races in `JobQueue` and two competing timers in the Ollama client (`docs/decisions.md`, D5, D25, D26), not test problems.

### In the agent team

The process itself was debugged as much as the code. Each fix is a commit to the role rules or the scripts.

- **Reviewers forgot to write their status files**, so the orchestrator waited out a timeout after the review was long finished. Fix: `wait.sh` judges by what happened (the report exists, the pane is idle), not by what an agent says.
- **Agents got stuck on permission dialogs** and nobody noticed. Fix: `wait.sh` returns at once when an agent is blocked, and the orchestrator shows the dialog to the owner. It never approves a tool prompt itself.
- **The Codex sandbox blocked the Herdr socket**, so Codex roles could not message other agents. Fix: a custom permissions profile, the standard workspace one plus that single socket.
- **A freshly split pane was not ready** and an agent failed to start, leaving a dead pane. Fix: `role.sh` retries three times and cleans up.
- **Scenarios described internal classes** ("transcription runs for the job"), so they tested the code's structure, not its behaviour. Fix: a rule that scenarios work only through the external boundary (Telegram messages, HTTP calls to the mocks, files on disk), and a task to rewrite the old ones with real `ffmpeg` and `yt-dlp` (TD4).
- **The full team was too heavy for technical tasks.** Fix: at intake the owner chooses the task type, and a technical task skips the Analyst and the Tester.
- **A patch could change after it was approved.** Fix: `zone.sh commit` refuses when the zone differs from the reviewed patch, so a new round is needed.
- **Reviews had to stay independent.** Fix: the reviewers start fresh for every round, run in parallel, and may not read each other's report. The orchestrator never forwards one verdict to the other.
- **Agents ran `cd` in compound commands**, which triggered manual approvals. Fix: a rule in `common.md` about where each agent starts and how to give paths.

### Lessons

- A local model needs **contract spikes against the real server** before any design. Two of the worst bugs (an empty answer, a silently cut prompt) were invisible from the docs.
- **Real-world smoke tests found what about 300 scenarios did not**: codecs, repetition loops, translation instead of transcription. They have to run on the longest and oddest inputs, not on a trailer.
- **Two reviewers from different model families** disagree often enough to be worth it. The findings are recorded in `tasks/*/review/`.
- **Enforced ownership** (permissions and sandboxes) works better than asking an agent to stay in its lane.
- **Trust what an agent did, not what it reports.** Status lines are hints; the files and the pane state are the truth.
- The overhead is real: a small fix still costs a design, two approvals and two review rounds. It pays off on concurrency and security work, and is too much for a typo.

## Repository map

```
src/main/java/com/video2podcast/   bot, job, media, transcript, summary, access, storage, config
src/test/java/                     unit tests (Developer)
src/it/java/                       integration and Cucumber tests (Tester)
src/features/                      Gherkin scenarios (Analyst)
tasks/                             plan, task list, and one folder per task with its full trail
docs/decisions.md                  architecture decisions D1–D26
docs/host-setup.md                 host services, API contracts, measurements
.claude/roles/, .claude/skills/orchestrate/, .claude/scripts/   the agent team
SPEC.md, SETUP.md
```

## License

[MIT](LICENSE)
