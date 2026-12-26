-- Test mode (DRY_RUN=true) recorded its simulations exactly like real sends. They get their own status, date and
-- event, and the database remembers the mode it was last used in, so that going live is noticed at startup.

-- Nothing in the records tells a past simulation from a real send. The owner stated on 2026-12-23 that no database
-- ever ran with DRY_RUN=false, so every past send is converted below. An inbox is only read in real mode: a recorded
-- reply contradicts that statement, and everything stops here, unchanged, rather than erase real sends.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM replies) OR EXISTS (SELECT 1 FROM events WHERE type IN ('REPLY_RECEIVED', 'BOUNCED')) THEN
        RAISE EXCEPTION 'V14 arrêtée, rien n''a été modifié : une réponse est enregistrée, donc cette base a servi avec DRY_RUN=false et ses envois ne sont pas tous des simulations. Voir docs/superpowers/specs/2026-12-23-simulated-sends-design.md';
    END IF;
END $$;

ALTER TABLE drafts ADD COLUMN simulated_at TIMESTAMPTZ;
CREATE INDEX drafts_mailbox_simulated_idx ON drafts (mailbox, simulated_at);

CREATE TABLE sending_mode (
    id    INT PRIMARY KEY DEFAULT 1 CHECK (id = 1), -- a single row
    mode  TEXT NOT NULL,                            -- TEST or REAL
    since TIMESTAMPTZ                               -- last change, NULL when the mode never changed
);
INSERT INTO sending_mode (mode) VALUES ('TEST');

UPDATE drafts
SET status = 'SIMULATED', simulated_at = coalesce(sent_at, decided_at, created_at), sent_at = NULL, message_id = NULL
WHERE status = 'SENT';
UPDATE events SET type = 'EMAIL_SIMULATED' WHERE type = 'EMAIL_SENT';
UPDATE enrollments SET thread_message_id = NULL WHERE thread_message_id IS NOT NULL;

-- A simulation interrupted by a stop was left SENDING, then FAILED ("check the sent folder"): it never left either.
-- One draft per step goes back to review, the newest. The others are rejected first: only one may be open.
UPDATE drafts d
SET status = 'REJECTED', message_id = NULL
WHERE d.status IN ('FAILED', 'SENDING')
  AND EXISTS (
      SELECT 1 FROM drafts o
      WHERE o.enrollment_id = d.enrollment_id AND o.step_index = d.step_index AND o.id <> d.id
        AND (o.status IN ('PENDING_REVIEW', 'APPROVED', 'SIMULATED', 'TASK_DONE')
             OR (o.status IN ('FAILED', 'SENDING') AND o.id > d.id))
  );
UPDATE drafts
SET status = 'PENDING_REVIEW', message_id = NULL, mailbox = NULL, decided_at = NULL,
    send_attempts = 0, next_attempt_at = NULL, last_error = NULL
WHERE status IN ('FAILED', 'SENDING');
