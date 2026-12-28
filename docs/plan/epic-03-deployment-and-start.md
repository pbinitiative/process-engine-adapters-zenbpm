# Epic 03: Deployment and start

**Goal.** `DeploymentApi` for BPMN and `StartProcessApi` by definition and at an element.

**Done when.** A test deploys a model and starts it through the API, and the returned ids are the engine's keys.

**Contract references.** D22, D23, D27, D28. G18, G19.

**Model to follow.** `process-engine-adapters-camunda-8/engine-adapter/c8-core/.../deploy/DeploymentApiImpl.kt`
and `.../process/StartProcessApiImpl.kt`.

## F3.1 Deployment

### S3.1.1 Deploy BPMN

- [ ] **Depends on:** S2.1.3.

**Instructions**

1. Implement `DeploymentApiImpl.deploy`: require at least one resource; ignore a tenant (D27); refuse any resource that is neither `.bpmn` nor `.dmn` before the first call; send `.bpmn` resources one by one in order. `.dmn` follows in S9.1.1 and is refused until then.
2. Return `DeploymentInformation` with the definition keys joined by commas, `deploymentTime = null`, `tenantId = null`.
3. Run on the adapter's executor and complete the future when the last call has answered.

**Tests**

- A deployed model is returned by `GET /process-definitions/{key}`.
- Deploying the same resource twice returns the same key.
- A bundle whose second resource is invalid fails, and the first resource is deployed. This measures G18.
- A command with a tenant is deployed as one without, and `DeploymentInformation.tenantId` is `null`.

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

### S3.2.2 Start at an element

- [ ] **Depends on:** S3.2.1.

**Instructions**

1. For `StartProcessByDefinitionAtElementCmd`: read the latest definition of the `bpmnProcessId`, then `POST /modify/start-process-instance` with the element id (D23).
2. Refuse `StartProcessByMessageAtElementCmd` and any unknown command with `IllegalArgumentException`.

**Tests**

- The history of the started instance begins at the chosen element.
- After a second version is deployed, the start uses the second version.
- An unknown element id fails the future.
