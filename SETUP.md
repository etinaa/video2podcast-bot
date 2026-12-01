# Setup

How to install, configure, run and test video2podcast-bot. The product is described in `SPEC.md`; the host services, their API contracts and the measurements are in `docs/host-setup.md`.

The bot runs in a Podman container. Whisper (transcription) and Ollama (summary) run on the macOS host, because containers on macOS have no GPU access. The bot talks to Telegram by long polling, so no port is published and nothing is exposed to the internet.

## Prerequisites

- macOS on Apple silicon. Verified on an M3 Max with 64 GB.
- JDK 27. Maven is not needed: use the wrapper `./mvnw` (Maven 3.10.0).
- Homebrew packages: `whisper-cpp`, `ollama` (or the Ollama desktop app), `ffmpeg`, `yt-dlp`, `podman`, `podman-compose`.
- A Telegram bot token from [@BotFather](https://t.me/BotFather) and your own numeric Telegram user id.
- Disk: about 20 GB for `qwen3:32b`, 1.5 GB for the Whisper model, and up to `MAX_DOWNLOAD_SIZE` (2 GB) per job in the work directory.
- Memory: `qwen3:32b` with `num_ctx` 8192 takes about 22 GB. On a smaller machine use a smaller model (for example `qwen3:14b`) and set `OLLAMA_MODEL`.

`ffmpeg` and `yt-dlp` on the host are needed for local runs (`./run.sh`) and for the integration tests. The container image has its own copies.

## Host services

Install them once:

```bash
brew install whisper-cpp ffmpeg yt-dlp
brew install ollama              # or the Ollama desktop app
ollama pull qwen3:32b            # about 20 GB

mkdir -p ~/models/whisper
curl -L --fail -o ~/models/whisper/ggml-large-v3-turbo.bin \
  https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo.bin   # about 1.5 GB
```

Start them (Ollama listens on `127.0.0.1:11434` by default):

```bash
brew services start ollama       # or open the app
whisper-server -m ~/models/whisper/ggml-large-v3-turbo.bin --host 127.0.0.1 --port 8081 -l auto -t 8 -mc 0
```

Both flags matter: `-l auto` is needed for Russian videos, and `-mc 0` stops repetition loops on long videos. See `docs/host-setup.md` for the reasons.

Check that both answer:

```bash
curl -s http://127.0.0.1:8081/ -o /dev/null -w "%{http_code}\n"   # 200
curl -s http://localhost:11434/api/tags                           # lists qwen3:32b
```

## Configuration

```bash
cp .env.example .env
```

Set the two required values:

| Variable | Value |
|---|---|
| `TELEGRAM_BOT_TOKEN` | the token from @BotFather |
| `ADMIN_USER_ID` | your numeric Telegram id (the owner). If you don't know it, start the bot with any number and send it `/whoami` |

Everything else has a working default in `src/main/resources/application.yml`, and `.env.example` lists every variable with its default and meaning: model and context size, timeouts, the 3-hour duration limit, the 2 GB download limit, job retention, retries during an outage and on YouTube's bot check, and the pending access request limit.

- `.env` is ignored by git. Never commit real values.
- The defaults for Whisper and Ollama point to `host.containers.internal`, which is right for the container. `./run.sh` uses the `dev` profile, which switches them to `localhost` and the data and work directories to `./data` and `./work`. Do not copy `localhost` addresses into a `.env` that the container reads.
- `TELEGRAM_ENABLED=false` starts the bot without the Telegram connection, for diagnostics.

## Run

Only one bot may poll Telegram per token: stop `./run.sh` before you start the container, and the other way round.

### Locally

```bash
./run.sh
```

It loads `.env`, checks the two required values and runs `./mvnw spring-boot:run` with the `dev` profile. Extra arguments go to Maven, for example `./run.sh -Dspring-boot.run.arguments=--debug`.

In IntelliJ IDEA: open `pom.xml` as a project, set the SDK to JDK 27, and run the Spring Boot application class with the `dev` profile and the variables from `.env`.

### In a container

One-time Podman setup:

```bash
brew install podman podman-compose
podman machine init --cpus 8 --memory 6144
podman machine start
```

Build, start and stop:

```bash
podman machine start                              # once per boot
podman compose up -d --build --force-recreate     # build the image and (re)start the bot
podman compose logs -f bot                        # follow the logs
podman compose down                               # stop; the volumes stay
```

`--force-recreate` is needed after a code change: without it `podman-compose` keeps the old container when only the image changed.

The `work` volume (`/work`) holds the job files and is cleaned by the bot. The `data` volume (`/data`) holds `allowed-users.json` and `deferred-jobs.json`. The queue file contains user links, so do not share it.

When YouTube downloads start to fail after a site change, refresh `yt-dlp` in the image:

```bash
podman compose build --build-arg YT_DLP_REFRESH=$(date +%s)
podman compose up -d --force-recreate
podman compose exec bot yt-dlp --version
```

### Startup check

At start the bot logs one line per host service and starts anyway:

```
Health check: whisper reachable
Health check: ollama reachable
```

## First use

1. Send `/whoami` to the bot. It replies with your Telegram id; it must equal `ADMIN_USER_ID`.
2. Send a video link, for example `https://www.youtube.com/watch?v=jNQXAC9IVRw`. The bot shows progress, then the summary with the **Download audio** and **Download transcript** buttons.
3. To let someone else in, they send `/start` and you get an access request with **Approve** and **Deny** buttons. You can also use `/allow <id>`, `/deny <id>` and `/users`.

Videos must be in English or Russian and at most 3 hours long. Working files are deleted one hour after the summary, or when both files have been delivered.

## Tests

| Command | What it runs | Needs |
|---|---|---|
| `./mvnw verify -Dno-it` | unit tests (`src/test/java`), 90% JaCoCo gate, Spotless, SpotBugs, PMD | JDK 27 |
| `./mvnw verify` | the above plus the integration and Cucumber acceptance tests (`src/it/java`, `src/features/*.feature`) | also `ffmpeg` and `yt-dlp` on the host |
| `./mvnw verify -Pmutation` | the above plus PIT mutation testing, fails below 85% | see `docs/architecture/mutation-testing.md` |
| `./mvnw test -Dtest=AudioPreparerTest` | one unit test class | JDK 27 |
| `./mvnw spotless:apply` | formats the code (google-java-format) | |

None of the tests need Telegram, Whisper or Ollama: the HTTP services are replaced by WireMock with responses captured from the real servers (`src/test/resources/fixtures/`).

A manual end-to-end check needs the host services and a real bot token: run the bot and send it a short English video and a short Russian one.

## Troubleshooting

- **`Missing .env` or `TELEGRAM_BOT_TOKEN is not set` from `./run.sh`:** copy `.env.example` to `.env` and fill in the required values.
- **`ADMIN_USER_ID in .env must be a number`:** use the numeric id from `/whoami`, not the `@username`.
- **The bot stops at start on a setting:** a value in `.env` is invalid, for example `MAX_PENDING_REQUESTS` is not a positive integer, `MAX_DOWNLOAD_SIZE` is zero or negative, or `BOT_CHECK_RETRY_PAUSES` has a negative duration.
- **Telegram conflict error (`terminated by other getUpdates request`):** another instance polls with the same token. Stop `./run.sh` or the container.
- **`Health check: ... unreachable`, or "Service temporarily unavailable. We will send the result after it recovers.":** `whisper-server` or Ollama is not running. Start it; parked links are retried every `DEFERRED_RETRY_INTERVAL` (2 hours).
- **The container cannot reach the host services:** bind `whisper-server` with `--host 0.0.0.0`, start Ollama with `OLLAMA_HOST=0.0.0.0`, and restrict the ports with the macOS firewall.
- **Every link fails with "This link is not a supported video.":** the host DNS answers with fake IPs from `198.18.0.0/15` (some VPN and proxy tools do this), so the bot's egress guard treats every host as internal. Turn that mode off.
- **"YouTube temporarily refused the download.":** YouTube's bot check. The bot retries on its own; if it keeps happening, refresh `yt-dlp` (see above).
- **The summary step fails:** `OLLAMA_MODEL` names a model that Ollama does not have. Pull it with `ollama pull <model>`, and check with `curl -s http://localhost:11434/api/tags`.
- **Russian audio comes out as an English translation:** `whisper-server` was started with `-l en`. Use `-l auto`.
- **Slow answers:** normal. A 2.5-hour video takes about 15 minutes on an M3 Max, mostly in the summary step.
