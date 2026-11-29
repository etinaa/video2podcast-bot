# TD22 brief

## Owner's words
- After the TD17 container rebuild (2026-11-29) a YouTube link failed with "This video is private or needs a sign-in."; the log showed yt-dlp's "Sign in to confirm you're not a bot". The owner re-sent the link and it worked. Owner: "Нужно добавить задачу на обработку данного кейса. Если пришел такой отказ, нужно через какое-то время повторить попытку скачивания и обработать запрос".

## Questions and answers
1. Q: task type? A: Technical (owner's choice; Product was recommended). Roles: Architect, Developer, both reviewers; no Analyst, no Tester, no Gherkin.
2. Q: how and when to retry? A: a few quick retries inside the same job, then the existing deferred retry (`deferred-jobs.json`, every `DEFERRED_RETRY_INTERVAL`, up to `DEFERRED_MAX_ATTEMPTS`).
3. Q: what does the user see? A: as for a Whisper/Ollama outage: quick retries are silent (status stays on the download stage); on hand-over to the deferred retry, a message like "YouTube temporarily refused the download. I will try again later."; when attempts are used up, the same final message as for a service outage.
4. Q: include adjacent fixes? A: yes, "private" matched as a whole word in `StderrClassifier`; no extra job-step logging.
5. Q: is the task as shown right? A: "да, записывай".

## Agreed task
See TD22 in `tasks/todo.md`. The number of quick retries and their pauses are the Architect's choice ("3 after 1, 3, 5 minutes" is an example).

## Design review decisions
6. Q (orchestrator, design review): the quick retries hold the single job worker for up to 9 minutes (1, 3, 5 min). A: shorter pauses, default 30 s, 1 min, 2 min (`BOT_CHECK_RETRY_PAUSES=PT30S,PT1M,PT2M`); the rest as designed.
