# Epic 05: Messages

**Goal.** `CorrelationApi`, start by message, and a `SignalApi` that refuses.

**Done when.** A waiting instance is moved on by a correlated message, a process is started by message and its
instance id returned, and `sendSignal` fails as documented.

*Met on 2026-12-30,* each part on the engine but the last, which sends nothing:

- moves a waiting instance on: `CorrelationApiIT`, "an instance that waits at a catch event moves on and has the payload, and one with another key does not"
- starts a process by message and returns its id: `StartProcessApiIT`, "each of fifty starts returns its own instance, which is the one its first task names"
- `sendSignal` fails as documented: `SignalApiImplTest`, "every signal fails its future with the same exception, and its payload is not asked for"

**Contract references.** D7, D25, D26, D27, D38. G1, G6, G7, G25, G28, G29.

**Model to follow.** `CorrelationApiImpl.kt`, `SignalApiImpl.kt` and `StartProcessApiImpl.kt` of the Camunda 8
adapter. Its `MessageStartInstanceResolver.kt` has no counterpart here, because the engine's answer names the
instance.

## F5.1 Correlation

### S5.1.1 Correlate

- [x] **Depends on:** S3.2.1.

**Instructions**

1. Implement `CorrelationApiImpl.correlateMessage`: `POST /messages` with the message name, `cmd.correlation.get().correlationKey` and the payload.
2. Supported restrictions: `tenantId` and `withoutTenantId`, which are ignored (D27). `messageId` and `messageTTL` are refused.

**Tests**

- An instance waiting at an intermediate catch event moves on and has the payload.
- The same for a boundary event and a receive task.
- `messageId` and `messageTTL` are refused; a `tenantId` is accepted and changes nothing.

**Note from E03, 2026-12-29.** Commands run through `EngineCommands.execute`. A restriction that is not supported is thrown by the call and does not
fail the future (decision 41); the same holds for S5.2.1 and S5.3.1. Whatever the command reads out of a map of the caller, as the restrictions, is read in `prepare`: the
caller may change the map afterwards.

**Notes of 2026-12-30** (decided by the Implementor)

- *An empty key is passed on.* `Correlation.withKey` always wants one, and a key that matches nothing is the only way through this API to an instance that waits by name
  alone. `Correlation.correlationVariable` is not used, as in the Camunda 8 adapter.
- *The key is in no log line,* since it is the application's data. The Camunda 8 adapter logs it. The engine quotes it in some of its errors, so it can be in the text of
  an exception.
- *A message reaches an event in a sub-process* a moment after the start was answered, and its payload stays in the sub-process unless that maps it (gap 4).
- *New gap 34:* the correlation key has to be a string.

**Evidence.** `CorrelationApiIT` (8 tests, on the engine) and `CorrelationApiImplTest` (12). Gap 34 is measured, and gap 2 for a message. 8 mutants, all killed: the key
not sent; an empty key left out; the payload not sent; the suppliers asked in each attempt; no repetition of a message that could not be sent; the restrictions unchecked;
a tenant refused; `messageTTL` accepted.

### S5.1.2 Nothing waits

- [x] **Depends on:** S5.1.1.

**Instructions**

1. Map `404` to `NoMatchingSubscriptionException` (D25), whose text says that a failed step behind the message gives the same answer. Map `201` without an `outcome` to `MessageNotConsumedException`.
2. Implement `correlation.retry-window`: repeat a `404` with a pause until the window closes.
3. When the answer says `started`, log a warning and complete the future (D25).

**Tests**

- Without a window: correlating before the instance waits fails the future. This measures G6.
- A message that an instance takes and whose next step fails: the future fails, and the instance has taken the message. This measures G25.
- Unit: `201` without a body fails the future, also with a window, and one request was sent.
- Two instances that wait for the same name and key: the second is `failed`. This measures G28.
- With a window: the same call succeeds when the instance reaches its wait state within the window.
- A key that matches nothing, with a start event of the same message name deployed, starts a new instance, completes the future and logs a warning that names the instance. This measures G7 and is the evidence for the warning on the reference page.

**Notes of 2026-12-30** (decided by the Implementor)

- *The two exceptions of instruction 1 do not exist.* A `404` is `ZenBpmException.NotWaiting`, which the client has since E02, and a `201` without an outcome is
  `ZenBpmException.OutcomeUnknown` with status 201. The options were two classes of the core, or two more in the sealed family of the client. The first would be missed by
  whoever catches `ZenBpmException`, and the second would say what is said already. Decision 25.
- *`500` is in doubt as well as `404`,* and has the same text. It names the message and says that it may have started an instance or reached one. One sentence fits every
  publication, since the engine decides which of the two a message does. It is another one than that of a start, and `inDoubtAt` takes it as a parameter.
- *`correlated` does not prove that the key matched.* An instance that waits by name alone takes a message whose key belongs to nobody, and the answer is the same.
  Nothing in the adapter claims otherwise. Gap 7.
- *The window* is the constructor parameter `retryWindow` of `CorrelationApiImpl`, and the repetition is `ZenBpmCommandRetry.untilSomethingWaits`, where the pauses and
  the clock are. The last message is sent when the window closes. An engine that is away is waited for with the time of every command, so an attempt can end after the
  window and is the last one then. An interrupt ends the window with the failure of the last attempt.
- *The harm a window can do* is more than "a second message": where the step behind a start event fails, each repetition leaves one more failed instance. Decision 25, and
  a test for each case.
- *A `201` without an outcome* needs a race at the engine, so a unit test holds it. (Corrected with the reviews: it can be had without one.) Tried by hand on 2026-12-30: of thirty messages, ten at once to each of three
  instances with an interrupting event sub-process, 21 were answered like that, three `correlated` and six `404`.

**Evidence.** `CorrelationApiIT` (12 more tests, on the engine), `CorrelationApiImplTest` (8 more), `ZenBpmCommandRetryTest` (6 more), `ZenBpmExceptionTest` (one more).
Gaps 6, 7 and 28 are measured, and 21 and 25 for a message. 20 mutants, all killed: the last pause not cut short; every failure repeated; the number of attempts never
told, or always; an interrupt ignored; a window without an end; an engine that is away not waited for; `404` or `500` not in doubt, or `400` in doubt; the window ignored,
or open by default; the sentence of a start; an answer without an outcome taken for success, an unknown outcome for a failure; no warning, or one with the key; a negative
window, or one beyond a year; a full stop too many.

## F5.2 Start by message

### S5.2.1 Start by message

- [x] **Depends on:** S5.1.1.

**Instructions**

1. For `StartProcessByMessageCmd`: `POST /messages` without a correlation key. Publications are not serialised (D38) and never repeated (D7). Refuse the restriction `businessKey` (D22).
2. Map `404` to a permanent error whose text names the message and does not guess the cause (D38).

**Tests**

- An instance of the process with that start message exists after the call.
- An unknown message name fails the future.
- A business key is refused. This measures G29.
- Fifty starts of one message name from parallel threads start fifty instances. v1.11.0 started seven; the test keeps the fix of G8 from being lost when the pin moves.

**Note from E03, 2026-12-29.** `StartProcessApiImpl` refuses `StartProcessByMessageCmd` as an unsupported command until this story. `businessKey` is in its
`getSupportedRestrictions()`, which is one set for all starts, so this start has to refuse it as `ensureNoBusinessKey` does; the text there names the
element. `inDoubtAt(404, 500)` in the package `command` adds that an instance may exist (gap 25).

**Notes of 2026-12-30** (decided by the Implementor)

- *A `404` is `ZenBpmException.NotWaiting`* and not the "permanent error" of instruction 2. It says more and is not repeated either. Its text and that of a `500` are
  those of a correlation, since an instance that waits without a key can take this message as well: "An instance may exist" would hide that.
- *`processDefinitionKey` stays in the supported set,* as in the Camunda 8 adapter, although it selects nothing here. The other option was to refuse it for this command.
  Decision 22 says so, and a note for the reference page.
- *A `404` while a new version is deployed is not rare* (the Orchestrator's trial of 2026-12-30: 98 of 320). Decision 38, and a note for the reference page.
- *New gap 35:* one process per message name. Decision 28 has a sentence for it.
- *The start of an instance that fails for another reason than an error of its step,* as a correlation key that is no string, is answered `500` too. So no failed instance
  is returned as started, as far as was seen.

**Evidence.** `StartProcessApiIT` (8 more tests), `StartProcessApiImplTest` (5 more), `DeploymentApiIT` (2 more). Gaps 8, 29 and 35 are measured, and 25 for a start by
message. 9 mutants, all killed: an empty key instead of none; the payload not sent, or asked for in each attempt; a business key lost; a window for starts; `404` or `500`
not in doubt; a message start at an element accepted; one of fifty starts answered and not made.

### S5.2.2 Return the started instance

- [x] **Depends on:** S5.2.1; its first test also needs S4.1.3. The token variable and the lookup that questions 1 and 15 discussed are not built (D38).

**Instructions**

1. Return `processInstanceKey` of the answer as `instanceId` when `outcome` is `started`.
2. Fail the future when `outcome` is `correlated`, or when the body or the key is missing, with the texts D38 describes.

**Tests**

- The returned `instanceId` is the key of the started instance, also for fifty parallel starts of the same message, and equals the instance id on the instance's first task.
- The instance has the payload of the command and no other variable.
- A message that only a waiting instance without a correlation key takes fails the future and names that instance.
- Unit: an answer without a body fails the future, and the text says that the outcome is unknown.

**Notes of 2026-12-30** (decided by the Implementor)

- *`correlated` is `ZenBpmException.Permanent` with the status 201.* The other option was `OutcomeUnknown`, but the outcome is known: an instance took the message. The
  text names it, and says that it may be the row of a sub-process.
- *Every other `201` without a key and `started` is `ZenBpmException.OutcomeUnknown`,* also an outcome a newer engine may add. A correlation completes in that last case,
  since it has nothing to return.
- *The meta* holds `processInstanceId` only, as decision 38 says.

**Evidence.** `StartProcessApiIT` (3 more tests, one with fifty starts whose first tasks a delivery of the adapter hands out) and `StartProcessApiImplTest` (2 more). 6
mutants, all killed: `correlated` returned as a started instance, or called unknown; an unknown outcome returned, or an answer without a key; a variable added to the
payload; the newest instance returned instead of the one that is named.

## F5.3 Signals

### S5.3.1 Signal refusal

- [x] **Depends on:** S3.1.1.

**Instructions**

1. Implement `SignalApiImpl.sendSignal` to return a future failed with `UnsupportedOperationException` whose message names gap 1 (D26).
2. `getSupportedRestrictions` returns an empty set.

**Tests**

- Unit: the future fails with the exception.
- Engine: a model with a signal catch event is refused at deployment; one with a signal start and a signal end event deploys and runs. This measures G1.

**Notes of 2026-12-30** (decided by the Implementor)

- *The future fails, and the call does not throw,* as the story and decision 26 say. Decision 41 has the opposite rule for what the engine cannot do at all. The other
  option was to follow 41 and throw. The story was followed: nothing is wrong with the command that its author could correct. Decision 26 is the named exception, and 41
  points to it.
- *Restrictions are not looked at,* or a signal with a tenant would be answered differently from one without. Decision 27 names the exception.
- *The text does not name gap 1,* although instruction 1 wants it. `CitationConventionTest` refuses the number of a gap in a source file, also in a text, because it would
  mean nothing to a user of the adapter. The text says in words what is missing.
- *The models that do not deploy* are made in the test out of models that do, with the signal in the place of the message. So the signal is what is refused, and no file
  in the repository is a model that cannot be deployed.

**Evidence.** `SignalApiImplTest` (2 tests) and `SignalModelsIT` (4, on the engine). Gap 1 is measured. Mutants, all killed: the refusal thrown instead of in the future;
a future that succeeds; the restrictions looked at; a tenant in the supported set; the payload asked for.

## Answers to the reviews of E05, 2026-12-30

Three independent reviews, all complete, no blocker: thirteen findings, all valid, all followed.

**Changed in the code**

- *A caller who gave up went on publishing.* A correlation whose future was cancelled or timed out sent messages until its window closed, and each of them can start an instance. The window now ends when
  the future is done. A call under way is still not taken back, its repetitions while the engine is away included (decisions 25 and 41). `CorrelationApiImplTest` ("a caller who gives up ends the window, and
  no further message is sent"), `ZenBpmCommandRetryTest` ("no message is published for a sender who gave up").
- *A last answer without an outcome hid the messages before it.* Every other failure says that there were several; this one now does too. `CorrelationApiImplTest` ("an answer that names no outcome does not
  hide the messages that were sent before it").
- *`correlated` was said to prove that the payload arrived.* It does not: at the limit of nested instances the message is used up and there is an incident instead, and a step that fails behind a sub-process is
  not in the answer (both tried by hand on 2026-12-30). The text of a start by message, the KDoc and decisions 25 and 38 claim less now.

**Changed in what the documents say about the engine,** each with a test on the engine

- *Deploying the second process of a message name again does help,* as soon as the name is free, and is needed then. Gap 35 and decision 28 said the opposite. `DeploymentApiIT`.
- *An instance with an incident takes no message,* also not in a branch that still waits: `500`, and the message is lost. New gap 36. `CorrelationApiIT`.
- *A key expression that gives an empty string* makes an instance wait as if it had no key, so it takes whatever matches nothing. Gaps 7 and 34. `CorrelationApiIT`.
- *A `201` without an outcome needs no race:* an instance that is through and only waits for its event sub-process to end answers like that every time. `CorrelationApiIT`.
- *A receive task that starts instances* as a cause of `404` had no test. `StartProcessApiIT`.

**Smaller:** a signal is tested in every execution mode; two tests no longer need an answer within a fraction of a second; decision 7, two class comments, the draft of decision 38 and the draft of the reference
page know the retry window; the comment of `LONGEST_TIME` promises what is checked.

Four more mutants, all killed: the window that ignores giving up; the future not handed on; the missing outcome let through; a signal that looks at the mode.

**Build** with the fixes, on four cores: `./mvnw clean verify` green, 637 unit tests and 194 engine tests, none skipped.
