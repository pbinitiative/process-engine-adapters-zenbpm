# Epic 03: Deployment and start

**Goal.** `DeploymentApi` for BPMN and `StartProcessApi` by definition and at an element.

**Done when.** A test deploys a model and starts it through the API, and the returned ids are the engine's keys.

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

- [ ] **Depends on:** S2.1.3.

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

## F3.2 Start

### S3.2.1 Start by definition

- [ ] **Depends on:** S3.1.1.

**Instructions**

1. Implement `StartProcessApiImpl.startProcess` for `StartProcessByDefinitionCmd`: `POST /process-instances` with `bpmnProcessId`, the payload, and the business key when the restriction is set.
2. Supported restrictions: `processDefinitionKey`, `businessKey`, and `tenantId` and `withoutTenantId`, which are ignored (D27). Everything else is refused through `ensureSupported`.
3. Return `ProcessInformation` with the instance key and the meta of [analysis 02, section 1](../analysis/02-api-requirements-mapping.md).

**Tests**

- The returned `instanceId` is found by `GET /process-instances/{key}`, with the payload as variables and the business key.
- An unknown definition key fails the future with a permanent error.
- A `tenantId` restriction is accepted and changes nothing: the instance starts as without it.
- A process whose first step fails: the future completes with the instance's id, and a warning is logged.

### S3.2.2 Start at an element

- [ ] **Depends on:** S3.2.1.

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
