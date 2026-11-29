# TD17 brief

## Owner's words
- "начни TD17" (2026-11-29). TD17 was drafted from the review of 2026-11-26, findings 8 and 9.

## Questions and answers
1. Q: task type? A: Product task (recommended): the full team, the Analyst with Gherkin scenarios for the size limit and the kept failure messages, the Tester with functional tests.
2. Q: what does the user see when the file is larger than `MAX_DOWNLOAD_SIZE`? A: a message that names the limit, like the duration one: "The video file is larger than 2 GB." (the number comes from `MAX_DOWNLOAD_SIZE`). No retry button, no deferred retry.
3. Q: what happens when the size is not known before the download (for example HLS)? A: download, but stop as soon as the downloaded data passes the limit, with the same message and the files removed. The disk is always protected.
4. Q: is the task as shown right? A: "да, записывай".

## Agreed task
See TD17 in `tasks/todo.md`.
