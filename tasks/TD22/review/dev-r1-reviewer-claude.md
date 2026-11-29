VERDICT: APPROVED

## Findings
- [Suggestion] src/main/java/com/video2podcast/media/StderrClassifier.java:308 - `confirm you.{1,3}re not a bot` also matches "confirm you are not a bot" (the developer's noted deviation). It follows api.md literally and is harmless: that text only appears in the bot-check refusal. `you(?:'|’)re` would be stricter, but nothing needs it.
- [Suggestion] src/main/java/com/video2podcast/job/PipelineService.java:265 - the surviving PIT mutant is the retry log text. The log is not part of the contract, so no test is needed.
- [Suggestion] The quick retries hold the single job worker for up to 3.5 minutes, and a deferred retry repeats them. This is documented in host-setup.md and agreed in the brief (Q6), so it needs no change.

## Requirements
- Bot check is its own kind, not PRIVATE: met - BOT_CHECK is tested first in StderrClassifier, and the text with "sign in" still gives BOT_CHECK (tests for plain, curly apostrophe and upper case).
- Quiet quick retries in the same job: met - PipelineService.download retries only BOT_CHECK, waits the configured pauses, makes no progress call, logs without the URL, and the directory is deleted on exit. The interrupt keeps the flag and gives FAILED.
- Hand-over to the deferred queue and user texts: met - isDeferrable is used in UrlMessageHandler and DeferredJobRunner; PARKED_BOT_CHECK is shown on parking; the give-up text is shared with outages; the unparkable case gives the BOT_CHECK message.
- Any other failure during a retry ends the job with its own message: met - covered by tests.
- "private" as a whole word, not in paths: met - lookarounds exclude `\w`, `/` and `\`. The test and the changed URL in YtDlpClientTest are consistent with this.
- Config: met - Jobs.botCheckRetryPauses is copied, null gives an empty list, negatives are rejected with the api.md message, the default is PT30S,PT1M,PT2M in application.yml, and .env.example and host-setup.md are updated. SPEC.md is committed separately by the orchestrator. D22 is in decisions.md.
- Design (api.md): met - Pause, the package-private constructor delegate, and the public signature are as designed.
