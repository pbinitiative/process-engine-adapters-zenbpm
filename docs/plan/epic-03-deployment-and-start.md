# Epic 03: Deployment and start

**Goal.** `DeploymentApi` for BPMN and `StartProcessApi` by definition and at an element.

**Done when.** A test deploys a model and starts it through the API, and the returned ids are the engine's keys.

*Met on 2026-12-29.* `StartProcessApiIT`, "a model is deployed and started through the API, and the returned ids are the keys of the engine", reads
the definition and the instance back under the returned ids. "a start at an element begins there, with the payload" does it for a start at an
element.

**Contract references.** D7, D22, D23, D27, D28, D41. G18, G19, G25, G29.

**Model to follow.** `process-engine-adapters-camunda-8/engine-adapter/c8-core/.../deploy/DeploymentApiImpl.kt`
and `.../process/StartProcessApiImpl.kt`.

## Before the stories: Java 21

The maintainer answered question 19 on 2026-12-29: every module moves to Java 21 (decision 45). The first commit of this epic does it.

**Evidence.** `TZ=Etc/UTC ./mvnw clean verify` on JDK 21 builds all eight projects: 318 unit tests and 72 engine tests, none skipped. On
Temurin 17.0.21.1 the same command ends in the root project, before anything is compiled: "This build needs JDK 21 or newer, and Maven
runs on Java 17.0.21.1. Point JAVA_HOME to a newer JDK." `actionlint` 1.7.12 passes.

## F3.1 Deployment

### S3.1.1 Deploy BPMN

- [x] **Depends on:** S2.1.3.

**Instructions**

1. Implement `DeploymentApiImpl.deploy`: require at least one resource; ignore a tenant (D27); refuse any resource that is neither `.bpmn` nor `.dmn` before the first call; send `.bpmn` resources one by one in order. `.dmn` follows in S9.1.1 and is refused until then.
2. Return `DeploymentInformation` with the definition keys joined by commas, `deploymentTime = null`, `tenantId = null`.
3. Run on the command executor (D39) and complete the future when the last call has answered. Set up the handling of `ExecutionMode` here, for every API: `PREFLIGHT_CHECK` is refused before the first call (D41).

**Tests**

- A deployed model is returned by `GET /process-definitions/{key}`.
- Deploying the same resource twice returns the same key.
- A bundle whose second resource is invalid fails, and the first resource is deployed. This measures G18.
- A command with a tenant is deployed as one without, and `DeploymentInformation.tenantId` is `null`.
- A command with `PREFLIGHT_CHECK` is refused and no request reaches the engine.
- Deploying version 1 again after version 2 makes it the latest once more; with version tags it does not. This measures the limit in D28.

**Notes of 2026-12-29** (decided by the Implementor)

- *One class runs the commands of every API, `EngineCommands`.* It handles the execution mode, turns a failure into a failed future, and hands an
  API the engine only through the repetition of `ZenBpmCommandRetry`. Later epics build on it.
- *How a refusal arrives was open*: the plan says "throws", "fails the future" and "is refused", and the Camunda 8 adapter mixes them. What is wrong
  with the command is thrown by the call, what happens later fails the future (decision 41).
- *The commands of version 1.8 cannot name a mode.* `PREFLIGHT_CHECK` is tested with a spy of the command, the modes with a command of the
  test's own.
- *The executor is passed in, and is meant to be one virtual thread per command* (decision 39). The architecture had a pool that grows.
- *Streams are read on the caller's thread before `deploy` returns.* A caller may close them as soon as it has the future. The adapter does not
  close them.
- *`NamedResource.fromFile` of version 1.8 returns a stream that is closed already.* It cannot be repaired here. The error names the file and says what to do;
  S11.1.1 has a note for the reference page.
- *A file with several processes is refused* (decision 46, gap 32). The brief had found that only the last process is stored. It is worse: the
  engine adds the elements of all of them to it, and an instance runs them together. An empty process in front of the last one is accepted.
- *Decision 7 announced a limit of its own for repeating a deployment.* There is none in time, and decision 28 says why.
- *`TcpRelay` can swallow the answers only*, for the case that the engine acted and nobody heard of it.

**Evidence.** `DeploymentApiIT` (10 tests), `DeploymentApiImplTest` (21), `EngineCommandsTest` (15), `BpmnProcessesTest` (9), and one more in `TcpRelayTest`. 25
mutants, all killed: the preflight check not refused; a synchronous command on the executor, an asynchronous one on the caller's thread; an `Error`
lost, a failure wrapped, a rejected command thrown; the command prepared late; a call and a read without repetition, and a deployment
without it on an engine; an empty bundle, another ending, an ending in upper case, names checked too late; a closed stream, an empty one;
several processes sent, an empty one refused in front and accepted behind; each failure called a refusal, its class lost; nested elements
counted, a document type read, an undeclared prefix refused; the tenant returned. Gap 18: a bundle whose second resource is refused leaves the first one deployed, and
version 1 sent again after version 2 becomes version 3, or with a version tag stays where it is. Gap 2 for a deployment.

## F3.2 Start

### S3.2.1 Start by definition

- [x] **Depends on:** S3.1.1.

**Instructions**

1. Implement `StartProcessApiImpl.startProcess` for `StartProcessByDefinitionCmd`: `POST /process-instances` with `bpmnProcessId`, the payload, and the business key when the restriction is set.
2. Supported restrictions: `processDefinitionKey`, `businessKey`, and `tenantId` and `withoutTenantId`, which are ignored (D27). Everything else is refused through `ensureSupported`.
3. Return `ProcessInformation` with the instance key and the meta of [analysis 02, section 1](../analysis/02-api-requirements-mapping.md).

**Tests**

- The returned `instanceId` is found by `GET /process-instances/{key}`, with the payload as variables and the business key.
- An unknown definition key fails the future with a permanent error.
- A `tenantId` restriction is accepted and changes nothing: the instance starts as without it.
- A process whose first step fails: the future completes with the instance's id, and a warning is logged.

**Notes of 2026-12-29** (decided by the Implementor)

- *`getSupportedRestrictions()` is one set for all start commands*, since the API has one method for it. `businessKey` is in it and will be refused by
  the starts that cannot carry it (S3.2.2, S5.2.1).
- *The payload supplier runs on the thread of the command, once and before the first call*, as in the Camunda 8 adapter. One that throws fails the future with
  nothing sent.
- *A command that is not supported is named by its class.* The text of the command itself would hold its restrictions, the business key among them.
  `StartProcessByMessageCmd` is refused like that until S5.2.1.
- *A process that calls one nobody deployed is the fixture for a first step that fails*, `calls-nobody.bpmn`. An input mapping that cannot be evaluated does not fail it.
- *A `409` or a `500` can follow a stored instance here as well.* That was found with S3.2.2 and is built there.

**Evidence.** `StartProcessApiIT` (8 tests) and `StartProcessApiImplTest` (10). 11 mutants, all killed: the business key not sent; the payload asked for
again in a repetition; restrictions not checked; a command quoted; no warning, one for each instance, one with the business key; a tenant
refused; the meta mixed up; a start repeated by the client's class, and by a loop of the API's own.

### S3.2.2 Start at an element

- [x] **Depends on:** S3.2.1.

**Instructions**

1. For `StartProcessByDefinitionAtElementCmd`: read the latest definition of the `bpmnProcessId`, then `POST /modify/start-process-instance` with the element id (D23).
2. Refuse the restriction `businessKey` for this command (D22, G29). Take the `bpmnProcessId` of the meta from the command; the answer lacks it.
3. Refuse `StartProcessByMessageAtElementCmd` and any unknown command with `IllegalArgumentException`.

**Tests**

- The history of the started instance begins at the chosen element.
- After a second version is deployed, the start uses the second version.
- An unknown element id fails the future.
- A start at an element with a business key is refused.
- A chosen element that fails at once: the future fails, its text says that an instance may exist, and one instance is in the engine. This measures G25.

**Notes of 2026-12-29** (decided by the Implementor)

- *The lookup is made again for two seconds when the engine knows no version of the process* (decision 23). A node of a cluster may lag behind a
  deployment (gap 23). The story says only "read the latest definition". Without this, deploying and starting in a row could fail there; an
  older version from such a node goes unnoticed. Two seconds is a guess, since no cluster was measured. It is a constructor parameter.
- *A process that is not found fails like one that is unknown at a start by definition*, with `ZenBpmException.Permanent`. No `404` is claimed,
  because the engine's answer was an empty list.
- *`409` says too that an instance may exist, and a start by definition is in doubt as well.* The plan knew `404` and `500`, at an element and by message.
  When the first step calls a process whose versions are all archived, the engine stores the instance and answers `409`, at an element and by
  definition. This story therefore changes the start of S3.2.1: its text says so for `409` and `500`. A `404` there means that nothing was started.
  The function is `inDoubtAt`, with the statuses of the call, and the start by message can use it.
- *The text says "may" also where the process itself is archived* and nothing was started. The status is the same, and the adapter does not read the
  engine's texts (decision 7).
- *An answer `201` with a failed instance is warned of here too.* The engine gives it at an element only on a rare path, so a unit test holds it
  and no engine test.

**Evidence.** `StartProcessApiIT` (15 tests, 7 of them new) and `StartProcessApiImplTest` (23, 13 new). 19 mutants, all killed: the doubt never expressed,
always, not for each single status at both starts, for a `404` by definition, about the lookup; the business key taken; the other restrictions
unchecked; the first definition of the list, the lower key, the list of all versions; one look only; the payload asked for late; the process of the
answer in the meta; a `404` claimed; another element. Gap 25: a call activity as the chosen element is answered `404` when nobody deployed the process it
calls, and `409` when that process is archived; each time the engine has one instance in state `failed`. By definition the first case is answered
`201` and the second `409`. An unknown element is answered `500` and leaves none. Gaps 19 and 29 as planned.

## Answers to the reviews of E03, 2026-12-29

Three reviews of the head `eaf16c7`, no Blocker. Eleven findings, all valid:

- *A file that is not well-formed passed the check for several processes.* The engine takes some that the JDK's parser refuses, with a line break in
  front of the XML declaration or with text behind the root element, and merges their processes. Decision 46 had said that it answers `400`. The
  adapter refuses every file it cannot parse. `DeploymentApiIT` shows what the engine does with them.
- *An empty process in front of the last one is not without effect.* Its name shows where the last one has none, which is documented and tested. Its
  id would become that of a last process without one, so such a file is refused.
- *A command that was cancelled while it waited for its thread was executed.* It is skipped, as with `supplyAsync` (decision 41).
- *"Was not deployed" could be wrong after a repetition*, whose first attempt may have deployed the resource. The text says so then (decision 28).
- *The business key was read from the caller's map after the call had returned.* It is read before.
- *A `500` behind a stored instance had no engine test.* A gateway that no flow leaves, in the new model `no-way-out.bpmn`, gives one at an
  element. By definition the same model is answered `201` with a failed instance (gap 25).
- *Three promises had no test*: that an explained failure keeps its class and its cause (`ZenBpmExceptionTest`), that the streams are not closed,
  and the two seconds of the lookup.
- *The JDK's parser printed to the standard error stream* for bytes that are not UTF-8. The file is decoded before, and one in another
  encoding is refused; the engine answers `400` to it.
- *`StartProcessApiImpl` had no constructor without the lookup time for Java.* It has one.

22 mutants, 21 killed: the cancelled command run; the attempts not counted; a missing id accepted behind another process, and refused alone; the byte
order mark kept; wrong bytes replaced; a malformed file and one in another encoding sent; the parser's reason with its line breaks; the streams
closed; the key read late; a lookup of zero and of one second; four classes of an explained failure, and their causes. The one that survives lets the parser decode a
file that was already checked to be UTF-8, which changes nothing.

`TZ=Etc/UTC ./mvnw clean verify` on JDK 21 (eight projects): green, 83 unit tests and 29 engine tests in `zenbpm-core`, 222 and 64 in
`zenbpm-client`, 28 and 8 in `zenbpm-test-container`, 77 in `adapter-testing`, none skipped.
