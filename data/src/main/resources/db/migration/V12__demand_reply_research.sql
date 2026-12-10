-- What Bloom looked up before writing a reply: kind, summary and link of each finding (JSON list). Only that:
-- the content shown to the writer (an app description, a cited page, a web snippet) is never stored.
ALTER TABLE demand_replies ADD COLUMN research TEXT NOT NULL DEFAULT '[]';
