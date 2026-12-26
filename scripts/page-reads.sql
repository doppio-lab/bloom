-- Would Firecrawl, which runs the JavaScript of a page, be worth paying for? Read only, to run by hand:
--   docker compose exec -T db psql -U bloom bloom < scripts/page-reads.sql
--
-- Over the last 14 days, the accounts whose home or careers page the research asked for, each counted once.
--   need_javascript      a page nearly empty (under 200 characters) even before its menus and footer were removed,
--                        or whose main area was: only its menus had text (emptyMain)
--   emptied_by_cleaning  any other page nearly empty after that: look at it by hand, it can still be a JavaScript page
--   nearly_empty         one or the other: when only this one reaches 15 %, the query does not conclude
--   refused, unreadable  an error status, or no usable answer: Firecrawl is not expected to change that
-- An account can be in several of these columns. PageReadRepositoryTest runs this file.
WITH reads AS MATERIALIZED (
    SELECT e.account_id, e.payload::jsonb AS page, regexp_replace(lower(a.domain), '^www\.', '') AS domain
    FROM events e
    JOIN accounts a ON a.id = e.account_id
    WHERE e.type = 'PAGE_READ' AND e.occurred_at >= now() - interval '14 days'
), addresses AS (
    SELECT account_id, page, domain, regexp_replace(lower(page ->> 'url'), '^https?://(www\.)?', '') AS address
    FROM reads
), main_pages AS (
    SELECT account_id, page ->> 'result' AS result,
           (page ->> 'charsBefore')::int < 200 OR coalesce((page ->> 'emptyMain')::boolean, false) AS javascript
    FROM addresses
    WHERE rtrim(address, '/') = domain
       -- The careers words of SiteLinks.kt, looked for around the domain name and never in it
       OR replace(address, domain, '') ~ 'carri[eè]re|career|recrut|\yjobs?\y|emploi|rejoindre|rejoignez|join-?us|hiring|\ytalents?\y'
), per_account AS (
    SELECT account_id,
           bool_or(result = 'NEARLY_EMPTY' AND javascript) AS need_javascript,
           bool_or(result = 'NEARLY_EMPTY' AND NOT javascript) AS emptied_by_cleaning,
           bool_or(result = 'NEARLY_EMPTY') AS nearly_empty,
           bool_or(result = 'REFUSED') AS refused,
           bool_or(result = 'UNREADABLE') AS unreadable
    FROM main_pages
    GROUP BY account_id
), totals AS (
    SELECT count(*) AS accounts,
           count(*) FILTER (WHERE need_javascript) AS need_javascript,
           round(100.0 * count(*) FILTER (WHERE need_javascript) / nullif(count(*), 0), 1) AS need_javascript_percent,
           count(*) FILTER (WHERE emptied_by_cleaning) AS emptied_by_cleaning,
           count(*) FILTER (WHERE nearly_empty) AS nearly_empty,
           count(*) FILTER (WHERE refused) AS refused,
           count(*) FILTER (WHERE unreadable) AS unreadable
    FROM per_account
)
SELECT totals.*,
       CASE
           WHEN accounts < 50 THEN 'fewer than 50 accounts: too early to tell'
           WHEN need_javascript * 100 >= accounts * 15 THEN '15 % reached: Firecrawl is worth a trial'
           WHEN nearly_empty * 100 >= accounts * 15 THEN 'undecided: look at the pages emptied by the cleaning first'
           ELSE 'under 15 %: Firecrawl is not needed'
       END AS verdict
FROM totals;
