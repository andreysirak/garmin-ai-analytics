# Retrospective 003 — Autonomous AI Engineering Experiment (Story #84 / PR #92)

**Scope:** [Story #84 — Garmin Chat architecture refactoring and extensible AI analytics](https://github.com/andreysirak/garmin-ai-analytics/issues/84), implementation sub-issues [#85–#91](https://github.com/andreysirak/garmin-ai-analytics/issues/85), and [PR #92](https://github.com/andreysirak/garmin-ai-analytics/pull/92).

**Experiment:** Could a single autonomous coding agent take an entire, pre-specified engineering Story through implementation, tests, automated review, and integration, and return one coherent PR for the project owner's final review **without human approval between stages**?

**Workflow:** Codex in IntelliJ IDEA, authorized for this *specific* Story to create branches, commits and PRs and integrate task work into an isolated story branch. No merge to `main`, deployment, repository permission changes, or issue-status changes were authorized as part of the coding run. This was an explicitly scoped exception to the usual owner-controlled Git workflow in [CONTRIBUTING.md](../../CONTRIBUTING.md), **not** a blanket change in agent permissions.

**Status at the time of writing:** PR #92 is open and unmerged. The autonomous implementation is complete according to the agent's report; the project owner's independent code review and final acceptance are **not yet complete**.

## What worked

- **Specification before delegation.** The owner defined the architectural requirements, Clean Code/SOLID/KISS/DRY constraints, Spring AI boundaries, security and numerical semantics, phased acceptance criteria and stop conditions in Story #84 and its tasks. The agent did not have to invent the product requirements.
- **End-to-end autonomous execution.** The agent reported completing the assignment in about **20 minutes 12 seconds**, producing one integrated PR from `story/84-chat-refactoring` to `main`, with **eight issue-oriented commits**. The PR reported **48 changed files, 901 additions and 717 deletions** at that snapshot.
- **Reviewable implementation narrative.** PR #92 explains before/after architecture, each subtask, decisions, rejected patterns, security boundaries, tests and remaining risks. [ADR 0003](../decisions/0003-chat-analytics-dispatch.md) records why typed Strategy dispatch and Spring DI were chosen rather than unchecked model tool invocation or a generic plugin framework.
- **Useful, bounded architecture changes.** The proposed implementation gives `GarminChatServiceImpl` application orchestration, removes the redundant conversation layer and unused tool path, and separates typed request dispatch, deterministic Garmin scalar analytics, and Spring AI-backed explanation. Only scalar aggregation is enabled.
- **Evidence of verification and self-correction.** The PR reports **68 unit, 105 offline integration, and 35 synthetic PostgreSQL cases** in its final verification, plus standalone evaluation-contract, frontend, infrastructure and documentation checks. GitHub showed **five successful jobs** across its configured workflows. The agent documented fixes discovered during its reviews, including strict JSON textual validation, advisor-scope wording, documentation links and Maven test skipping.
- **Clear boundaries retained.** The report explicitly says that real Ollama inference and deployment were not run; prompts, model settings, fixed SQL and evaluation fixtures were intended to remain unchanged.

These are positive **delivery-process observations**, not independent proof that every architectural decision or business behavior is correct. The final human review is still necessary.

## What didn't work / limitations

- **No intermediate subtask PRs.** The instructions *permitted* but did not *require* PRs from each task branch to the story branch. The agent used issue-oriented commits and one final PR instead. That made the end-to-end delivery fast but reduced per-task GitHub review history, native PR-to-task linkage and visibility on the project board.
- **Issue traceability needed manual cleanup.** The PR description references #79 and #85–#91, but task references alone do not create a separate PR or automatically mark each sub-issue complete. The parent–sub-issue structure and task-status reporting must be maintained explicitly.
- **Review was deferred, not eliminated.** A complete refactor landed as a sizeable **48-file** PR. The human review burden is concentrated at the end; individual checks and staged commits help, but they do not replace review of integration-level behavior.
- **Automated review is not human approval.** The agent reports separate review contexts, but these remain AI-run checks. A genuine independent owner assessment of the design, code and tests remains outstanding.
- **Green CI does not prove natural-language reliability.** Mocked/contract tests and PostgreSQL synthetic tests cannot establish correct responses from a running Ollama model. Live routing and evidence-grounded explanation remain to be verified under [#66](https://github.com/andreysirak/garmin-ai-analytics/issues/66).
- **CI scope is incomplete.** Chat backend source static analysis and wider chat CI are tracked separately in [#71](https://github.com/andreysirak/garmin-ai-analytics/issues/71). Do not equate five successful GitHub jobs with every local verification claim from the PR report.
- **Data-domain independence must be reviewed in code.** New request/handler/evidence contracts are promising, but human review should confirm Garmin-specific validation and assumptions have not merely moved into a different generic-looking class.
- **The usual completion rule still matters.** [CONTRIBUTING.md](../../CONTRIBUTING.md) normally closes tasks after reviewed, merged implementation PRs. For this experiment, the owner may intentionally mark implementation sub-issues completed before the final Story PR is merged; **Story #84 itself stays open** until human acceptance and merge. Record that distinction rather than implying the code was already approved.

A twenty-minute autonomous run demonstrates throughput and workflow feasibility; it does **not yet establish** production quality, end-to-end model correctness, or that human review time has been reduced proportionally.

## How I worked with the agent

I specified the overall outcome, architecture constraints, decomposition and acceptance criteria in GitHub before handing the full Story to Codex. For this particular experiment, I explicitly allowed the agent to work through subtasks without asking me at every stage, use an isolated integration branch, run tests and reviews, and create a final PR.

The agent reported its implementation and verification in [PR #92](https://github.com/andreysirak/garmin-ai-analytics/pull/92). I retained control over reviewing the complete result and deciding whether it may merge into `main`. This was an experiment in **autonomous delivery with human final ownership**, not permission for arbitrary future autonomous changes.

## What we learned

1. **A well-scoped Story can be a useful agent contract.** Explicit constraints, linked tasks and acceptance criteria make it realistic to delegate a complete workflow rather than micromanage every edit.
2. **Autonomy and traceability must be specified separately.** Telling an agent to complete subtasks does not guarantee intermediate PRs or automatic GitHub issue linkage.
3. **Define the final review package upfront.** Before/after design, an ADR, subtask-level change summaries, exact test commands, limitations and a human review route are valuable deliverables in their own right.
4. **A fast implementation can still create a large review.** AI changes where the effort occurs; it does not remove the need to validate behavioral compatibility, maintainability and architecture.
5. **Framework and domain boundaries need targeted review.** Especially check Spring AI version compatibility, strict model-output validation, deterministic query execution, date/coverage semantics, concurrency, and the new operation extension seam.
6. **Distinguish verification layers.** Unit tests, offline application integration, synthetic PostgreSQL tests, GitHub CI, live Ollama evaluation and deployed end-to-end tests prove different things.
7. **Keep autonomy narrowly authorized.** A Story-specific permission to branch, commit and create a PR should not change the default project-wide requirement for explicit consent to Git writes or merging.

## Actions for the next autonomous Story

1. **Require intermediate PRs only if per-task review history is a goal.** If so, explicitly require `task/<issue> → story/<story>` PRs, review/checks, squash integration into the story branch and an issue link for each. Do not retroactively fabricate PRs for Story #84.
2. **Make issue lifecycle explicit.** Require a final mapping of Story, sub-issues, commits and PRs; track `implementation complete` separately from `accepted/merged`. Leave the parent Story open until its Definition of Done is satisfied.
3. **Preserve a single final human gate.** An agent may complete internal stages autonomously, but no push or merge to `main` occurs without the owner's separate approval.
4. **Make regression proof part of the contract.** Report exactly which checks ran and passed, what was skipped, and which tests use synthetic or live systems. Do not weaken assertions or alter prompts/evaluation expectations to manufacture a pass.
5. **Review the new architecture rather than trusting the write-up.** Walk the main service, router, dispatcher, Garmin scalar handler, Spring AI adapter, evidence mapping and corresponding tests before acceptance.
6. **Run real Ollama and practical end-to-end checks before claiming the chat experience is reliable.** Coordinate with #66; do not make real-model tuning a hidden part of structural refactoring.
7. **Record deviations and follow-up work transparently.** Use ADRs, retrospective notes and separate issues for shortcomings; do not silently expand scope or mark unverified behavior as complete.

## Follow-up / current review gate

- [PR #92](https://github.com/andreysirak/garmin-ai-analytics/pull/92) — integrated code and agent's verification report; **human review pending**.
- [Story #84](https://github.com/andreysirak/garmin-ai-analytics/issues/84) — remains open until the owner accepts the result and the final PR is merged.
- [#79](https://github.com/andreysirak/garmin-ai-analytics/issues/79) — existing test-separation issue, independently tracked.
- [#66](https://github.com/andreysirak/garmin-ai-analytics/issues/66) — live Ollama reliability and natural-language correctness.
- [#71](https://github.com/andreysirak/garmin-ai-analytics/issues/71) — additional Chat CI and static analysis.

This retrospective records the **experiment and process lessons at the pre-merge stage**. It should be revisited after the project owner's actual code review and merge decision, including any regressions found.