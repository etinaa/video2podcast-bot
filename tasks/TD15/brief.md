# TD15 brief

## Owner's words
- "Начни TD15" (2026-11-26). TD15 was drafted from the review of 2026-11-26, finding 2 (yt-dlp stderr with the user's URL is logged at WARN); the owner agreed to all findings ("согласен со всеми пунктами").

## Questions and answers
1. Q: task type? A: Technical (recommended): Architect, Developer, two reviewers; no Analyst, Gherkin or Tester; the log check is unit tests in `src/test`.
2. Q: yt-dlp errors start with the video ID (`ERROR: [youtube] jNQXAC9IVRw: Video unavailable`); mask it too? A: Yes, mask the ID too: the extractor and the reason stay, the video cannot be identified from the log.
3. Q: is the task as shown right? A: "да, записывай".

## Agreed task
See TD15 in `tasks/todo.md`. Type: technical task. Roles: Architect, Developer, reviewer-claude, reviewer-codex. Design review: Developer and orchestrator. The Developer collects the evidence; the orchestrator writes `tasks/TD15/evidence.md` if needed.
