# Simulated sends: keep test mode apart from real sending

Date: 23/12/2026. Status: approved by Renaud on 23/12/2026, follow-ups in test mode included. His answer to decision 1: **no Bloom
database has ever run with `DRY_RUN=false`**, so V14 converts the past sends into simulations. The answers are at the end.

## Problem

With `DRY_RUN=true` nothing leaves, but Bloom records the email as if it had. `EmailGateway` logs the message and
returns normally, so `SendNextApproved` marks the draft `SENT`, moves the sequence on and logs `EMAIL_SENT`. Consequences:

- **After going live, a follow-up can go to someone who never got the first email**, as a reply to a message that does not exist.
- An email approved in test mode but not processed yet stays `APPROVED`: it would really leave after a restart with
  `DRY_RUN=false`, although it was approved while the page said nothing is sent.
- Simulated sends count in the sent figure, the reply rates, the chart, the figures read by the coach and the daily cap of a mailbox.

## Goal

1. No figure, cap or thread ever treats a simulated send as a real one.
2. Going live never writes to someone on the strength of something that happened in test mode.
3. Test mode stays a full rehearsal: drafts, review, sending window, follow-ups.

Out of scope: the unsubscribe confirmation page, SPF, DKIM, DMARC and mailbox warm-up (README, "Phase 2"), a mode switch in the
interface, a test mode per mailbox or per contact.

## Approaches

| | How | For | Against |
| --- | --- | --- | --- |
| **A. A separate status and event (recommended)** | A simulated email ends as `SIMULATED`, with the event `EMAIL_SIMULATED` | Existing queries on `SENT` and `EMAIL_SENT` become right without being touched. Forgetting a case leaves a simulation out, it never counts one as real | The few places that need the simulated emails must ask for them |
| B. A `simulated` flag on drafts and events | Status stays `SENT`, a column tells the difference | Small migration | Every present and future query must remember the filter. One omission brings the problem back, silently |
| C. Two databases, one for tests | Going live starts on a clean database | Little code, total separation | Loses or duplicates accounts, contacts, dossiers and opt-outs. An opt-out left behind in the test database is a legal risk |

## Design (approach A)

**Rule: a sequence is entirely real or entirely simulated, never both.**

### Sending

- Test mode: `SendNextApproved` keeps the same checks (window, cap, spacing, opt-out), then records the simulation in one
  transaction: draft `SIMULATED`, sequence moved on. No claim, no Message-ID, no thread, no call to the mail gateway.
- Real mode: unchanged, plus one check. A draft whose sequence contains a simulated email is rejected, never sent, and
  the sequence is closed (otherwise the planner would pay for another draft).
- Test mode turned back on after real sends: the drafts of real sequences wait, they are not simulated.
- `EmailGateway` refuses to send in test mode instead of pretending. This is the last barrier. The log keeps the draft id
  only: the text is in the database, and today's log line holds the address and the whole message.
- LinkedIn and phone steps of a simulated sequence: the note mentions an email the person never received, so the page says not
  to send it. Completing the step records `SIMULATED` and no `LINKEDIN_TASK_DONE`.

### Data: migration V14

Statuses and event types are text columns, so new values need no schema change. V14 adds:

- `drafts.simulated_at`. `sent_at` stays empty for a simulation.
- `sending_mode`, a single row: current mode and the date it last changed. It starts as "test".
- The conversion of past records, only if Renaud's answer allows it (see "Simulations already recorded").

New values: draft `SIMULATED`, event `EMAIL_SIMULATED`, sequence `STOPPED_SIMULATION`.

Going back to an older image after V14 is not supported, since the old code does not know these values. `deploy.sh` backs up the
database before each deployment.

### Going live

At the first start with `DRY_RUN=false` while `sending_mode` says "test", the instance that holds the lock does this in one
transaction, before any loop starts:

1. Every sequence with a simulated step that is running, paused or completed becomes `STOPPED_SIMULATION`, and its open drafts are rejected.
2. Every other approved email goes back to review. An approval given while nothing could leave is not an approval to send.
3. `sending_mode` becomes "real", with the date.

If it fails, nothing is changed, no loop starts and `/health` answers `loops`. It is tried again every 30 seconds.

The contacts of step 1 come back to « À démarrer ». Nothing restarts by itself: Renaud starts each sequence with the existing
button, and a new first email is written and reviewed. Opt-outs are kept, whatever the mode they were recorded in.

Rejected alternative: rewinding these sequences to their first step. It would rewrite every first email on the day of going live,
with a paid model call for each, for people Renaud may no longer want to contact.

### Startup guard

- With `DRY_RUN=false`, Bloom refuses to start when `MAILBOXES` is empty (today it starts and silently sends nothing) or when
  `PUBLIC_BASE_URL` is not a public https address (unsubscribe links would be dead).
- No second confirmation variable: after the switch no email is approved, so none can leave before Renaud approves one while the
  page shows « Envois actifs ».

### Caps and figures

| | Real mode | Test mode |
| --- | --- | --- |
| Daily cap and spacing per mailbox | Real sends only (`sent_at`) | Simulations only (`simulated_at`), so the rehearsal keeps the real pace |
| Sent, rates, chart, results per signal, coach | Real sends only | Real sends only, so 0 before going live |
| Matching a reply to its sequence | Real Message-IDs only | Inbox not read, as today |

The writer still sees the earlier emails of the sequence, simulated or not, and still learns from emails corrected by hand.
`EMAIL_SIMULATED` is not added to the coach's event list.

### API, agreed with bloom-design

All the fields below, and the LinkedIn or phone step to skip in a simulated sequence, are confirmed by bloom-design and used in its
document (`2026-12-23-clearer-interface-design.md`, branch `feat/clearer-interface`).

- `Overview.dryRun`: unchanged.
- `Overview.simulated: Int`: simulated sends over the same period as `kpis`.
- `Overview.modeSince: String?`: when the mode last changed, null if it never did. Lets the page explain why emails came back to review.
- `BoardCard.simulated: Boolean = false`: this sequence contains a simulated email. In « À démarrer », it means that the previous
  sequence was a test and the person received nothing.
- `DraftView.fromTestMode: Boolean = false`: the current mode is real and the draft was created before `modeSince`. Computed in
  `ReviewQueue`, so the page can ask to read the email again before approving it.
- `GET /drafts?status=SIMULATED`: existing route, lists the simulated emails.

The wording and the layout belong to the Bloom design project, which is updated before the page.

## Simulations already recorded

**The database cannot tell them from real sends.** Status, event, date, mailbox and form of the Message-ID are identical, and no
migration recorded the mode. There are only outside clues:

- An instance that never had `MAILBOXES` set has recorded no send at all, real or simulated.
- A reply or a bounce read from the inbox proves that the instance ran in real mode, because test mode does not read the inbox. Having none proves nothing.
- Application logs contain "[DRY RUN]" for each simulation, but they rotate.

So it depended on what Renaud knows. He answered that **no database ever ran with `DRY_RUN=false`**. The first case applies, the second
one is kept as a record of what was ruled out:

- **No database ever ran with `DRY_RUN=false`** (applies): V14 converts every `SENT` email to
  `SIMULATED` and its `EMAIL_SENT` events to `EMAIL_SIMULATED`, and clears the Message-IDs and threads. Emails left `FAILED` or
  `SENDING` go back to review, since they never left either (one per step: older duplicates are rejected). V14 stops with an error if a reply or a bounce is recorded, in the
  replies or in the events, because that contradicts the answer.
- **At least one did, or there is a doubt** (ruled out): V14 converts nothing. Old figures stay as they are and may include simulations.
  Going live also closes the sequences that have a send older than V14, so no follow-up relies on them. Their contacts do not come
  back to « À démarrer »: in doubt, they count as already contacted.

## Tests

- `core`, with the fakes: a simulation moves the sequence on and never calls the gateway; it counts in the test cap and not in the
  real one; a real send is refused in a simulated sequence; a real sequence waits in test mode; going live closes, sends back to
  review, and does nothing the second time; an opted-out contact stays opted out; overview, board and task completion.
  Review queue: `fromTestMode` is true in real mode for a draft created before `modeSince`, false for a later one, and always false in
  test mode or when the mode never changed.
- `agents`: the writer receives earlier simulated emails, the coach's rates ignore them.
- `app`: the two startup refusals, the gateway that refuses in test mode, no loop before the switch is done, the new JSON fields.
- `data`, on PostgreSQL: V14 on a database filled with V13 records, the switch rolled back as a whole on failure, cap queries.

## Decisions, answered by Renaud on 23/12/2026

1. Has any Bloom database (local or server) ever run with `DRY_RUN=false`? **No.** V14 converts the past sends, and stops with an
   error if a reply is recorded.
2. Going live closes the simulated sequences and restarts nothing by itself. **Approved.**
3. Emails approved in test mode go back to review when going live. **Approved.**
4. In test mode, sequences keep moving to their follow-ups, which costs model calls. **Approved.**
