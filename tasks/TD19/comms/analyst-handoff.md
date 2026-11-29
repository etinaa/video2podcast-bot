# Analyst handoff — 2026-11-29

Ready for architect, developer and tester review:

- `tasks/TD19/requirements.md`: R1–R8, acceptance criteria, exclusions and verification ownership.
- `src/features/TD19-pending-access-limit.feature`: 32 concrete cases after expanding outlines, tagged by requirement.
- `tasks/TD19/research.md`: dated repository evidence, official Spring Boot reference and compatibility interpretations.

Key constraints: preserve allowed/pending/cooldown precedence; capacity replies share the existing refusal interval; a freed place permits immediate admission despite a recent refusal; missing owner notifications remain retryable when full; loaded pending records count and are not evicted if a configured limit is lowered.

Verification performed: parsed the new feature using the project's cached Cucumber Gherkin parser (42.0.1), with no parse errors; every expanded case has an R1–R8 tag; all local Markdown links resolve; whitespace check passed. No production code changed. These are syntax/traceability checks, not executed acceptance tests. Tester must implement/adapt glue and run `./mvnw verify`; developer/team must also run `./mvnw verify -Pmutation` as the brief requires.

SPEC configuration/access text needs an update by its owning role. No open owner questions at this handoff. Analyst remains available for requirement or scenario corrections.
