# Epic 05: Messages

**Goal.** `CorrelationApi`, start by message, and a `SignalApi` that refuses.

**Done when.** A waiting instance is moved on by a correlated message, a process is started by message and its
instance id returned, and `sendSignal` fails as documented.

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

- *An empty key is passed on.* `Correlation.withKey` always wants one, and a key that matches nothing is the only way through this API to an instance that waits by name alone.
  `Correlation.correlationVariable` is not used, as in the Camunda 8 adapter.
- *The key is in no log line,* since it is the application's data. The Camunda 8 adapter logs it. The engine quotes it in some of its errors, so it can be in the text of an exception.
- *A message reaches an event in a sub-process* a moment after the start was answered, and its payload stays in the sub-process unless that maps it (gap 4).
- *New gap 34:* the correlation key has to be a string.

**Evidence.** `CorrelationApiIT` (8 tests, on the engine) and `CorrelationApiImplTest` (12). Gap 34 is measured, and gap 2 for a message. 8 mutants, all killed: the key not sent; an empty key left out; the payload not
sent; the suppliers asked in each attempt; no repetition of a message that could not be sent; the restrictions unchecked; a tenant refused; `messageTTL` accepted.

### S5.1.2 Nothing waits

- [ ] **Depends on:** S5.1.1.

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

## F5.2 Start by message

### S5.2.1 Start by message

- [ ] **Depends on:** S5.1.1.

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

### S5.2.2 Return the started instance

- [ ] **Depends on:** S5.2.1; its first test also needs S4.1.3. The token variable and the lookup that questions 1 and 15 discussed are not built (D38).

**Instructions**

1. Return `processInstanceKey` of the answer as `instanceId` when `outcome` is `started`.
2. Fail the future when `outcome` is `correlated`, or when the body or the key is missing, with the texts D38 describes.

**Tests**

- The returned `instanceId` is the key of the started instance, also for fifty parallel starts of the same message, and equals the instance id on the instance's first task.
- The instance has the payload of the command and no other variable.
- A message that only a waiting instance without a correlation key takes fails the future and names that instance.
- Unit: an answer without a body fails the future, and the text says that the outcome is unknown.

## F5.3 Signals

### S5.3.1 Signal refusal

- [ ] **Depends on:** S3.1.1.

**Instructions**

1. Implement `SignalApiImpl.sendSignal` to return a future failed with `UnsupportedOperationException` whose message names gap 1 (D26).
2. `getSupportedRestrictions` returns an empty set.

**Tests**

- Unit: the future fails with the exception.
- Engine: a model with a signal catch event is refused at deployment; one with a signal start and a signal end event deploys and runs. This measures G1.
