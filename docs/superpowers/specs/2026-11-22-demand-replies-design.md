# Prepared replies to Codeur demands: design

Date: 2026-11-22. Status: approved by the owner, implemented on the branch `demand-replies`.

## Intent

The Demandes view lists requests published on Codeur. A card could only link to the platform or be dismissed.
The owner wants Bloom to prepare, for each demand, a personalised reply they copy and paste on Codeur themselves.
A reply must show that the client and the need were understood, propose one idea that would make the project
succeed, then present Doppio Lab and why us: we deliver fast, at a fair price, we build products for mobile, and
AI-assisted development is our speciality, with senior expertise keeping quality high.

## Goals, non-goals, anti-goals

- Goals: a reply ready to paste on each demand card, with what Bloom understood, the angle it chose and what to
  know before pasting. Works for the demands in the list and for the next ones.
- Non-goals: posting on Codeur, filling the amount or the deadline of an offer, editing the reply in Bloom.
- Anti-goals: a reply that claims a technology Doppio does not practise, a price or a deadline of our own, a link
  or a contact detail that leaves the platform, storing what the client wrote.

## Constraints found while exploring

- The Codeur feed gives a truncated title, a budget band, categories and a link. The text of a request is on the
  public page of the project only, and is deliberately not stored (migration V4).
- robots.txt allows a project page, but Codeur's legal notice forbids automated requests without its
  authorisation.
- Some requests carry traps: an imposed technology (Flutter, React Native, FlutterFlow), "freelance only", a
  refusal of replies written by AI, an empty description, a budget of 1 500 EUR.

## Approaches

1. **The 18 replies written once, outside Bloom.** Fast, no code, nothing for the next demands. Not chosen.
2. **Replies in Bloom, text pasted by the owner.** No request to Codeur beyond the feed. Nothing is prepared
   in advance.
3. **Replies in Bloom, page of the project read automatically.** Fully automatic, against Codeur's legal notice
   without its agreement, and no fallback when a page cannot be read.

Chosen by the owner: 2 by default, with 3 as a setting that is off unless turned on
(`CODEUR_READ_PROJECT_PAGES`). Pasting stays the fallback. Doppio Lab is named without a link.

## Design

- `core`: `PrepareDemandReply` takes a text (pasted, or read through the optional port `DemandPages`), calls the
  port `DemandReplyWriter` and stores a `DemandReply` through `DemandReplyRepository`. `PrepareDemandReplies` is
  the batch run at each scheduler pass, only with page reading on: bounded per pass, one page read per demand, a
  doubling wait and three tries after a failure. `ListDemands` gives each demand with its reply and its state
  (ready, text to paste, being prepared, failed, closed on the platform). `DemandReplyGuard` checks a reply
  (tone, length, no contact detail, numbers from the request or the reference proof, no priced commitment,
  one declared public reference). `DemandTraps` spots the traps by keyword.
- `data`: migrations `V11__demand_replies.sql` and `V12__demand_reply_research.sql` (the findings, added in the
  second round: V11 was already applied on the owner's database and is never edited) (table `demand_replies` with a cascade from `demands`, columns for
  the tries, the closure and the page read date), `ExposedDemandReplyRepository`, `CodeurProjectPageSource`
  (one request per call, no redirect followed, no retry, 10 seconds between reads, fails closed on an unexpected
  layout).
- `agents`: `DemandReplyAgent`, same write, check, repair loop as the writer. The request text is delimited and
  treated as data. Prompt pinned by a golden file.
- `app`: `GET /api/demands` returns the demand views, `POST /api/demands/reply` prepares or redoes a reply.
  Two settings: `CODEUR_READ_PROJECT_PAGES` (false) and `DEMAND_REPLIES_PER_TICK` (2).
- Interface: the card of the Demandes view, designed first in the Bloom design project (README, "Demands to
  answer").

## Calls made by the implementer

- The text of a request is never stored; the reply is deleted with its demand after 90 days.
- A reply the guard blocks can still be copied: the owner pastes and edits it on the platform. "Refaire" is then
  the primary action.
- References: only the six with a public case study.
- No setting to allow contact details: the guard always blocks links, emails, phone numbers and the site domain.
- A redirect to the same project under another address is "moved", not "gone": the owner pastes the text. Only a
  permanent redirect to another page of the site, or a 404 or 410, means the project is gone.
- A closed card keeps the link to the platform, so a wrong closure can be seen.
- The reason kept when a reply fails is one short line, because an error of the model may quote its input.
- The guard works by patterns: it is a net, not a proof. The README says so.

## Second round, same day: prepared without any action, with research

The owner's feedback on the first version: the reply had to be ready before they open the view, with nothing to
paste, and resting on research. Decided with them:

- Page reading is on by default (`CODEUR_READ_PROJECT_PAGES=true`). Pasting is the fallback when it is turned off
  or when a page cannot be read. Five replies per pass by default.
- Before writing, `ResearchDemand` looks up three things: apps that answer the same need (App Store search, the
  client `AppStoreSource` already had), pages the request cites (`CitedPageSource`: public https only, name
  resolved to public addresses only, no redirect), and the web when `BRAVE_SEARCH_API_KEY` is set
  (`BraveSearchSource`). The model (`DemandResearchAgent`, fast model) only chooses the words to search; the code
  cleans them (one line, 60 characters, no contact detail), bounds them and runs the searches.
- The findings go to the writer as data, and their numbers and names may be repeated in the reply (the guard
  reads them as provenance; a price or a deadline still has to come from the client).
- The card lists what was found, with a link to each source. What is stored of a finding is its summary and its
  link, never the content shown to the writer; of a web result, the site and the link only (the standard Brave
  plan gives no right to store results).
- Research never blocks the writing: a source that fails is skipped.

## Left for later

- Reading a real Codeur page with the code, and a real Brave Search call (no key): neither was done while building.
- Asking Codeur for its authorisation: page reading is on by default by decision of the owner.
- Re-running the claims audit (`marketing/claims-audit.md` holds a hand note).
