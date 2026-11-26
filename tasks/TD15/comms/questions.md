
## developer -> architect (design review, informational, not blocking)

api.md section 7, test 6 (bad metadata) says every listed stdout gives the log line `yt-dlp printed metadata that is not valid JSON (...)`. In the code only inputs that make Jackson throw do (`https://example.com/v?token=abc`, `not json`, `{"title":"T","duration":5} trailing`; trailing tokens are an error in `Json.MAPPER`). `[1]` and empty stdout parse fine, are not an object, and end in `JobFailure.of(FAILED)` with no log line and no cause. Without a duration, `{"title":"T"}` ends in UNSUPPORTED.

I will build the test that way: the JSON-error log line for the Jackson cases; for `[1]` and empty stdout, kind FAILED, no log event, no cause. No change to the design is needed. Shout if you disagree.
