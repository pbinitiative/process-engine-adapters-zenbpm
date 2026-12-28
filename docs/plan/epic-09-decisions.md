# Epic 09: Decisions

**Goal.** DMN resources in `DeploymentApi`, and `EvaluateDecisionApi`.

**Done when.** A DMN table is deployed and evaluated through the API.

**Contract references.** D28, D29.

**Model to follow.** `process-engine-adapters-camunda-8/engine-adapter/c8-core/.../decision/`.

## F9.1 Decisions

### S9.1.1 Deploy DMN

- [ ] **Depends on:** S3.1.1.

**Instructions**

1. Send `.dmn` resources of a bundle to `POST /dmn-resource-definitions`, in the order of the bundle.
2. Add their keys to `deploymentKey`.

**Tests**

- A deployed decision is listed by the engine.
- A bundle of one BPMN and one DMN resource deploys both, and a business rule task of the process finds the decision.

### S9.1.2 Evaluate

- [ ] **Depends on:** S9.1.1.

**Instructions**

1. Implement `EvaluateDecisionApiImpl` for `DecisionByRefEvaluationCommand`: `POST /decision-definitions/{decisionId}/evaluate` with the payload; `bindingType` `latest`, or `versionTag` when the restriction `processDefinitionVersionTag` is set (D29).
2. Map the answer to `DecisionEvaluationResult` and `DecisionEvaluationOutput`, with `asSingle`, `asList`, `asType` and `asMap` behaving as in the Camunda 8 adapter for single-result and collect hit policies.
3. Register the bean in the starter, replaceable.

**Tests**

- A table with one matching rule returns its output through `asSingle().asMap()`.
- A collect table returns every output through `asList()`.
- An unknown decision fails the future with a permanent error.
- The unit tests of the Camunda 8 adapter's result classes, ported, pass.
