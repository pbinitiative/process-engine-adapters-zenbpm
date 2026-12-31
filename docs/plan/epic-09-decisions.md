# Epic 09: Decisions

**Goal.** DMN resources in `DeploymentApi`, and `EvaluateDecisionApi`.

**Done when.** A DMN table is deployed and evaluated through the API.

*Met on 2026-12-30:* `DecisionsIT` ("an application deploys a table and evaluates it") does both with the beans of an application, and `EvaluateDecisionApiIT` with the implementations.

**Contract references.** D28, D29. G27 (closed at the pin), question 18.

**Model to follow.** `process-engine-adapters-camunda-8/engine-adapter/c8-core/.../decision/`.

## F9.1 Decisions

### S9.1.1 Deploy DMN

- [x] **Depends on:** S3.1.1.

**Instructions**

1. Send `.dmn` resources of a bundle to `POST /dmn-resource-definitions`, in the order of the bundle.
2. Add their keys to `deploymentKey`.

**Tests**

- A deployed decision is listed by the engine.
- A bundle of one BPMN and one DMN resource deploys both, and a business rule task of the process finds the decision.

**Note from E03, 2026-12-29.** `DeploymentApiImpl` refuses `.dmn` in `requireBpmn` and reads every file into a `BpmnFile`; both have to learn the second
type, and so do decision 28 and the test that refuses `b.dmn`. The check for several processes and for well-formed XML (decision 46) is for BPMN files only; whether a DMN file needs one like it is open: try what the engine makes of one that is not well-formed. Evaluating runs through
`EngineCommands.execute` (decision 41).

**Decided by the Implementor, 2026-12-30.**

- *What of a DMN file is checked before the first call.* The story says nothing, and the engine answers `201` to nearly every XML file. Options: leave it to the engine; check everything that can go wrong; check what makes a file useless or dangerous. Built the last (decision 50): a file is refused that is not well-formed or not UTF-8, has no decision
  with an id, has two decisions of one id, or has decisions that require themselves. The last one was found while building: **evaluating such a decision ends the engine's process** (gap 41).
- *D28 was wrong about version tags.* An older DMN file that is sent again is the latest one once more, also with a tag. Decision 28 and gap 18 say so now.
- *Two DMN files with one id for their `definitions`* get a new version each at every deployment, so "repeating the bundle is safe" does not hold as it does for processes. Not refused, because both can be evaluated; decision 28 and gap 18 say it.
- *The order of a bundle stays as given.* The KDoc and decision 28 say that a DMN file belongs in front of the process that asks it.
- *A key that the engine does not have* (gap 39) is passed on. A second deployment to learn the real one could put an older file on top.

**Evidence, 2026-12-30.** `DeploymentApiIT` (25 tests, 10 of them new: "a deployed DMN file is in the engine under the returned key"; "a bundle has decisions and the process that asks one, and an instance goes through its business rule task", among others), `DeploymentApiImplTest` (42), `DmnDecisionsTest` (12), `BpmnProcessesTest` (15, unchanged).
Mutants, each seen to fail: no check for a decision with an id; none for two of one id; none for a circle; no check of DMN files at all; DMN sent to the processes; the ending compared with its case; an empty id taken for one; a decision that only needs a circle named as part of it.
Gap 39 was measured by hand and is not held by a test; the row has the numbers.

**Note from E07, 2026-12-30, for S9.1.2.** The bean goes into `ZenBpmAdapterAutoConfiguration`, beside the other APIs: name `zenbpm-evaluate-decision-api`, as in the Camunda 8 starter with `zenbpm-` for `c8-` (decision 47), `@ConditionalOnMissingBean`, made from `EngineCommands` alone. `ZenBpmAutoConfigurationTest` has the
list of the names and the list of what an application can replace. The results go through the `VariablesConverter`, which can be the one for Jackson 3 (decision 31), so conversions like `asType` need a test with both.

**Note from E08, 2026-12-30, for S9.1.2.** The testing module needs nothing: `ProcessTestRuntimeApis` has no method for the evaluation of decisions, so a process test cannot reach the API through its context, and no contract suite covers it.

### S9.1.2 Evaluate

- [x] **Depends on:** S9.1.1; the bean also needs S7.1.2.

**Instructions**

1. Implement `EvaluateDecisionApiImpl` for `DecisionByRefEvaluationCommand`: `POST /decision-definitions/{decisionId}/evaluate` with the payload; `bindingType` `latest`, or `versionTag` when the restriction `processDefinitionVersionTag` is set (D29).
2. Map the answer to `DecisionEvaluationResult` and `DecisionEvaluationOutput`, as D29 describes: `asType` converts a bare value and unwraps an object with one entry, `asMap` returns the object, `asList` returns one output per entry of a list, and `null` is no result. Do not port the result classes of the Camunda 8 adapter; its answers have another shape.
3. Register the bean in the starter, replaceable.

**Tests**

- A table with one matching rule returns its output through `asSingle().asMap()`.
- A table with a single named output returns its value through `asSingle().asType(...)`.
- A table whose single output has no name, and a literal expression with a string, return their value through `asSingle().asType(...)`.
- A `COLLECT` table with one named output returns its values through `asList()`, each with `asType(...)` and with `asMap()`; one with an unnamed output returns them with `asType(...)`; one where no rule matches returns an empty list. These hold the fix of G27.
- A `FIRST` table where no rule matches returns `null` through `asSingle().asType(...)`.
- An unknown decision fails the future with a permanent error.
- Unit: the mapping of an object with one entry, with several, of a bare string, number and boolean, of `null`, and of a list of each; `asMap` on a bare value and `asList` on an object fail.

**Decided by the Implementor, 2026-12-30.**

- *When `asType` takes an object apart.* The story and the draft of D29 say: when it has one entry. Then a literal expression that returns `{"only":5}` could not be read as a class with that property. Options: as drafted; by the type that is asked for, a guess that fails for classes; by what the answer says of the decision. Built the last: only the named output of a
  table is taken out (decision 29).
- *How a value gets into its type.* `VariablesConverter` got a third method, `fromJson(json, type)`. Through a map, or with a mapper of the client's own, digits or the settings of the application's mapper would be lost. An application's own converter has to write it (decision 44).
- *`null` never reaches a mapper*, since Jackson 2 makes 0 of it for `Double::class.java`.
- *A version tag without a text is refused.* The engine takes it for "the latest version that has no tag".
- *A dot in the id* is passed on, and the failure explains it (gap 43).
- *The version in the answer is not in `meta`*: it is that of the DMN file.
- *The DMN fixture `result-shapes.dmn`* has the other shapes now, so that one file shows all of them.
- *Test dependencies.* The starter's tests have `jackson-module-kotlin` for both Jacksons, to read a data class as an application would.

**Evidence, 2026-12-30.** Against the engine: `EvaluateDecisionApiIT` (34 tests) and, with the beans of an application and Jackson 3, `DecisionsIT` (1). Without it: `DecisionEvaluationResultImplTest` (25), `EvaluateDecisionApiImplTest` (13), `DecisionOutputTest` (12), and new tests in `EngineJsonTest`, `JacksonVariablesConverterTest` and
`VariablesConvertersTest`, the last for both Jacksons.
Mutants, 20, each seen to fail: an object taken apart whatever the type, never, for an output without a name, not when no rule matched; an object with several values taken apart; `null` given to the mapper, refused by `asList` or by `asMap`; an empty key kept in `meta`; the tag ignored; a tag without a text accepted; the dot not explained, explained
with a tag, two dots taken for one; the payload asked at each attempt; restrictions unchecked; the last decision read for the first; the root name expected by each Jackson; the bean not replaceable.
Gaps: 27 is entered as closed, with the tests that hold it; 42 (dates) and 43 (a dot) are new; 2, 21 and 40 are extended.

**Answers to the reviews of E09, 2026-12-31.** Three complete reports (Claude Fable 5.2, Claude Opus 5.6, GPT-6.2 Sol), no Blocker, ten distinct findings, nine of them valid. Each was checked in the engine's source, by a probe or by a test that failed first.

- *A file that declares another encoding than UTF-8 passed the check*, and the engine refused it after the files in front of it were deployed. It is refused before the first call now, for BPMN files too, and so is one that declares XML 1.1, which the engine refuses as well: `BpmnProcessesTest`, `DeploymentApiIT` ("the engine refuses a file for what it declares, and the adapter refuses the bundle").
- *`asType` let the exception of an application's own deserializer through*, with the value in its text. Both converters turn it into theirs: `VariablesConvertersTest` ("so is one that a deserializer of the application refuses").
- *A `null` in the lists of an evaluation* was read as "no rule matched", or ended in a `NullPointerException`. An empty place in any list makes an answer unreadable: `EngineJsonTest` ("so is one with an empty place in a list"). The engine sends none.
- *A failed evaluation quotes the whole payload* in its text. The text stays, because it is the only reason anybody gets, and it comes in too many forms to cut the values out reliably. Decision 29, gap 45, the KDoc and the note for the reference page say so, and E12.25 asks the engine for names without values: `EvaluateDecisionApiIT` ("the engine quotes the variables when an expression cannot be evaluated, also those it does not need").
- *A decision that calls a business knowledge model returns `null` without an error.* Entered as gap 44 with a test and E12.24. It is not refused, since such a model may be a note.
- *Claims about the engine without a test on it:* all four aggregations when no rule matches, the empty version tag, the first of two decisions with one id and the version of the file have one now. That a circle would reach the next node of a cluster was not tried, and decision 50 says so.
- *Gap 39* gives the span of all runs, since a run of a reviewer had an unknown key with two deployments at once as well. *Gap 43* says what is wrong with the field that the engine has for the file.
- *Not valid:* that decision 28 was corrected in place and needs a successor. On `main` it said that DMN files are refused, so what it said of version tags was said of processes, for which it still holds. The sentence that gave the other impression is replaced.

**Found by the build with these fixes, in the testing module of E08.** `ZenBpmRuntimeApisIT` was red: a test waited for an instance at rest until the time was over ("an instance rests beside a sub-process that has ended, so nobody waits for it in vain"). It was a defect of `EngineAtRest` again and no weakness of the test.
A token's child was taken for the first one created since the token's entry in the history. The engine makes the keys of all items of a parallel multi-instance element before it begins with the first, and its times have milliseconds. When the second item was entered in the millisecond in which the first one's child was created, the first
child counted for both, and once it had ended the instance never came to rest. Measured on the engine: 1 of 1500 instances with two items has two such times, and in all of them the order of the entries is that of the children. Each child now belongs to one entry, in that order, and a called process to none. An application's test would have
lost `zenbpm.timeout` and got the warning 503. `EngineAtRestTest`: four new tests, two of them red before the change; six mutants, all killed. Decision 49.

**Build** with the fixes, on four cores: `./mvnw clean verify` green, 1069 unit tests and 408 engine tests, of which one is skipped, the scenario about signals.
