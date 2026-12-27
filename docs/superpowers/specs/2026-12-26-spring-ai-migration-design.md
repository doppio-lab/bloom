# Leaving Koog for Spring AI: migration design

Date: 2026-12-26. Status: approved by the owner on 2026-12-27, with the decisions at the end of this document. The plan of
steps 3 and 4 is in `docs/superpowers/plans/2026-12-27-spring-ai-migration.md`. The spike stays in
`.worktrees/spike-spring-ai` as a reference.

Facts are marked **[M]** measured (fake HTTP server or local Ollama), **[S]** read in the sources or the
documentation, **[?]** not verified.

## 1. Goal, non-goals, approaches

**Goal.** `agents/` calls its models through Spring AI 2.1.1, in Kotlin, and no module depends on Koog any more.

**Non-goals.** No Spring Boot, no Spring container: Koin and Ktor stay. No change of prompts or models, and no
change of behaviour beyond the short list of section 3. No change in `core`, `data`, the routes, the database or the
interface.

**Anti-goal.** A silent change: a call that costs more, a retry nobody asked for, an error text taken for an answer.

| Approach | For | Against |
| --- | --- | --- |
| A. Agents written on `ChatClient` and its advisors | least code of ours, documented path | its limit counts tool calls, ours counts steps; going over it returns a normal answer, not an error; tools block, so `runBlocking`; its JSON validation cost 2 extra calls on a fenced answer [M] |
| B. Two operations behind an interface (structured, agent), each library running its own loop | small interface | two loops to keep alike; same defects as A on the Spring side |
| **C. One model call behind an interface; the loop, the repair and the limits are Bloom's own code** | one loop for both libraries, so the comparison only measures the provider layer; tools stay plain `suspend` functions | about 100 lines of loop and repair to own, 450 in all with the adapter, schemas and tool lists (section 3); the observations and advisors of `ChatClient` are not used |

**Recommended: C.** Spring AI supports it: `ChatModel.call` returns the tool calls without running them, and the
documentation describes [user-controlled tool execution](https://docs.spring.io/spring-ai/reference/tools/loop.html).
A loop of this kind ran on the three providers against the fake server, with tools that really suspend [M].

```kotlin
/** One model, one call. No loop, no repair, no retry: those belong to Bloom. */
interface ModelClient { suspend fun call(request: ModelRequest): ModelReply }

class ModelRequest(val model: ModelId, val turns: List<Turn>, val tools: List<ToolSpec>, val schema: OutputSchema?)
class ModelReply(val turn: Turn.Assistant, val stop: StopReason, val inputTokens: Int, val outputTokens: Int)
enum class StopReason { END, TOOL_CALLS, TRUNCATED, OTHER }
/** What a provider needs back with its own turn, such as Anthropic's signed thinking. Read by its adapter only. */
interface ProviderPart

sealed class ModelException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
class ModelHttpException(val status: Int, provider: String) : ModelException("HTTP $status ($provider)")
class ModelTimeoutException(provider: String, cause: Throwable) : ModelException("Timeout ($provider)", cause)
class ModelNetworkException(provider: String, cause: Throwable) : ModelException("Network failure ($provider)", cause)
class ModelAnswerException(provider: String) : ModelException("Empty or unreadable answer ($provider)")
```

`Turn.Assistant` holds the text, the tool calls and a `ProviderPart?`. `Llm.structured` and a new `ToolLoop` sit on
top. `Llm`, `RunTracker` and the agents keep their roles.

**Boundary.** All calls to Spring sit in one file, `internal`, with the Spring dependencies in `implementation` (Koog is
exposed with `api` today). A test fails if another file imports `org.springframework`, `com.anthropic` or `com.openai`.
Spring's nullable text, result and usage are converted there, with no `!!`. A missing usage still counts as 0, and is
now logged: that run escapes the budget. The clients need no `onClose`, like Koog's today:
the OkHttp ones keep no idle connection (section 3).

## 2. Steps

Each step is one commit or more and ends with a green `./gradlew build`.

1. **Freeze.** Tests on today's code, through a scripted model whose script holds no Koog type, so they survive the
   switch. They cover section 3. Golden files, recorded from Koog: the 5 schemas for each provider, the 7 tool
   definitions, the "format in the prompt" text and the repair prompt. Tests 1 to 10 of the list below.
2. **Interface.** `ModelClient`, `ToolLoop` and the repair loop, with a **Koog adapter** behind them. The app still runs
   on Koog. `@LLMDescription`, `@Tool` and `ToolSet` give way to an annotation of ours (`@SerialInfo`) and explicit
   `ToolSpec` lists. Tests 11 and 12. The tests of step 1 pass with the changes listed in section 3 and no other. The
   limits become `MAX_MODEL_CALLS`, 9 and 7: the unit changes, so the name does, and `PromptTextsTest` with it.
3. **Spring adapter.** Three `ChatModel` built by hand, one adapter. Test 13. A temporary setting,
   `LLM_ENGINE=koog|spring`, default `koog`, in `BloomConfig`, `.env.example` and the README until step 6.
4. **Comparison.** Free, on Ollama, same inputs (section 4). Then the paid calls of section 6, launched by the owner.
5. **Switch.** Default `spring`, decided by the owner on 2026-12-27, who also chose not to run the comparison of step 4. Koog stays one setting away for 7 days of real use, 5 of them with at least one run.
6. **Removal.** Koog, its adapter and `LLM_ENGINE` go. To edit: `libs.versions.toml` (and the Jackson comment: the BOM
   stays, the provider SDKs still use Jackson 2), `logback.xml`, the comments of `AgentRoles.kt`, `AgentsModule.kt`,
   `ResearchAgent.kt` and `AgentLimits.kt`; `AGENTS.md` (lines 3 and 7, and the "`PromptExecutor` is injected" row);
   `README.md` (lines 5, 19, 20, 22, 26, 28, 35, and 501, already out of date). The marketing text does not name Koog,
   but claim C23 of `claims-audit.md` cites `AIAgent maxIterations` and "20 iterations": re-trace it.

**Tests** (list by bloom-kotlin). On Koog, step 1: (1) `research()` with a scripted loop; (2) limit reached, 10 and 7
calls; (3) failing tool, bad arguments, unknown tool, `"7"` accepted for an `Int`; (4) two tool calls in one answer, in order;
(5) token sum, on success and on a failure mid-loop; (6) repairs exhausted; (7) the repair goes to the fast model;
(8) missing required field; (9) fenced JSON and unknown field, one call; (10) budget reached between exploration and
synthesis. On the new code: (11) cancellation during a call and during a tool, on `Llm.structured` and `ToolLoop`, then on
`research()` in the commit that fixes defect 3; (12) a timeout and a network failure are ordinary exceptions, and no
response body reaches `agent_runs` or the log; (13) per
provider, over HTTP: URL, key header, model id, `max_tokens`, `num_ctx`, schema, tool descriptions, no temperature, 501
fallback, stop reason, and exactly one request on 429, on 500 and on a connection dropped after the request.

**Branches.** `feat/spring-ai` contains `feat/site-links`, `feat/clearer-interface` and `feat/simulated-sends` since
2026-12-27, merged after step 1 and before step 2. They must reach `main` before `feat/spring-ai` does.

## 3. What must stay identical

| Subject | Today, to pin in step 1 |
| --- | --- |
| Loop limits | Koog's 20 and 15 are graph steps. Research: 10 model calls at most, and the final answer must come by the 9th (8 tool rounds). Coach: 7 calls, answer by the 7th (6 rounds) [M]. `ToolLoop` counts model calls: **9 and 7**, and still runs the tools asked for by the last one, which may record a quote, before it throws. The 10th research call goes away on purpose: Koog paid for it and always threw its answer away |
| Going over the limit | An exception, one failed row with every token. Research keeps its quotes and goes on to the synthesis; the coach fails |
| Tools | Several calls in one answer run one after the other, in order. A failing tool, bad arguments or an unknown tool: a text goes back to the model and the loop goes on [M]. Successful results stay JSON-quoted, as Koog sends them. `"7"` is accepted for an `Int` [M] |
| Structured output | Same schema per provider. Anthropic and OpenAI get every field as required, Ollama does not: the spike's generator missed this for `DemandResearchPlan` [M]. Spring AI sends Koog's schema on untouched [M] |
| 501 | Same call again with the format in the prompt, remembered per model. Not on another status |
| Repair | kotlinx.serialization, lenient (fences, unknown fields). The fast model repairs, 2 times at most, then one failed row with the tokens of the 3 calls |
| Tokens | Counted in one place, after each `ModelClient.call`, failed runs included. Agent names and logged model ids do not move |
| Daily budget | Checked before a run, never inside one. `RunTracker` rules unchanged |
| Timeouts | 15 minutes per call, 60 s to connect [M]. Spring AI: 60 s for Anthropic and OpenAI [S]. To set |
| Retries | **None** today ([M] on Ollama, [S] for the two others). Spring AI: 10 for Ollama, 2 for Anthropic, 3 for OpenAI [S]. Set all to 0. **That is not enough:** OkHttp sends the request again when a kept connection drops, so 2 requests for Anthropic and OpenAI where Koog sends 1. It also does so on a 408, and follows a 307 with the same body, to whatever address the answer gives. The adapter declares each body as sent once (`isOneShot`): 1 request in every case [M]. No connection is kept either, so a stale one cannot fail a call |
| Anthropic | `claude-sonnet-5` and `claude-haiku-4-5`, `max_tokens` 2048 (Spring AI: 4096), no temperature, signed thinking sent back |
| OpenAI | Chat Completions, strict schema, key optional. `OPENAI_BASE_URL` stays without `/v1`: the adapter adds it |
| Ollama | `num_ctx` on every request, 501 fallback, reasoning not sent back |
| Cancellation | Comes out as `CancellationException`. A timeout must not: callers would take it for a shutdown. Three parts: `runInterruptible(Dispatchers.IO)`; an OkHttp interceptor that closes the Anthropic and OpenAI calls (the JDK client of Ollama reacts to the interruption); `ensureActive()` in the `catch`, which turns the `IOException` of a closed call into a cancellation. 1 to 4 ms for the three, 3.7 s without the interceptor [M]. No `withTimeout` around a call |
| Answer cut at the token limit | Today: taken as is, then repaired by the fast model, which may invent the end. Unchanged, plus a WARN with the agent and the model. The three providers report it [M] |
| Errors | An empty answer is an error, a failed run is one failed row |

The adapter always sets the base URL and the key: left out, Spring AI reads both from the environment by itself [M]. The
Anthropic address becomes a parameter of `LlmConfig`, for the tests; its default does not change.

**Deliberate changes.** Everything else in this section stays.

| Subject | Today | After |
| --- | --- | --- |
| Research limit | 10 calls | 9 |
| Error stored in `agent_runs` and shown | holds the provider's whole response body [M] | `HTTP 400 (anthropic)`: status and provider only |
| Error in the server log | the same body, through the stack trace | at WARN, the provider's error type or code when there is one (`invalid_request_error`). Ollama gives none. `ModelHttpException` and `ModelAnswerException` carry no cause: the SDK's message holds the body [M], the JSON parser's holds the answer [M] |
| Missing or invalid tool argument | `Tool with name 'readPage' failed to execute due to the error: No argument provided for a required parameter: parameter #1 url of fun lab.doppio...!` [M] | `Tool with name 'readPage' failed to execute due to the error: invalid arguments. Expected: url (string)!` |
| Unknown tool, failing tool | `... not found in the tool registry. Use one of the available tools.` and `... failed to execute due to the error: <message>!` | same sentences, always as a tool result (on Ollama, Koog sends the first as a user message [M]) |

The cost of the second change: two refusals of the same type look alike in the log.

**Schemas once Koog is gone.** Koog generates them with `kotlinx-schema-generator-json` 0.4.4, a separate JetBrains
library already in the app (0.5 MB).

| Option | For | Against |
| --- | --- | --- |
| **That library, plus about 40 lines of ours for the differences between providers** | already equal to Koog for 3 schemas of 5 [M]; the 2 others need the required fields and the place of `$defs` | version 0.x |
| Our own generator | no dependency | about 100 lines to write and keep |
| Golden files as resources | no generator | every changed class needs a file edited by hand |
| Spring AI's generator | nothing to add | reads neither our annotation nor kotlinx.serialization's names; not tried |

Recommended: the first. The golden files of step 1 are the check in the four cases. Each tool gets a `@Serializable` class
for its arguments: it gives both the schema and the parsing. Tried on `countEvents`: same fields, types, descriptions and
required list as Koog, plus `additionalProperties: false`, to remove [M]. `@SerialInfo` needs
`@Target(PROPERTY, CLASS)` and an opt-in to `ExperimentalSerializationApi`.

**Our own code**, estimated from the spike: interface and errors 60 lines, loop and repair 100, tool lists and arguments
90, schemas 40, Spring adapter 160. About **450 lines** to keep, and 80 for the Koog adapter, removed in step 6.

**Differences accepted on the wire.** The golden files of step 1 hold what Koog sends. A model reads the same schemas, tool
names and descriptions, in the same order of fields [M]. The rest differs as follows [M], and in no other way:

| Provider | Koog | Spring AI |
| --- | --- | --- |
| Anthropic | `anthropic-version: 2023-06-01`, key in `x-api-key` | `2026-10-21`, key in `Authorization: Bearer` |
| Anthropic | `"stream": false`, and `"tools": []` on a call without tools | neither |
| Anthropic | a tool result is a list with one text block and an `is_error` flag | a plain string, no flag. The class `ToolResultPart` has the flag, but `AnthropicChatModel` 2.1.1 never reads it [S]. The error text is still sent |
| Anthropic | Haiku by its dated id | by its alias |
| Anthropic | `"required": []` for a tool without arguments | left out |
| Anthropic, OpenAI | no such header | `x-stainless-*` headers of the SDK, the timeout among them |
| Anthropic, OpenAI | in a tool argument, `description` then `type` | `type` then `description`. The fields of the message envelopes also come in another order |
| Anthropic | tokens counted when the answer has no content | Spring AI drops the count [S]: 0, with the warning of a missing usage |
| OpenAI | `"stream": false`; the schema has the name of its type | no `stream`; every schema is named `json_schema`; `"strict": false` on each tool; `"content": ""` next to a tool call |
| Ollama | `"thinking": "\n"` where the reasoning was; an empty user message before each tool result | neither; `"tools": []` on a call without tools |
| Anthropic, OpenAI | connections kept | one new connection per call, which is short next to a model call |

The input token comparison of section 4 is what says whether these matter.

**Three defects found in today's code.** They are not part of the migration, except the first, which it fixes:

1. `LLM_MODEL` with Anthropic fails before any request ("Unsupported model") for a model Koog does not list [M].
2. After a tool result, an answer with text **and** a tool call ends the exploration: Koog drops the call. `ToolLoop`
   first does the same. Fix proposed in its own commit after step 2: longer explorations, still 9 calls at most.
3. A cancelled run writes no row, so its tokens escape the budget, and `ResearchAgent` swallows the cancellation
   (`runCatching`). Fix proposed in its own commit, with both parts: rethrow in `ResearchAgent`, and
   `withContext(NonCancellable)` around the logging in `RunTracker`.

## 4. Risks, measures, stop thresholds

"Stop" means: do not switch, report to the owner.

| Risk | Known | Measure | Stop if |
| --- | --- | --- | --- |
| Size | App libraries: 64 MB with Koog, 195 MB with Spring AI [M]. Two jars make the difference: `openai-java-core` 75 MB, `anthropic-java-core` 52 MB. Everything else for the 3 providers: about 31 MB | size of `install/app/lib` with Koog left out, at step 4; size of the Docker image at step 6 | libraries over 210 MB, or the image grows by more than 150 MB |
| Ollama input tokens | Spring AI sends the reasoning back. Same conversation with and without it, 3 conversations on `qwen3.6:35b`: **+63, +21 and +43 %** [M]. Dropping it works on the real server | one recorded conversation sent by both adapters, input tokens compared | Spring over Koog by more than 5 % |
| Quality on Ollama | 3 replies classified alike, as many quotes in 3 pairs of explorations (spike) [M] | 12 labelled replies, 5 explorations of a fixed site and 3 dossiers per library | 2 correct intents fewer, fewer quotes in total, or any run that fails with Spring only |
| Cost of a run | same loop on both sides | model calls per run, in the scripted tests | one more call than Koog |
| Two libraries together (steps 3 to 5) | 253 jars, 213 MB, tests pass with OkHttp 5 and 4.12 [M] | full build with and without Koog | a version conflict that needs a forced downgrade |
| Memory, start time | [?] | heap after start and time to `/health`, both engines, no LLM call | more than 100 MB or 3 s over Koog |

**What to exclude.** `spring-ai-client-chat` is not needed with approach C (3 jars, 1 MB). No exclusion makes the
two SDK jars smaller. The only real lever is to replace `spring-ai-openai` with a small client of ours for Chat
Completions: 76 MB less, but one more provider to maintain. Not recommended now; it is the way out if size stops us.

Durations are not compared: Ollama is shared, and one exploration went from 1 to 10 minutes. A generation without an
output limit also ran for over 11 minutes, and Koog sets no limit either: the 15-minute timeout is the only bound.

## 5. Going back

- **Steps 1 to 4:** nothing to undo, the app runs on Koog.
- **Step 5:** `LLM_ENGINE=koog` and a restart. No migration, no stored format changes, so data written by either
  engine reads the same.
- **Step 6:** redeploy the previous image (GHCR keeps one tag per commit), or revert the removal commit. Removal is
  therefore a commit of its own.

If the comparison is bad, steps 1 and 2 still have value: tests on the loop, and agents that no longer know Koog.

## 6. Paid Anthropic calls, launched by the owner only

The README says Anthropic was never exercised with a real key, with Koog either. These calls prove the
provider, not only the switch. All inputs are invented: no prospect, no real site.

| Call | Model | Calls | Input tokens | Output tokens |
| --- | --- | --- | --- | --- |
| Classify a reply, plan a research (2 schemas) | Haiku 4.5 | 2 | 3,000 | 800 |
| Dossier, email draft, demand reply (3 schemas) | Sonnet 5 | 3 | 10,500 | 3,600 |
| Explore a fixed site: tools and signed thinking sent back | Sonnet 5 | about 5, 9 at most | 16,000 (72,000 at most) | 3,000 (18,432 at most) |
| **Total** | | **about 10, 14 at most** | **29,500** (85,500 at most) | **7,400** (28,672 at most) |

- **Prices:** Sonnet 5 at $2 in and $10 out, Haiku 4.5 at $1 in and $5 out, per million tokens. Source:
  [Anthropic pricing](https://platform.claude.com/docs/en/about-claude/pricing), read on 2026-12-26.
- **Cost:** about **$0.13**, and **$0.43** if every call reaches its limit. Token counts are estimates from the length
  of our prompts, not a count by Anthropic. **Only the 14 calls are enforced**, so
  $0.43 is not a strict maximum. Taxes are not included.
- **Safeguards:** a manual test, never run by the build; no retry, no repair; it stops after 14 calls. The owner
  runs it in their own terminal: no session handles the key or reads `.env`.
- **Pass:** the 5 schemas are accepted and parsed, the exploration ends with at least one verified quote, no answer is
  cut at 2,048 tokens (`StopReason.TRUNCATED` fails the test; Sonnet 5 thinks by default, and thinking counts), and
  the tokens we record match the replies.
- **Not proven by it:** writing quality at scale, the coach, cancelling a real call, a rate limit.

If the owner does not run it, stop after the Ollama comparison: production defaults to Anthropic.

## Decisions of the owner, 2026-12-27

1. The design is approved, approach C and the deliberate changes of section 3 included.
2. About 130 MB more in the app is accepted.
3. The paid Anthropic test may be **prepared, not run**. Only the owner launches it, with a key no session handles. The
   code stops it at 14 calls. $0.50 is an estimate with margin, not a cap.
4. Defects 2 and 3 are fixed along the way, each in its own commit, before the paid test.

Steps 5 and 6 start only after the report of step 4.

## Sources

Read on 2026-12-26 unless noted. Spring AI at tag [v2.1.1](https://github.com/spring-projects/spring-ai/tree/v2.1.1),
the latest release, pages `tools/loop`, `tools/reference` (limits), `tools/tool-calling-advisor`, `resilience/retry`,
`structured-output/native`, `integrations/models/*/chat` and `upgrading/anthropic-sdk`. Free support until 2027-12-31
([Spring generations](https://api.spring.io/projects/spring-ai/generations), read on 2026-12-23). Koog at tag
[1.4.0](https://github.com/JetBrains/koog/tree/1.4.0). The loop limits were measured
independently by two sessions. Defects 2 and 3 and the failed repairs were measured by bloom-kotlin, not re-run here.
