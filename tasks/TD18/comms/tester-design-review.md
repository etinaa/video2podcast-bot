# TD18 tester design review — step 1

Reviewed 2026-11-29: brief, todo entry, SPEC, plan, requirements, research, components, data-flow, flows, api, Analyst handoff, revised T8/T9/T11/T19 features, and relevant existing src/it harness/steps.

## Testability

- R1: `ProcessRunner` argument journaling can prove a single source-to-segment invocation, separate source/output arguments, PCM conversion and 600-second segmentation. Held Whisper requests provide a stable observation point for chunk format/content, source hashes and absence of `audio.wav` before cleanup. `toChunks` exposes sorted paths and failures for Developer unit checks; no extra production seam is needed.
- R2: existing WireMock multipart journals and transcript assertions preserve playback order, retry/progress/language behavior, final remainders and all 18 three-hour chunks. First-inference snapshots support the pending-answer byte-preservation assertion. Completed transcripts and absent chunks support success cleanup checks; ProcessRunner injection supports nonzero exits, timeout and no-output failures with existing safe replies.
- R3: the revised features retain their existing scenario blocks. Removing obsolete second-stage example rows matches the one-operation contract. The two existing no-output scenarios intentionally converge on the same failure setup. No new acceptance scenario is required.
- The manual continuity scenario can compare concatenated decoded chunk samples with an independently decoded source reference outside the job directory. It remains excluded by the existing `not @manual_media` default; ordinary verify alone does not establish sample continuity.

## Step 2 implementation notes

- Change PipelineWorld's process-stage detection and fixture output to a single `chunks` stage, recognized by `-f segment`; preserve acquisition failure behavior and other process users.
- Update PipelineSetupSteps' output-fixture restriction and MediaAssertionSteps' pair/single file, command, codec and pending-preservation assertions. New held-Whisper checks must await the held request rather than wait for job completion.
- Preserve source and all-chunk hash checks, full recording duration checks and transcript/multipart byte assertions. Do not merely rename old steps while retaining two-call mock behavior.
- RetentionAssertionSteps.liveFiles also hard-codes `audio.wav` for an existing T14 live-transcription scenario. Analyst confirmed in A: Q-tester-1 (and clarified requirements.md) that step 2 updates only this assertion to source + chunks, preserving liveUnchanged() and every snapshot byte check, without editing T14 Gherkin. RetentionSupport already writes the segment target from the supplied output pattern and captures live files dynamically.
- SummaryFlowIT's post-success absence check for `audio.wav` and `chunks` is still compatible with the new design; absence is expected in both cases.
- api.md's scenario table has historical line numbers and wording about adding/merging checks. Apply the current requirements and actual revised features: reuse the existing no-output cases, retain scenario blocks, and collapse only obsolete process-stage examples.

## Review state

No blocking production-contract defect found. Q-tester-1 is resolved by Analyst confirmation; no open questions. Tester approves the design. No tests or production files changed; no build or mutation run performed in this design-only step.

Re-reviewed after the approval reset: the current requirements include the agreed Q-tester-1 clarification. It preserves all snapshot byte checks and leaves T14 Gherkin unchanged. No new design questions; approval renewed.
