# Spring AI adapter and comparison Implementation Plan (steps 3 and 4)

> **For agentic workers:** Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Put Spring AI behind `ModelClient`, selectable with `LLM_ENGINE=spring`, and measure it against Koog.

**Architecture:** One internal file turns a `ModelRequest` into one Spring `ChatModel` call. The loop, the repair, the limits
and the counting of step 2 do not change. Koog was to stay the default until
the report of step 4: the owner chose Spring by default on 2026-12-27, and no comparison on Ollama
(task 5 is written, not run).

**Tech Stack:** Spring AI 2.1.1 (Anthropic, OpenAI and Ollama modules, no Spring container), Kotlin, `kotlin.test`.

**Spec:** `docs/superpowers/specs/2026-12-26-spring-ai-migration-design.md`. Read it first; this plan does not repeat it.

**Starts when:** step 2 and the fixes of defects 2 and 3 are committed, and the orchestrator says so. Names below are the
design's; if step 2 chose others, step 2 wins. The settings of task 2 and the Gradle task of task 6 were tried in
`.worktrees/spike-spring-ai`.

## Global constraints

- No Spring dependency before task 2. Every Spring, `com.anthropic`, `com.openai` and `okhttp3` import in one file.
- No real provider in a test: addresses are local. No session launches `paidAnthropicTest` or handles a key.
- Never start Bloom on the real database. Never read `.env`. No em dash. English comments, French test names.
- Each task: test first, seen failing, then the code. Fast loop while working, `./gradlew build` at the end of each task.
- Leave the work uncommitted: the orchestrator reviews and commits. Steps 5 and 6 are out of this plan.

## Review focus

- An OpenAI-compatible server puts free text in its error `type`: only `[A-Za-z0-9_.-]{1,60}` may reach the log, for both
  engines (`Refusal` in `Model.kt`, task 3).
- `OPENAI_BASE_URL=http://localhost:1234/`, with a final slash: same path as without it (task 2).
- A key or an address left in the environment of the machine: never used in place of the configured one (task 2).
- The server stops in the middle of an exploration: one failed run with its tokens, not a cancellation (task 3).
- An answer with no usage: the run is logged with 0 tokens and a warning (task 3).

## Files

| File | Role |
| --- | --- |
| `agents/src/main/.../agents/SpringModelClient.kt`, next to `KoogModelClient.kt` | new, all `internal`: the three clients, the conversion, the errors, the cancellation |
| `agents/src/main/.../agents/Llm.kt` | `LlmEngine`, `LlmConfig.engine`, Anthropic address, choice of the client |
| `gradle/libs.versions.toml`, `agents/build.gradle.kts` | Spring AI BOM and 3 modules in `implementation`; test tasks |
| `app/.../config/BloomConfig.kt`, `.env.example`, `README.md` | `LLM_ENGINE` |
| `agents/src/test/.../agents/FakeModelServer.kt`, `FakeModelServerTest.kt` | from the spike: replaces the server of step 1 |
| `agents/src/test/.../agents/SpringWireTest.kt`, `SpringBoundaryTest.kt` | test 13, and the import rule |
| `agents/src/test/.../agents/ModelCallTest.kt` | cases 9 to 13, now run on both engines |
| `agents/src/test/.../agents/SentRequests.kt` | reads what a provider receives, for the records of both engines |
| `agents/src/test/.../agents/live/` | `OllamaRelay.kt`, `EngineComparisonTest.kt`, `CallCap.kt`, `CallCapTest.kt`, `PaidAnthropicTest.kt` |

---

### Task 1: the fake server of test 13

**Produces:** `Answer(body, status = 200, delayMs = 0, dropped = false)`; `FakeModelServer(vararg Answer)` next to today's
`FakeModelServer(vararg String)`; `Request.connection: Int`; `ProviderAnswers.text(provider, text, cut = false)` and
`ProviderAnswers.refusal(provider, status, type, message)`.

- [ ] Copy `FakeModelServer.kt` and `FakeModelServerTest.kt` from `.worktrees/spike-spring-ai`, same package. The names of
  step 1 are kept: its 33 freeze tests pass unedited on this server. Carry over what step 2 added to the file since.
- [ ] Run `./gradlew :agents:test`. Expected: green, 4 more tests.

### Task 2: the three clients

**Produces:** `internal fun springLlm(config: LlmConfig, timeout: Duration = 15 minutes): Llm`, like step 2's `koogLlm`.
`LlmConfig.baseUrl` is read for Anthropic since step 2.

Exact settings. In the spike, leaving out the retries, the connection setting, the timeout, `/v1`, `maxTokens`, `numCtx` or
the removal of the reasoning each made a test fail:

| Setting | Anthropic | OpenAI | Ollama |
| --- | --- | --- | --- |
| Retries | `options.maxRetries(0)` | same | `retryTemplate(RetryTemplate(RetryPolicy.withMaxRetries(0)))` |
| No hidden second send | `httpClientBuilderCustomizer { it.maxIdleConnections(0).keepAliveDuration(Duration.ofSeconds(1)) }` (the two go together) | same | not needed: the JDK client does not resend |
| Nor on a 408, a 503 with `Retry-After: 0` or a 307 | the interceptor makes each body one-shot | same | not needed |
| 15 minutes per call | `options.timeout(...)` on the client; the options of a call inherit it | same | `JdkClientHttpRequestFactory.setReadTimeout(...)` |
| 60 s to connect | default of the SDK, checked | same | `HttpClient.newBuilder().connectTimeout(...)` |
| Address, always set | `baseUrl` or the default | (`baseUrl` or `https://api.openai.com`) without final `/`, plus `/v1` | `baseUrl` or `DEFAULT_OLLAMA_URL` |
| Key, always set | `apiKey`, required | `apiKey` or `not-needed` | none |
| Other | `maxTokens(2048)` | none | `numCtx(contextLength)` |
| Cancellation | `it.interceptor(SingleCalls)` in the same customizer | same | thread interruption |
| Sent back with a tool call | the `AssistantMessage` as received, in `ProviderPart` | text and calls | text and calls, **no reasoning** |

- [ ] In `agents/build.gradle.kts`, give `tasks.test` dead addresses and false keys: `ANTHROPIC_BASE_URL` and
  `OPENAI_BASE_URL` at `http://127.0.0.1:9`, `ANTHROPIC_API_KEY`, `ANTHROPIC_AUTH_TOKEN` and `OPENAI_API_KEY` at
  `from-environment`. A forgotten setting then fails a test instead of reaching a provider.
- [ ] Write `SpringWireTest`, abstract, with one subclass per provider (no JUnit parameters in the project), cases 1 to 7.
- [ ] See it fail with the clients built without the settings, then write `SpringModelClient` until it passes.

**Test 13, case by case.** Each case runs for the three providers.

| # | Case | Asserts |
| --- | --- | --- |
| 1 | Plain call | `request-<provider>.txt` of `golden/spring`: path, key header, API version, model, `max_tokens` or `num_ctx`, and no other field, so no temperature. `x-stainless-timeout: 900` for the two SDKs |
| 2 | Address and key | those of the configuration, never `from-environment`; final slash; OpenAI without a key sends `Bearer not-needed` |
| 3 | Structured call | the schema inside `schema-<provider>-*.json`, equal as text for the 5 outputs |
| 4 | Tools | names, descriptions and schemas inside `tools-<provider>.json`, for the 7 tools |
| 5 | Tool loop with one failing tool | `conversation-<provider>.json` of `golden/spring`: Anthropic signature sent back, no Ollama reasoning, JSON-quoted result |
| 6 | Stop reason | `END`, `TOOL_CALLS`, `TRUNCATED` |
| 7 | Exactly one request | on 400, 429, 500, and on `Answer(dropped = true)` after a first good answer (the case that catches the hidden second send) |
| 8 | Refused schema | 501: one second request with the format in the prompt, then none with a schema. No such fallback on 500 |
| 9 | Failures | `refusal(400, "invalid_request_error", "SECRET BODY")` gives `HTTP 400 (anthropic)`; `SECRET BODY` is in neither the message, the causes nor the log; the error type is in the log |
| 10 | Timeout | `Answer(delayMs = 5_000)` with a timeout of 400 ms: `ModelTimeoutException`, one request |
| 11 | Dropped, or nobody listening | `ModelNetworkException` |
| 12 | Empty, or not JSON | `ModelAnswerException` |
| 13 | Cancelled during the call | `CancellationException` in under 1 s while the server waits 5 s |

**Reuse of the golden files.** Cases 3 and 4 read the files of step 1 and compare what a model reads. Only 6 files get a
Spring version, in `golden/spring/`: `request-*.txt` and `conversation-*.json`. Their difference from Koog's must be the
table "Differences accepted on the wire" of the design, line for line. Anything else is a defect, not a new golden file.

### Task 3: failures and cancellation

**Produces:** the `ModelException` family of the design, thrown by `SpringModelClient.call`.

- [ ] Write cases 8 to 13 and the five review focus tests. See them fail.
- [ ] Map, in this order: `currentCoroutineContext().ensureActive()` first; `AnthropicServiceException` and
  `OpenAIServiceException` by `statusCode()`, with `errorType()` and `type()` for the log; for Ollama a
  `ResponseErrorHandler` of ours, because Spring keeps the status only in a message that holds the body; then
  `InterruptedIOException` or `HttpTimeoutException` anywhere in the causes: timeout; any other `IOException`: network;
  anything else, and an answer without text or tool call: `ModelAnswerException`.
- [ ] Call inside `runInterruptible(Dispatchers.IO)`, with the watcher of the spike (`SpringLlm.cancellable`), which
  closes the OkHttp call. No `withTimeout`.

### Task 4: `LLM_ENGINE`

**Produces:** `enum class LlmEngine { KOOG, SPRING }` with `parse(value)`, like `LlmProvider`; `LlmConfig.engine`, default
`KOOG`.

- [ ] `BloomConfigTest`: absent or blank gives `KOOG`; `spring` and `SPRING` give `SPRING`; `autre` throws
  `IllegalArgumentException` with the two possible values.
- [ ] `Llm.from` picks the client; `describe()` ends with `moteur : koog` or `moteur : spring`, so the startup log says
  which one runs.
- [ ] `.env.example` and the settings table of the README: temporary, `koog` by default, removed with Koog.
- [ ] `SpringBoundaryTest`: no source file outside `SpringModelClient.kt` imports `org.springframework`, `com.anthropic`,
  `com.openai` or `okhttp3`. See it fail with an import added on purpose.

### Task 5: free comparison on Ollama

**Protocol.** Model `qwen3.6:35b`, the only chat model installed; it answers 501 to a schema, so this covers the format in
the prompt, not the native schema. Before starting, `GET /api/ps` and the owner's agreement that nothing else uses the
model. Both engines go through `OllamaRelay`, a local server that forwards to Ollama and adds `num_predict: 4000`: without
a limit, one generation ran for over 11 minutes. Koog and Spring alternate (K S, S K, K S). All data is invented.

| Measure | How | Stop if |
| --- | --- | --- |
| Input tokens | one recorded conversation of 5 tool rounds, sent once by each adapter with `num_predict: 1`; `prompt_eval_count` of each call, summed | Spring over Koog by more than 5 % |
| Classification | 12 labelled replies, at least one per intent used by the workflow | 2 correct intents fewer with Spring |
| Exploration | 5 runs per engine on a fixed site of 4 pages | fewer verified quotes in total with Spring |
| Dossier | 3 per engine, same facts | a run that fails with Spring only |
| Calls per run | scripted tests, both engines | one more than Koog |
| Size | `:app:installDist` with an init script that excludes the group `ai.koog` from `runtimeClasspath`, then the sum of the jars. 197 MB in the spike | over 210 MB |
| Memory and start | throwaway PostgreSQL container, both engines, Ollama address `http://127.0.0.1:9` so that no model is called; 3 starts each, median of the time to `/health` and of the heap after `jcmd <pid> GC.run` | more than 3 s or 100 MB over Koog |

- [ ] `EngineComparisonTest`, tagged `ollama`, excluded from `test`, run by `./gradlew :agents:compareEngines`. It writes
  `agents/build/reports/engine-comparison.md`: each measure, its threshold, and the count of answers cut by the limit.
- [ ] Run it, once. About 45 minutes on an idle machine, from the times already seen with this model.
- [ ] A threshold passed: stop, keep `koog`, report. No threshold is changed after the run.

### Task 6: the paid test, prepared and not run

**Produces:** `CallCap(client: ModelClient, total: Int) : ModelClient` with `suspend fun <T> phase(calls: Int, block: suspend () -> T): T`.
A call over the total or over its phase throws before it leaves.

- [ ] `CallCapTest`, free, in the normal build: the 15th call of 14 never reaches the client; a phase of 1 refuses its
  second call; a failed call counts.
- [ ] `PaidAnthropicTest`, tagged `paid`: one test, the real agents on the fakes, `maxRepairs = 0` for the writer and the
  demand reply. Cheapest first, and it stops at the first failure:

| Phase | Calls at most |
| --- | --- |
| Reply classification, then demand research plan (Haiku) | 1 + 1 |
| Demand reply, then draft (Sonnet) | 1 + 1 |
| `research()`: exploration of the fixed site, then dossier (Sonnet) | 9 + 1 |
| **Total, enforced by `CallCap`** | **14** |

- [ ] It passes if the 5 answers parse without repair, the `research-explore` run is a success with at least one verified
  quote, no reply is `TRUNCATED`, and the tokens in `agent_runs` equal the sum of the replies. It writes
  `agents/build/reports/paid-anthropic.md`: per call, the model, tokens and stop reason, then the cost at the prices of
  the design. No key in it.
- [ ] Gradle task `paidAnthropicTest`: `includeTags("paid")`, `testLogging.showStandardStreams = true`,
  `outputs.upToDateWhen { false }`, `outputs.cacheIf { false }`, `notCompatibleWithConfigurationCache(...)` so that the key
  is not written to disk. `tasks.test` gets `excludeTags("paid", "ollama")`, and nothing depends on the new task.
- [ ] Check it with the test's address on `FakeModelServer` and a false key. Then leave it for the owner.

**How the owner launches it.** In their own terminal, not in a Claude session (nor with `!`), from
`.worktrees/spring-ai`:

```bash
read -rs "ANTHROPIC_API_KEY?Anthropic key: " && export ANTHROPIC_API_KEY
./gradlew :agents:paidAnthropicTest --no-daemon
unset ANTHROPIC_API_KEY
```

It makes at most 14 calls, for about $0.13. Then the owner says it is done, and a session reads the report file.

### Task 7: report

- [ ] `./gradlew build --rerun-tasks`, with the test counts per module.
- [ ] Send the orchestrator the comparison table with its thresholds, what was not verified, and one recommendation:
  switch, or stay on Koog. Steps 5 and 6 wait for the answer.
