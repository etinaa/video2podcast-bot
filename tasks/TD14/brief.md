# TD14 brief: block internal addresses (SSRF)

**Type:** technical task with the Tester (owner, 2026-11-26). Roles: Architect, Developer, Tester, reviewer-claude, reviewer-codex. No Analyst and no Gherkin scenarios: the Tester writes `*IT` functional tests in `src/it` from the Acceptance. The design review is done by the Developer, the Tester and the orchestrator.

## Owner's words

> Creat ticker after review. (with a pasted review of src/main, 10 findings)
> согласен со всеми пунктами
> start TD14

## Source: review finding 1 (verified by the orchestrator, 2026-11-26)

`media/UrlValidator.java` checks only how the host is written. A DNS name is never resolved, so `169.254.169.254.nip.io` passes; yt-dlp follows redirects to internal hosts; `isForbiddenAddress` misses some ranges (`0.0.0.0/8` beyond `0.0.0.0`, `198.18.0.0/15`, multicast, `240.0.0.0/4`). The bot is private (allowlist), so the attacker is an approved user or a hijacked approved account; the host runs Ollama, whisper-server and other containers, which are internal targets.

## Questions and answers

- **Q (orchestrator):** Product or technical? Recommended: technical with the Tester. **A (owner):** Technical + Tester.
- **Q (orchestrator):** Close DNS rebinding too? yt-dlp resolves the name again after the bot's check; closing it needs the check at connect time (for example a filtering proxy inside the bot), which also covers redirects. Recommended: yes. **A (owner):** Yes, close it.
- **Q (orchestrator):** Record TD14 as drafted (size L)? **A (owner):** Yes, as shown.

## Agreed task

See TD14 in `tasks/todo.md` (Backlog).
