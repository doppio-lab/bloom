# Simulated sends Implementation Plan

> **For agentic workers:** Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Record a simulated send (`DRY_RUN=true`) as a simulation, and make going live safe.

**Architecture:** A simulation gets its own draft status, event and date. What concerns simulations lives behind a new port,
`SimulatedSendRepository`, so `DraftRepository` keeps speaking of real sends only and `agents/` hardly changes. A new use case,
`SwitchSendingMode`, runs once before the loops when the mode differs from the one recorded in the database.

**Tech Stack:** Kotlin, Koin, Ktor, Exposed, Flyway, PostgreSQL (Testcontainers), `kotlin.test`.

**Spec:** `docs/superpowers/specs/2026-12-23-simulated-sends-design.md`. Read it first.

## Global constraints

- Never start the application or the local database: V14 would apply to real data. PostgreSQL through Testcontainers only.
- Do not touch `index.html`. In `agents/`, only the line of `WriterAgent` that reads the earlier emails, and its test.
- No em dash. English comments. No commit, no push.
- Each task: test first, seen failing, then the code. The build is green at the end of each task.

## Review focus

- A draft approved in test mode, not processed, then a restart in real mode: it must go back to review.
- A simulated sequence already COMPLETED when going live: its contact must come back to « À démarrer ».
- Real sends, then back to test mode: the follow-up of a real sequence must wait, and not hold up the others.
- The switch failing halfway: nothing changed, no loop started, `/health` says so.
- V14 on a database with a FAILED draft and another open draft on the same step: the unique index must not make it fail.

## Tasks

### Task 1: startup guard

`BloomConfig.from`: with `DRY_RUN=false`, refuse an empty `MAILBOXES` and a `PUBLIC_BASE_URL` that is not https on a public host name.

- [x] Tests in `BloomConfigTest`: both refusals, the same values accepted in test mode, a valid real configuration.
- [x] Code: `requireRealSendingReady(mail: MailConfig)` in `Env.kt`.

### Task 2: values, migration V14 and repositories

- Core: `DraftStatus.SIMULATED`, `EnrollmentStatus.STOPPED_SIMULATION`, `EventType.EMAIL_SIMULATED`, `SendingMode { TEST, REAL }`,
  `SendingModeState(mode, since: Instant?)`, `Draft.createdAt: Instant?` (not serialized).
- Ports: `SendingModeRepository` (`current`, `record`) and `SimulatedSendRepository` (`recordSimulated(draft, mailbox, now): Boolean`,
  `isSimulated(enrollmentId)`, `simulatedEnrollmentIds()`, `closedContactIds()`, `simulatedTodayBy`, `lastSimulatedAt`,
  `simulatedMailboxOf`, `closeSimulatedSequences(): Int`, `reopenApprovedEmails(): Int`), with their fakes.
- [x] `SimulatedSendsMigrationTest`: V13 records of every kind, a LinkedIn step, FAILED and SENDING drafts, a refusal when a reply exists.
- [x] `SimulatedSendRepositoryTest`, `SendingModeRepositoryTest`, `SchemaTest`, `SequenceRepositoryTest` (`enrolledContactIds`).
- [x] Code: V14, the two Exposed repositories, Koin bindings.

### Task 3: sending in test mode

- [x] `SendNextApprovedTest`: simulation instead of a send, own cap and spacing, a real sequence waits, a simulated sequence is closed in real mode.
- [x] `MailTest`: the gateway refuses to send in test mode.
- [x] Code: `SendNextApproved(..., simulations, dryRun)`, `EmailGateway.send`.

### Task 4: what the API shows

- [x] `CompleteTaskTest` (a step of a simulated sequence is skipped), `GetBoardTest`, `GetOverviewTest`, `ReviewQueueTest`, `RoutesTest`.
- [x] Code: `CompleteTask.Result.SKIPPED`, `BoardCard.simulated`, `Overview.simulated` and `modeSince`, `DraftView.fromTestMode`.

### Task 5: going live

- [x] `SwitchSendingModeTest` (core), a rollback test on PostgreSQL, `SchedulerTest` (no loop before the switch, health reports a failure).
- [x] Code: `SwitchSendingMode`, called by `Scheduler` once it holds the lock and before any loop. A failure is retried every 30 s.

### Task 6: writer, documentation, full build

- [x] `WriterAgentTest`: a follow-up sees the earlier simulated email.
- [x] README (going live, `DRY_RUN`), `.env.example`, `marketing/claims-audit.md` (evidence only, no verdict).
- [x] `./gradlew build`.
