# Clearer interface: test mode, score, first launch

Date: 23/12/2026. Status: approved by the owner on 23/12/2026 (relayed by the team orchestrator), with the recommended
approaches. Design canvas first, then code.
Line numbers refer to commit 78d008a. `index.html` is `app/src/main/resources/static/index.html`.

## Who it is for

**Hypothesis, kept because the owner has not answered on this point:** someone who knows prospecting but not the words of Bloom
("adéquation", "séquence", "dry run"). If the owner is the only user, sections 1 and 3 still hold and
section 2 can shrink to the reasons.

Goal: at each of these three moments the page says what is true and what to do next.
Not in scope: renaming views, the order of Pilotage, the Méthode view beyond one sentence, new tokens.

## 1. Test mode

### Problem

With `DRY_RUN=true` (the default) nothing leaves, but only a badge and one card say so. The page still
promises « l'email part dès le prochain créneau, jeudi à 08:30 » (`index.html:1591`), then says « En attente de
réponse » (`:1486`) and « Message envoyé » (`:1613`). A simulated send is recorded as a real one (`SendNextApproved.kt:97-98`), so it counts in
« Emails envoyés ». An email approved in test mode and not processed yet stays `APPROVED`: after a restart
with `DRY_RUN=false` it would really leave.

### Approaches

| | What changes | Trade-off |
| --- | --- | --- |
| A. Copy only | The page words everything from `overview.dryRun` | Quick, but the figures stay wrong and the switch to real sending stays unsafe |
| **B. Simulated sends are their own thing (recommended)** | The core records them apart, the page names them | Needs a migration and a rule for the switch |
| C. Test mode sends nothing and simulates nothing | Approved emails wait | Simple, but nobody can try a whole sequence |

### What the user sees

```
BEFORE                                      AFTER
[Mode test : aucun envoi]                   [Mode test : envois simulés]
┌ Vélomoov ───────────────── 70 ┐           ┌ Vélomoov ───────────────── 70 ┐
│ Claire Morel · étape 1 sur 3  │           │ Claire Morel · étape 1 sur 3  │
│ [Bloom] En attente de réponse │           │ [Bloom] Envoi simulé          │
└───────────────────────────────┘           └───────────────────────────────┘
Emails envoyés   12                         Emails envoyés   0
Sur 30 jours                                12 envois simulés sur 30 jours
```

| Place | Copy in test mode |
| --- | --- |
| Mode badge | « Mode test : envois simulés » |
| Panel, email to review | « Approuver : l'envoi sera simulé au prochain créneau, jeudi à 08:30. Personne ne recevra cet email. » |
| Toast after approval | « Approuvé, envoi simulé au prochain créneau. » |
| Card, approved email | « Email approuvé, envoi simulé dès jeudi à 08:30 » |
| Panel, simulated send | « Envoi simulé : personne n'a reçu cet email, aucune réponse n'arrivera. La séquence avance pour vous montrer la suite. » |
| Panel, LinkedIn or phone step of a simulated sequence | « Ne faites pas cette étape : elle suit un email que la personne n'a pas reçu. » Button: « Passer l'étape » |
| Résultats, under « Emails envoyés » | « 12 envois simulés sur 30 jours » (hidden at 0) |
| Pilotage, « Prochain envoi » | « Mode : test, envois simulés » |
| Pilotage, chart with no real send | « Aucun envoi réel sur la période. » |

After the switch to real sending:

| Place | Copy |
| --- | --- |
| À démarrer, person from a closed simulated sequence | « Séquence de test close, aucun email reçu. » The existing button starts a real one. |
| Email à valider, draft older than the switch | « Cet email date du mode test. Les envois sont maintenant réels : relisez-le avant d'approuver. » |

Components: Chip `info` (« Simulation ») at the top of the panel, the existing badge, ListRow and Toast.
No warning colour: test mode is a normal state.

### Data, agreed with `bloom-kotlin` (provisional, not coded)

Details in `2026-12-23-simulated-sends-design.md`, branch `feat/simulated-sends`.

- `Overview.simulated: Int`, same period as `kpis`; `Overview.modeSince: String?`, date of the last mode change.
- `BoardCard.simulated: Boolean`: the sequence of this card contains a simulated send. A sequence is all real or all simulated.
- Draft status `SIMULATED`, event `EMAIL_SIMULATED`, sequence status `STOPPED_SIMULATION`.
- `kpis.sent`, `activity` and `bySignal` count real sends only.
- First start with `DRY_RUN=false`, before any send: simulated sequences are closed and their people go back to
  À démarrer; emails approved in test mode go back to Email à valider. Nothing restarts by itself.
- `DraftView.fromTestMode: Boolean`: real mode now, and the draft was created before `modeSince`. Drives the note on old drafts.
- Past simulated sends look exactly like real ones in the database. No database ever ran with `DRY_RUN=false`
  (confirmed by the owner), so the migration converts them all and they count in `simulated`.

## 2. Score

### Problem

A card shows a bare number (`index.html:1579`). The three parts are in a native `title` (`:835`), out of reach on
a touch screen. The reasons show only in the Pilotage table, with internal codes: « +22 signal hiring_stuck »
(`ScoreReasons.kt:25`), sometimes a raw `[F:id]`.

### Approaches

| | What changes | Trade-off |
| --- | --- | --- |
| A. Better tooltip | A Prisme Tooltip on the number | Prisme forbids a rule in a tooltip, nothing on touch |
| **B. « Pourquoi ce score » in the panel (recommended)** | Three bars and the reasons, where the decision is made | One more block in the panel |
| C. Main reason on every card | Visible without a click | Denser board, and one reason does not explain a total |

### What the user sees

```
BEFORE                                 AFTER (panel, example)
Score 70 · Audit · classement          Score 70 sur 100 · À contacter cette semaine
                                       ┌ Pourquoi ce score ─────────────────────────┐
                                       │ Correspond à votre cible          36 sur 40│
                                       │ ██████████████████████████████████░░░░     │
                                       │ +12 app mobile en production               │
                                       │ +12 50 à 499 personnes (cœur de cible)     │
                                       │ +8 secteur où Doppio a une référence ...   │
                                       │ +4 marché France                           │
                                       │ Signaux repérés                   34 sur 50│
                                       │ ███████████████████████████░░░░░░░░░░░     │
                                       │ +20 plaintes qualité (avis)                │
                                       │ +14 note en baisse                         │
                                       │ Lien existant                      0 sur 10│
                                       │ ░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░░     │
                                       │ Aucun lien connu avec cette entreprise.    │
                                       │ Calculé par le code le 10 octobre.         │
                                       └────────────────────────────────────────────┘
```

- Open on the À démarrer cards, where the user decides to write or not. Folded in `details` at the other stages.
  Absent when the card has no score (a reply from an unknown address).
- Next to the total: from 65 « À contacter cette semaine », from 45 to 64 « À suivre », below « En veille ».
- Empty parts: « Aucun signal repéré pour l'instant. », « Aucun lien connu avec cette entreprise. »
- Ceiling: « Signaux plafonnés à 50 (67 avant plafond) », as today.
- Pilotage: the legend and the « Pourquoi » column use the same three names and the same readable reasons.

Components: three `pz-progress` bars, each with its number, in a `.panel` recess; `pz-label` for the names. No status colour.

### Data

Existing: `fit`, `intent`, `warm`, `reasons` and `refreshedAt` on `AccountRow`. To add:

- On `BoardCard`: these three numbers, the date and the reasons. `overview.accounts` stops at 50 accounts
  (`Limits.kt:9`), so the page cannot rely on it.
- In `core`, a function that turns a stored reason into a part (target, signal, link) and a readable text, with the
  labels of `OverviewLabels.kt` and without `[F:id]`. **At reading, not at writing:** the reasons are stored with
  the score and rewritten only when an account is found again or imported, so old rows would keep their codes.
- The signal `REFERRAL` is labelled « Lien chaud » today and counts in the signals, not in the link part. Its label
  becomes « Recommandation » so that the two are not confused.
- The example data must add up: Vélomoov shows 78 with reasons worth 46.

## 3. First launch

### Problem

On an empty database, Pilotage and Parcours say « Rien ne vous attend. Les prochains brouillons arriveront dans
Email à valider. » (`index.html:1534`). No draft can arrive without a prospect. « Chercher maintenant » exists
(`:446`) but nothing points to it, and nothing says that it also starts AI research (`DiscoveryRoutes.kt:79`).

### Approaches

| | What changes | Trade-off |
| --- | --- | --- |
| **A. One empty state with one button (recommended)** | The first useful action takes the empty place | Does not teach the whole journey, but the board columns already do |
| B. Checklist (search, contact, first email) | Guides further | A second journey to maintain beside the board |
| C. Start a search as soon as the page opens | No click | Spends money without asking: rejected |

### What the user sees

```
BEFORE                                 AFTER
Rien ne vous attend                              ( search icon )
Les prochains brouillons                 Aucun prospect pour l'instant
arriveront dans Email à valider.   Bloom cherche des entreprises dans des sources
                                   publiques, puis l'IA lit le site des mieux notées.
                                            [ Chercher des prospects ]
                                   L'IA peut être payante selon votre fournisseur.
                                   Vous avez déjà une liste ? Importer un CSV
```

| State | Title | Sentence |
| --- | --- | --- |
| No account, no search | « Aucun prospect pour l'instant » | as above |
| Search running | « Recherche en cours » | « Les premiers prospects arriveront ici dans 15 à 30 minutes. Vous pouvez fermer cette page. » No button. |
| Accounts found, all under 45, none to contact | « Aucun prospect à contacter » | « Les comptes trouvés sont sous 45 points. Vous pouvez les voir dans Pilotage. » |
| Search done, no account | « La recherche n'a rien trouvé » | « Le détail par source est dans Pilotage. » Button: « Relancer la recherche » |
| Work done, as today | « Rien ne vous attend » | « Les prochains brouillons arriveront dans Email à valider. » |

- Pilotage: the EmptyState fills the hero cell, its button is the primary one of the view, and « Chercher maintenant » steps down.
- Parcours: the five columns and their explanations stay. The EmptyState takes the list of « À démarrer », without the icon.
- Carnet, empty: « Aucun contact pour l'instant », « Le carnet se remplit avec les prospects au-dessus de 45 et les contacts que vous ajoutez. » No button.

Components: EmptyState (`pz-empty`), one Button, a text link for the import.

### Data

All existing: `overview.accounts`, `board.cards`, `lastRun.ranAt`, `lastRun.running`. **Known gap:** a manual search that
crashes is only logged (`DiscoveryRoutes.kt:80`), so the page would go back to « Aucun prospect » with no
explanation. Exposing the failure is a small addition to `/api/discovery/last`, advised but not required.

## Light, dark, mobile

| | Test mode | Score | First launch |
| --- | --- | --- | --- |
| Light and dark | Same markup, Prisme tokens only. The `info` chip sits in a `fill` recess or on the panel, never on thin glass | The bar uses `primary-text`, which changes with the theme | Icon disc in `fill`, text in `text` and `text-2` |
| Under 900 px | The panel covers the width, the sentence stays above the buttons | Same block, full width | Full width of the hero cell |
| Under 520 px | The badge shortens to « Mode test », it is never cut | Name and number stay on one line, reasons wrap | « À démarrer » is the open tab, button 44 px high |

Looked at on 23/12/2026 with headless Chrome: every changed or new artboard in light and dark at 1440 px and in light at 390 px,
a selection in dark at 390 px. The page itself was looked at on 26/12/2026 the same way, with `?demo=1` and, for the states the
example data does not show, with a small static server answering `/api` with made-up data (never Bloom).

## Artboards

- Change: `Parcours-panneau` and `Parcours-prospect` (score block, test copy), `Parcours-mobile` (same), `Pilotage` and
  `Pilotage-sombre` (legend, reasons, next send), `Resultats` (simulated line), `Etat-toast`, `Methode` (one sentence).
- Create: `Premier-lancement` (Pilotage), `Premier-lancement-parcours`, `Premier-lancement-mobile`, `Recherche-en-cours`,
  `Parcours-simulation` (simulated card and LinkedIn note), `Passage-au-reel`, `Carnet-vide`.
- `Parcours-vide` stays: it is the « work done » state.

The canvas is done (version `1798278095-17e4`, 26/12/2026) and `index.html` follows it since 26/12/2026.

Differences between the canvas and the plan above:

- The existing artboards keep real sending (64 emails, replies), which is impossible in test mode. Test mode has its own artboards:
  `Parcours-simulation`, `Parcours-simulation-etape` and `Resultats-simulation` (the last two were not planned).
- `Resultats` only changes « Lien chaud » to « Recommandation ». The simulated line is in `Resultats-simulation`.
- `Parcours-reponse` and `Parcours-echec` also get the score block. `Parcours-mobile` is unchanged.
- `Etat-toast` gets the score block. The test toast, « Aucun prospect à contacter » and « La recherche n'a rien trouvé » are
  written in the canvas README, not drawn.
- « À contacter cette semaine » only shows in À démarrer: later steps have already contacted the person.
- Filters, toggle and « Chercher maintenant » are hidden on the empty Parcours, instead of stepping down.
- Copy added while drawing: « Parcours vide », « Il se remplit avec la première recherche ou le premier import. »,
  « Passer la note LinkedIn », « 2 étapes à passer », « Test clos · {personne} », « Passer l'étape : la séquence de test continue. »,
  « En mode test, les envois sont simulés : personne ne reçoit d'email. » (En séquence),
  « Les comptes trouvés seront classés ici, le meilleur score en premier. »

Differences between the code and the plan above:

- A real sequence that is still running when test mode comes back is not simulated: its approved follow-up waits. New copy says
  so: « Email approuvé, attend les envois réels ».
- A LinkedIn note to review in a simulated sequence says « Approuver : la note passe dans En séquence, où vous passez l'étape
  sans l'envoyer. », and approving a note no longer announces an email: « Approuvé, la note passe dans En séquence. ».
- « La recherche n'a rien trouvé » points to Parcours, sous « Dernière recherche »: the detail by source is there, not in Pilotage.
- « Aucun prospect à contacter » keeps the filters and « Chercher maintenant » in Parcours, otherwise nobody could search or import.
- « Importer un CSV » is a button that opens the file picker of Parcours. An import with errors opens Parcours, where they are listed.
- A target part with no reason says « Aucun critère de votre cible reconnu. ».
- « L'email repartira au prochain créneau. » (toast after « Renvoyer ») becomes « L'email est de nouveau approuvé. », true in both modes.
- The scores of the example data are added up from one table of reasons, `DEMO_REASONS`, so they cannot disagree.

## Limits from `marketing/claims-audit.md`

- C24 (Partial): say « calculé par le code », not « calculé sans IA ». Méthode, « Classer », opens with « Un score sur 100 calculé par le code, avec ses raisons ».
- C10 (Proven): « rien ne part sans vous » stays usable. The return of test approvals to review protects it.
- C23: do not write the number of companies researched per search. The cap of 25 has no test.
- C22: never suggest that the data stays on the machine, even next to the AI cost.
- « 15 à 30 minutes » is the wording of the current toast (`index.html:2190`). It has not been measured.

## Decisions (23/12/2026)

1. Audience: no answer, the hypothesis above stands.
2. Test mode: approach B, with the return to review when switching to real sending.
3. No database ever ran with `DRY_RUN=false`: past sends are converted to simulated ones.
4. Score: approach B, with the names « Correspond à votre cible », « Signaux repérés », « Lien existant ».
5. First launch: approach A. The sentence on the AI cost is enough, no confirmation before each search.

Suggested order: first launch (page only), score (reading only), test mode (migration, after `bloom-kotlin`).
