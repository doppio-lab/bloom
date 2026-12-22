# Bloom

Doppio Lab's prospecting tool. Kotlin, Koog, Ktor, PostgreSQL. See `README.md` for modules and how to run it.

## Where things go

Dependencies point inward: `app` -> `data`, `agents` -> `core`. `core` is plain Kotlin (no Ktor, Exposed, Koin or Koog) and the compiler enforces it. Wiring is Koin, in `app` only.

| You are adding | It goes in |
| --- | --- |
| A business rule or a step of the workflow | a use case in `core/.../usecase/`, taking ports in its constructor, with a test using the fakes |
| Something the core needs from outside (store, source, mail, LLM role) | an interface in `core/.../port/`, plus its fake in `core/src/testFixtures/.../usecase/Fakes.kt` |
| Its PostgreSQL or HTTP implementation | `data/.../persistence/<aggregate>/` (Exposed, new Flyway migration `V<n>__*.sql`, never edit an applied one) or `data/.../sources/{facts,discovery}/` |
| An LLM agent, prompt or structured output | `agents/` (depends on core only, the `PromptExecutor` is injected) |
| An HTTP route | `app/.../web/ApiRoutes.kt` or `DiscoveryRoutes.kt`, thin: parse, call one use case, map to a DTO in `Dtos.kt` |
| Binding of a new component | the right module in `app/.../di/` (one file per layer, listed in `BloomModules.kt`); `ModulesTest` fails if a dependency is missing |

Never put logic in a route or an adapter that a use case could hold: that is what makes it untestable without a database.

## Build, test, run

- Fast loop (about 10 s, no Docker): `./gradlew :core:test :agents:test :app:test`. Add `:data:test` for PostgreSQL (Testcontainers, about 15 s).
- Everything CI runs: `./gradlew build`. Run it before saying a change is done. CI (`.github/workflows/build.yml`) runs exactly this.
- OrbStack: `data/build.gradle.kts` points Testcontainers at `~/.orbstack/run/docker.sock` when `DOCKER_HOST` is unset, so no manual variable is needed. If Docker is not running, `:data:test` fails with "Could not find a valid Docker environment": start it, do not skip the tests.
- Tests: Kotlin `kotlin.test`, French backtick names describing the behaviour. Use cases and routes use the in-memory fakes, `data` tests use the real database and recorded HTTP responses (`MockEngine`), never the network.
- Run the app: `docker compose up -d db && ./gradlew :app:run` (needs `.env`, see `README.md`). `DRY_RUN=true` sends nothing. Discovery and research call the paid LLM: do not trigger them to verify a change that does not touch them.
- `mise.toml` wraps these commands: `mise run test` (fast loop), `mise run check` (`./gradlew build`), `mise run demo`, `mise run dev` (database then server). `dev`, `up`, `db` and `backup` start the real local database, and a start applies pending migrations: leave them to the owner.
- Never read or print `.env` (secrets). `.env.example` lists every variable.

## Checking an interface change

The dashboard sits behind basic auth. To see it without the password: `scripts/ui-demo.sh`, then open `http://localhost:8099/?demo=1` (example data, no server). `ProjectRulesTest` (in `:app:test`) fails on a colour literal, a font outside the Prisme tokens or a resource loaded from another host, and on a sentence that `marketing/claims-audit.md` marks False. A hook runs it after edits to `index.html` and `README.md`. When you lift or add a False claim, edit the list in that test.

## Definition of done

1. `./gradlew build` passes (with `:data:test` included).
2. New behaviour has a test at the lowest level that can see it (use case before route before database).
3. UI change: the design project was read or updated first, and `?demo=1` was looked at.
4. No em dash, English comments and commit messages, no Claude sign-off (global rules).

## UI and UX: the Claude Design project is the source of truth

The interface is designed in the Claude Design canvas **Bloom**:
https://claude.ai/artifact/HdwUT7G9kj5cc8HoLgKDR8

It replaces the migrated artifact `0065aaf9-d151-4f9c-841a-c3297b9f404c` and the Claude Design project
`4aa99dff-b97a-4abb-a24f-a32b2d73243e`, both kept as archives only.

The code follows the design, never the other way round.

| Design file | Implemented by |
| --- | --- |
| `project/Main.dc.html` (formerly `Bloom.dc.html`, version 4 on Thermos, with the Parcours board of version 5) | `app/src/main/resources/static/index.html` (the design's inline styles become CSS classes, value for value) |
| the other artboards of `project/canvas.json` (`Parcours-*`, `Demandes`, `Pilotage*`, `Carnet`, `Resultats`, `Methode`, `Liste-noire`, `Etat-*`) | views and states of `Main.dc.html`, each one a `<dc-import name="Main" view="...">` |
| the Prisme design system, https://claude.ai/artifact/1MRg7qTJbLiQfAUQfpKgNS (tokens, `pz-*` components, refraction) | `app/src/main/resources/static/prisme/`, copied as is and never edited here (light on `[data-theme="light"]`, dark on `[data-theme="dark"]`); the `<style>` block of `index.html` only holds the page layer |

The move to Prisme (glass rail, Pilotage as a bento and as the landing view) was made in the code first. Until it is
published to the canvas, the canvas still shows Thermos: publish it before the next UI change.

Rules for any change that touches layout, components, interface copy or visual tokens:

1. Read the design first (Artifact tool, `action: "read"` on the URL above with `path: "project/README.md"`, then `project/Main.dc.html`). Design changes are published to the same URL.
2. If the design already covers the change, port it to the code as it is. Do not reinterpret it.
3. If it does not, update the design project first, then the code, in the same piece of work. Never ship a UI change that exists only in the repo.
4. Tokens and components come from the Prisme design system. Do not add a color, font or radius in Bloom. Its glass rules hold: no text on the canvas, at most two nested glass levels, no blur on rows, one primary button per view.
5. Accepted differences are listed under "Known differences" in the design project's `README.md`. Anything else that differs is a bug in the code.

Not designed yet, so the code is the only reference for now: the unsubscribe page in `app/.../web/UnsubscribeRoutes.kt`. Design it in the project before reworking it.

## Product claims

`marketing/positioning.md` and `marketing/claims-audit.md` define what the interface and the marketing may claim. Interface copy must stay inside the claims marked as proven there.
