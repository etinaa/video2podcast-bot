# TD21 brief

## Owner's words
- On the reviewer's suggestion to add an idle timeout to the proxy: "да, добавь и начни реализацию" (2026-11-26).

## Questions and answers
- Q (orchestrator): add the idle-timeout task to the backlog as drafted (technical, no Tester)? A (owner): yes, add it and start the implementation.

## Agreed task
Type: technical task. Roles: Architect, Developer, reviewer-claude, reviewer-codex. No Analyst, no Tester, no Gherkin. Design review: Developer and orchestrator.

See `tasks/todo.md`, TD21: after the client half-closes a tunnel in `EgressProxy`, the upstream read gets a 30-60 s timeout; on the timeout both sockets close and the slot is freed. A unit test in `EgressProxyTest`; `./mvnw verify -Dno-it`.

Sequencing: TD21 changes `EgressProxy`, committed in TD14 (faa5eaa). The Developer starts after the TD14 test zone is committed, so TD14's full verify and review run on a stable `src/main`.
