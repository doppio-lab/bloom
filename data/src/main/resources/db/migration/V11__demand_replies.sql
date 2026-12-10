-- Replies Bloom prepares for a marketplace demand. The owner copies one and pastes it on the platform:
-- Bloom posts nothing. The text of the request is still not stored (see V4), only what was written from it.
-- A reply goes with its demand: dismissed demands keep it until the 90-day purge deletes both.
CREATE TABLE demand_replies (
    demand_key    TEXT PRIMARY KEY REFERENCES demands(key) ON DELETE CASCADE,
    understanding TEXT NOT NULL,              -- who the client is and what they want
    angle         TEXT NOT NULL,              -- the one idea proposed for this project
    body          TEXT NOT NULL,              -- the text to paste
    cautions      TEXT NOT NULL DEFAULT '[]', -- what to know before pasting (JSON list)
    reference_key TEXT,
    guard_report  TEXT NOT NULL DEFAULT '[]',
    basis         TEXT NOT NULL,              -- PAGE or PASTED: where the text of the request came from
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

ALTER TABLE demands
    -- Tries that left no reply, so a failing demand is not retried at every pass
    ADD COLUMN reply_attempts     INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN reply_attempted_at TIMESTAMPTZ,
    ADD COLUMN reply_outcome      TEXT,       -- NO_TEXT, WRITER_FAILED or BUDGET
    ADD COLUMN reply_error        TEXT,
    -- Set when the page of the project said it no longer takes offers (only with page reading on)
    ADD COLUMN closed_at          TIMESTAMPTZ,
    ADD COLUMN closed_as          TEXT,       -- IN_PROGRESS, CLOSED or GONE
    -- The page of a project is read once: this remembers that it was
    ADD COLUMN page_read_at       TIMESTAMPTZ;
