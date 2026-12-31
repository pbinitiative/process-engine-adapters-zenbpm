# Epic 11: Documentation and release

**Goal.** User documentation in the shape the other adapters have, and a release on Maven Central.

**Done when.** The three pages exist and name a test for every behaviour they state, and a consumer can build an
application from the BOM on Maven Central.

*The first half is met, 2026-12-31.* The three pages exist: [quickstart](../quickstart-zenbpm.md), [reference](../reference-zenbpm.md) and [testing](../testing-zenbpm.md). `PagesConventionTest` holds them to the code and fails for a test they name that does not exist. That a sentence about behaviour names a test at all was checked by reading, by the Implementor and by three reviewers, who found more of them; four on the reference page still name none,
and S11.1.1 says which and why.

*The second half waits for the first release.* An application builds from the BOM and the artifacts as they would be published, with the versions of its own Spring Boot, and runs a process: `bin/run-quickstart.sh`, in CI for every pull request. Nothing is on Maven Central yet. That needs an engine release that contains the pinned commit, from the maintainers of ZenBPM, and then the steps of the owners of
this adapter in [Before the first release](../releasing.md#before-the-first-release).

**Contract references.** D2, D6, D35, D36. Questions 9, 11, 13.

**Model to follow.** `process-engine-adapters-camunda-8/docs/` and its `.github/workflows/`; the release steps of
the VanillaBP adapter (`bin/release.sh`, its decisions 65, 66 and 75).

## F11.1 Documentation

### S11.1.1 Reference page

- [x] **Depends on:** S7.2.2, S8.2.2.

**Instructions**

1. Write `docs/reference-zenbpm.md` with the headings of `reference-c8.md`: delivery modes, lifecycle, configuration, message correlation, task subscription restrictions, task information.
2. Add a section "Deviations" from [architecture 03, section 3](../architecture/03-deviations-and-gaps.md), one entry per row of `GAPS.md`, each naming the test that holds it.
3. Add a section "Engine calls": every endpoint the adapter calls.
4. Add a convention test: every property the code reads is on the page; every `GAPS.md` row has a deviation entry; every test a page names exists.

**Tests**

- The convention test passes, and fails when a property is removed from the page.

**Note from E03, 2026-12-29.** For the section on deployment: one process per file (gap 32), which has to be well-formed XML in UTF-8, also where the engine alone would take it; version tags, since an older version sent again becomes the
latest without one (decision 28); a resource made with `NamedResource.fromFile` of version 1.8 of the API cannot be deployed, because its stream is
closed already, so open the file yourself and pass `NamedResource(name, stream)`, or use `fromClasspath`; a command can be deployed once, for its
streams are read then. On starts: one at an element of a process that does not exist fails after two seconds, not at once (decision 23), and one
that fails may have left an instance, as a start by definition may that fails with `409` or `500` (gap 25).

**Note from E04, 2026-12-30.** For the deviations on service tasks, the first of them first: a completion payload reaches the process only through output mappings, and without them it is lost silently (decision 13). The variables
of a BPMN error behave the other way round: an error event without an output mapping hands on all of them (decision 14). A model without `retries` has one attempt (gap 14). Each application should have job types of its
own, since a job another one hands back loses pauses of its `retryBackoff` list (decision 10, gap 33). A task may be delivered twice, so a handler has to be safe to repeat (gap 15). The reason of a termination is `complete`
for everything the application asked for, a failure and a BPMN error included, and `delete` for the rest (decision 40).

**Note from E05, 2026-12-30.** For the section on messages: the payload of a message reaches the instance without an output mapping at the event, and with one only what
it names. That is the opposite of a completion. A correlation key has to be a string, and `=string(order)` makes one of a number (gap 34). A key that matches nothing is
ignored: the message starts a process that begins with it, or goes to an instance that waits without a key or with an empty one, and of the second nobody is told (gap 7). An instance with an incident takes no message (gap 36). An error does not
say that the message had no effect (gap 25), which is also why `correlation.retry-window` can do harm (decision 25). For a start by message: `processDefinitionKey`
selects nothing (decision 22). A `404` can come while a new version of the process is being deployed, so a rolling update that deploys at startup sees some (decision 38).
One process per message name, and a second one is stored although its deployment fails; deploy it again once the name is free (gap 35). For signals: `sendSignal` fails its future (decision 26), and a model
with a signal start or end event runs without a word about it (gap 1).

**Note from E07, 2026-12-30, for the reference page.** The properties are in architecture 01, section 7, and `spring-configuration-metadata.json` has the same with their defaults; `ZenBpmAdapterPropertiesTest` compares that file with the class, so the convention test can compare the page with the file. What an application notices and the page has to
name: which mapper the variables go through and how Jackson 2 and 3 differ (decision 31); the end takes up to the grace and seven seconds, and the graceful end of a web server comes on top (decision 30); `liveness` is down while the start waits for the engine, so a pod needs a startup probe (decision 48); a test with `enabled=false` has no API (decision 48); a paused test context delivers nothing any more, with the property that avoids it (decision 30); the name of a header given by an environment variable loses its case and its dashes;
the start fails without the engine, and the log warns of an engine that is not the tested one (decisions 6 and 48); the health contributor and why it does not belong into `liveness` (decision 48); an observer that completes tasks asks for the API later (decision 47). The README has a short form of this in "Using it with Spring Boot".

**Note from E09, 2026-12-30, for the reference page.** On deployment: a DMN file stands in front of the process that asks its decisions; each DMN file needs an id of its own for its `definitions`; a version tag does not keep an older DMN file from becoming the latest again (all decision 28); a file whose decisions require each other in a circle is
refused, and one deployed by other means ends the engine when it is evaluated (gap 41). On decisions: the table of results of decision 29, with the example that a single named output is a value for `asType` and an object for `asMap`; `null` when no rule matches, also for a primitive type; a date has to be returned as a text (gap 42); a dot in the id (gap 43);
numbers (gap 21); which hit policies fail (gap 40); how Jackson 2 and 3 differ, and that a data class needs `jackson-module-kotlin` (decision 31). An application with a `VariablesConverter` of its own has a third method to write (decision 44).
Two warnings: a business knowledge model is left out, and a decision that calls one returns `null` without an error (gap 44); and the text of a failed evaluation can hold every variable of the payload, so it should not be logged where that data must not go (gap 45).

**Note from E10, 2026-12-31, for the reference page.** What the example of the Camunda 8 adapter ran into when it moved, in this order: results that need output mappings (gap 4); a signal that has to become a message, which needs a correlation key (gap 1); a message that is dropped when nothing waits for it yet, so a client that sends
one too early has to wait (gap 6); a second instance that waits for the same message with the same key, which fails with an incident although its start was answered (gap 28); a task without `retries` has one attempt (gap 14); candidate users and groups, which the example gave up (gap 10). [The README of the example](../../examples/README.md) has the list. For the section on completion: the payload supplier is asked on the caller's thread and what it throws is thrown, while a
value that cannot be written as JSON and a refusal of the engine fail the future only, so a handler has to look at it (decision 51). For workers of `process-engine-worker`: `spring-tx`, a public class, an output mapping for each returned value; the table is under S10.1.3.

**Built on 2026-12-31.** `docs/reference-zenbpm.md`, with the headings of `reference-c8.md` and "Deployment and start", "Decisions", "Deviations" and "Engine calls". Architecture 01, section 7, and architecture 03, section 3, point to it and are no second copy.

*Where the notes went.* E03: "Deployment and start", and what may be left behind an error under "Deviations". E04: "Service Tasks", "Ending a task", and "Deviations" (gaps 4, 14, 15, 33, and the variables of an error). E05: "Message Correlation", "Deployment and start", and "Deviations" (1, 7, 25, 34, 35, 36).
E06: "Deviations" (11, the output mapping first). E07: "Process application lifecycle" and "Configuration Overview"; that a paused test context delivers nothing and that a test with `enabled=false` has no API concerns tests and goes to the testing page with S11.1.2. E09: "Deployment and start", "Decisions", "Configuration Overview" (Jackson, `VariablesConverter`)
and "Deviations" (18, 21, 40 to 45). E10: "Deviations", whose first section has its order; "Ending a task" for decision 51, which E04 and E06 did not know yet; and "Service Tasks" for the worker library.

*Where the rows of `GAPS.md` went.* Each open one has an entry under "Deviations". The closed ones, 8 and 27, have none. Two rows of the draft had never been measured and are now: 3 (no authentication) and 22 (elements the engine does not know).

*Found while measuring 22:* the draft says that the deployment fails. That holds for tasks, gateways, and catch and boundary events. A start or an end event for a condition or an escalation runs as a plain one, and a loop marker is ignored, both without an error.

*Four sentences of the page have no test:* the `404` of a start by message during a rolling update, gap 39, and what a worker without `spring-tx` or in a class that is not public does were seen in trials, and the page says so; the seven seconds behind the grace are a sum of time limits, of which one has a test.

*Decided by the Implementor.* An entry under "Deviations" names its tests and its gap in the parentheses at its end, and only there the check looks for them, because a mention in the middle of another entry is none. The check reads the names and defaults of the settings of process tests from the source, since the module of the conventions cannot depend on the testing
module. It covers the properties, tests and gaps the README names as well.

**Evidence.** `PagesConventionTest` (33 tests) for the page and for each violation, with 42 mutants, all killed in the end; eight survived first and got a test, and a condition that no test could need was taken out. New engine tests: `DeploymentApiIT` (three, for gap 22), `ZenBpmRestClientIT` ("the engine asks for no credentials, and looks at none") and `StartupCheckIT`
("the application is neither live nor ready while it waits").

### S11.1.2 Quickstart and testing pages

- [x] **Depends on:** S10.1.2.

**Instructions**

1. `docs/quickstart-zenbpm.md`: start the engine, add the starter, set the properties, deploy, start, handle a task.
2. `docs/testing-zenbpm.md`: the testing dependency, the qualifier, what is and is not supported, what `timePasses` moves and what it does not (G20), that a context cancels the instances it started, the skipped contract scenario.
3. Rewrite the repository README: purpose, compatibility table (adapter version, ZenBPM version, API version), usage, links.

**Tests**

- A new project that follows the quickstart word for word runs a process. Done by hand once per release.

**Note from E08, 2026-12-30.** `docs/testing-zenbpm.md` is there in a first form: dependencies, settings, what `timePasses` moves, what is cancelled at the end, and the contract with its one exclusion. Left for this story: a scenario in Java beside the Kotlin one of the README, how to test an application with the starter on the same engine, what an assertion means in full (now a link to decision 49), and the
convention test of S11.1.1, which could compare its table of settings with `ZenBpmProcessTestSettings`.

**Note from E10, 2026-12-31.** The quickstart can take its engine from `examples/java-zenbpm/docker-compose.yaml`: health check, ports by variables, user interface behind a profile. `greeting.bpmn` is the smallest model with an output mapping and an error, and "Running it" in the example's README has commands that CI runs. The image of
the engine is in no registry, so a new project outside this repository needs `bin/build-engine-image.sh` first. A client that has to know when the application is ready reads the log line of the lifecycle's phase `RUNNING`, because Spring's "Started" comes before the wait for the engine.

**Built on 2026-12-31.**

- *One project for the page and for CI.* `docs/quickstart-zenbpm.md` shows each file of `examples/quickstart` in full, and the testing page shows its two tests. `PagesConventionTest` compares them, without the licence header of the files, and `bin/run-quickstart.sh` builds and runs the project.
- *The engine* is started with one `docker run`, not with the compose file of the example: the project has nothing else to start. `EnginePinConventionTest` holds the image in that command to the pin.
- *What goes with the first release* stands in "Until the first release" of the quickstart, in the paragraph "Nothing is released yet" of the README, and in the last sentence under "Dependencies" of the testing page.
- *The testing page* has a scenario in Java and in Kotlin, the test of an application, and a table of what each assertion means. The notes of E07 on paused contexts and on `enabled=false` are there.
- *The README* has the compatibility table, whose versions of the API and of Spring Boot are checked against the root POM. What it said about start, end, health and tests is on the two pages and was taken out. Both lists of what the adapter will and will not offer are gone.

**The trial, 2026-12-31.** Files and commands were taken out of the page by a script and followed in an empty folder, with Maven 3.9.12 and JDK 21. Two things differed from the page: the clone was a copy of this checkout, because `main` does not have the BOM yet, and Maven got an empty local repository, so everything but the adapter came from
Maven Central. `./mvnw install` took a minute; the image of the engine existed already. `mvn package` and the application worked, the log had both lines, and the answer to `curl` had `"state":"completed"` and `"greeting":"Hello Kermit"`. Ctrl+C ended the application. Without the engine it failed after a minute with the text the page names.
The two Java tests and the Kotlin scenario of the testing page, which no check compiles, passed in that project as well, the Kotlin one with the array of settings the page shows.
Followed once more at the end of the epic, after the POMs had changed for the release: the files and commands of the quickstart worked as before, up to the answer to `curl`.

**Evidence.** `PagesConventionTest` (46 tests) and `EnginePinConventionTest` (9), with 19 mutants of the new parts, all killed; two survived first and got a test.

## F11.2 Release

### S11.2.1 BOM

- [x] **Depends on:** S7.1.2.

**Instructions**

1. The `bom` module lists the published artifacts and the versions of `process-engine-api` they were built with.

**Tests**

- A sample consumer project builds with the BOM import and the starter without naming another version.

**Found in E01 (2026-12-29).** The `bom` module inherits the root POM, as the Camunda 8 adapter's does. Whoever imports it
therefore gets the `<dependencyManagement>` of the root POM too: JUnit, Kotlin, Testcontainers and the rest. That is more than
"the published artifacts", and it can override versions of the application. Give the BOM no such parent, or flatten it.

**Built on 2026-12-31.** Done before S11.1.1, because the quickstart imports the BOM.

- *Flattened, all published POMs.* The version is `${revision}` now. The BOM uses the mode `bom` of the plugin, which keeps its entries together with all properties of the root POM; those have no effect on an application that imports it. `interpolate` would be cleaner
  and leaves the expressions as they are, since the plugin looks for their values in the BOM alone, and `resolve` brings back the 225 entries of the root POM. Decided by the Implementor.
- *The BOM names the versions of the API* and of its impl, its lifecycle and `process-engine-api-testing-core` and `-jgiven`, each by itself. Decision 3 has a line about it, and 37 one about the flattened POMs.
- *The consumer* is `examples/quickstart`, the project of S11.1.2: Spring Boot's parent 4.1.0, our BOM, the starter without a version, one process test and one test of the application. It is no module. `bin/run-quickstart.sh` stages the artifacts into a folder, copies the project out of the repository, builds it from there and runs the
  application against an engine until its process has ended. It is a step of the job `build`.

**Measured on 2026-12-31**, with `dependency:tree` and both tests: the application gets the versions of Spring Boot 4.1.0, namely JUnit 6.0.3, Kotlin 2.3.21, Awaitility 4.3.0 and SLF4J 2.0.18, where this build has 6.1.3, 2.4.21, 4.4.0 and 2.0.20. Jackson 2.21.4, gRPC 1.80.0, protobuf 4.34.2 and Testcontainers 2.0.5 are the same in both. The starter and
the process test work with them, so nothing has to be done about it. The tree was the same with `spring-boot-dependencies` imported in front of our BOM, and behind it, in the place of the parent.

**Found:** `-DskipTests` does not leave out the engine tests with Failsafe 3.6.1, `-DskipITs` does. And a `deploy` into a folder still notes the upload in the local Maven repository, so `bin/stage-artifacts.sh` gives Maven another one to write to.

**Evidence.** `PublishedArtifactsTest` (25 tests) for `bin/check-published.py`, with 20 mutants, all killed. On the real artifacts the check failed with the BOM in the mode `resolve`, without the flatten plugin, and with the root POM published.

### S11.2.2 Release pipeline

- [~] **Depends on:** S11.2.1. Questions 9, 11 and 17 are answered: Apache-2.0, coordinates of D2, the copies of the engine's files under Apache-2.0 as well.

**Instructions**

1. A release workflow on a tag: build, sign, publish to Maven Central under the namespace of D2.
2. A release requires the engine pin to be a release tag of the engine (D6). The first adapter release therefore waits for an engine release that contains the branch `feature/process-engine-api-enablement`.
3. Snapshots to GitHub Packages from the main branch.
4. Version scheme: decide with the owners; the bpm-crafters adapters use `YYYY.MM.N`.

**Tests**

- A release candidate is staged and its POMs pass the Central validation.

**Built on 2026-12-31, and nothing is released.** The workflow `Release`, `bin/release.sh` and `docs/releasing.md`, ported from the VanillaBP adapter; the job `snapshots` of the workflow `Checks`; decision 52 for the name of a version and the way of a release.

*Left, for people,* in this order; [Before the first release](../releasing.md#before-the-first-release) has the details of each:

1. an engine release that contains the pin, and the move of the pin to it;
2. the environment `release` with a reviewer, the secrets, and a ruleset for the tags `20*`;
3. the pull request that names the release and takes out what speaks of the time before it, among it "Until the first release" of the quickstart;
4. the first tag and its approval. Only then Maven Central itself has validated a bundle; that part of the story's test needs a token this repository does not have;
5. the limit of Dependabot, and the nightly run of S1.1.3, which waits for the engine as well.

*Decided by the Implementor.*

- **A dry run is the same job as the release,** under another name and with another step for the checks, so that it proves the steps a release has. It runs for pull requests that touch the release files, and when somebody starts it.
- **What has to refuse stands on a list in the workflow.** An unexpected refusal, a missing one, and a check without an answer all make the dry run fail. `bin/release.sh` ends with 3 for a refusal and with 1 for no answer, so that the two are not taken for each other. `ReleaseWorkflowTest` asks to take `engine` off the list as soon as an engine release is pinned.
- **The version comes from the tag,** and the quickstart has to name it already. The VanillaBP adapter has a property of its own for that.
- **Dokka writes the javadoc jars.** It works with Kotlin 2.4.21 and takes up to seven seconds for each module, so only the scripts that stage or publish ask for it (`-Djavadoc`).
- **An older commit publishes no snapshot** once `main` has moved on. Its run may be slower than that of the newer one and would replace the newer snapshot.
- **The steps for the engine's image** are an action of this repository now, shared by both workflows.

*Checked without Maven Central,* from its page of requirements: `bin/check-published.py` has the elements of a POM, the sources and javadoc jars, one version, no snapshot in a release, and the packaging of the BOM; `bin/release.sh rehearse` has the signatures and the checksums.

**Rehearsed on 2026-12-31** on this branch, with the commands of the workflow: `refusals` with the real answers of GitHub and of the engine's repository, where all five checks refused, the engine because its tag `v1.11.0` points to another commit than the pin; `stage 2026.12.1` with every test, 14 minutes, 21 files; `rehearse`, all 21 signed and unchanged; `publish-snapshots.sh` into a folder. The project of the quickstart
was built and tested from the staged release as well. The upload of a snapshot was not tried: it needs the token of a run on `main`.

*Changed in the clean-up of the epic:* only the job `build` saves the Maven cache now. A release and the snapshots keep next to nothing in the local repository, and saved from there a nearly empty cache would take the name of the one `build` fills. `ReleaseWorkflowTest` has a test for it, with 5 mutants, all killed.

**Evidence.** `ReleaseScriptTest` (88 tests), `ReleaseWorkflowTest` (11), `PublishSnapshotsTest` (5) and `PublishedArtifactsTest` (26), with 66 mutants, all killed. The check for the licence in the javadoc jar failed without the licence. On the first real artifacts `bin/check-published.py` found a javadoc jar for the BOM and its `distributionManagement`; both are gone.

### S11.2.3 Listing

- [x] **Depends on:** S11.1.2. The answer to question 13 leaves the listing itself for later.

**Instructions**

1. Publish the three pages from this repository. Keep them in the shape `process-engine-api-docs` imports: its `mkdocs.yml` imports each adapter's `docs/` folder from its repository. The bpm-crafters maintainers can then include the adapter later without a change here.
2. When the bpm-crafters maintainers agree to list an adapter from outside their organisation, open the pull request there and record it in question 13.
3. Add ZenBPM to `awesome-bpm-tools` if the maintainers of that list agree.

**Tests**

- This repository's pages show the three pages.

**Built on 2026-12-31.** The README and [docs/README.md](../README.md) link the three pages, and GitHub shows them. No pull request was opened anywhere, and question 13 keeps its answer: the listing is for later. The box is ticked for what this repository does. Instructions 2 and 3 are left for the maintainer, with these texts.

*For `mkdocs.yml` of `process-engine-api-docs`.* The entries of the other adapters import `docs/**/*.md`. Here that would bring in the plan and the architecture as well, so this one names the pages. Under `nav_repos`:

```yaml
        - name: process-engine-adapters-zenbpm
          import_url: https://github.com/pbinitiative/process-engine-adapters-zenbpm?edit_uri=/blob/main/&branch=main
          imports: [ docs/quickstart-zenbpm.md, docs/reference-zenbpm.md, docs/testing-zenbpm.md ]
```

Under `nav`, one line in "Quick Start" and two in "Adapters":

```yaml
    - ZenBPM: process-engine-adapters-zenbpm/docs/quickstart-zenbpm.md

    - ZenBPM: process-engine-adapters-zenbpm/docs/reference-zenbpm.md
    - ZenBPM Testing: process-engine-adapters-zenbpm/docs/testing-zenbpm.md
```

*For the README of `awesome-bpm-tools`,* under "Process Engine Clients & Frameworks", behind the other adapters:

```markdown
- [process-engine-adapters-zenbpm](https://github.com/pbinitiative/process-engine-adapters-zenbpm) - Process Engine API adapter for ZenBPM.
```

Both are better sent once there is a release: until then the quickstart begins with building the adapter and the engine.

**Tried on 2026-12-31.** The three pages in the folder the import gives them, with the `markdown_extensions` of the site and the entries of `nav` above, and with the check of anchors switched on: `mkdocs build --strict` in the image `squidfunk/mkdocs-material:9` (MkDocs 1.6.1) ended without a warning, and it failed for an anchor broken on purpose. All tables, lists and code
blocks of the pages are in the HTML as such. The plugin `multirepo`, which fetches the pages from GitHub, was not part of the trial, because `main` does not have them yet.

**Note from E06, 2026-12-30, for the reference page.** The page on user tasks has to name the four limits of gap 11, and the second one first: after `UpdatePayloadTaskCmd` an output mapping of the task still reads the old value, so an application sends what it changed with the completion. That is easy to miss, because the
task shows the new value. The text is in architecture 03, section 3.

**Answers to the reviews of E11, 2026-12-31.** Three complete reports (Claude Fable 5.2, Claude Opus 5.6, GPT-6.2 Sol), no Blocker, 18 distinct findings, 16 of them valid as a whole or in part. Each was checked in the source or by a test. Most are sentences of the reference page that said more than is so.

- *A table whose rules all count is a list also where no rule matches.* The page said `null`. `EvaluateDecisionApiIT` ("such a table is a list also where no rule matches, and no map").
- *A start or a message that could not be sent is repeated* for `engine.command-retry-time`, and fails with `ZenBpmException.Unavailable` then. The page said that neither is ever repeated. `ZenBpmErrorsTest` ("a connection that is refused has sent nothing, so any call may be repeated").
- *An instance in which only a job has an incident takes messages.* The page, gap 36 and decision 25 said that no instance with an incident does. `CorrelationApiIT` ("an instance whose job failed for good takes a message in another branch all the same").
- *The two calls that only a process test makes* were missing in the table of calls. The check reads them as well now.
- *Sentences whose test did not hold them* got one: `WaitForTheEngineTest` in the example (a web server answers during the wait), `KeepAliveIT` (`CUSTOM` for both, and `spring.main.keep-alive`), `ServiceTaskCompletionIT` and `UserTaskCompletionIT` (a value that cannot be written as JSON), `PullUserTaskDeliveryTest` (one handler after another), `ZenBpmHealthIndicatorTest` (the name of the health contributor).
- *Small inaccuracies of the page:* the pause of a failure that names none; `complete` for a task somebody else completed; a lock time of a subscription above `max-lock-time`; the start that is answered with a failed instance, which is the one by definition; the literal expression that is no FEEL (gap 40 as well); the warning at 1000 open tasks; values of headers with fewer than four characters; durations without a unit, which are milliseconds (`ZenBpmAdapterPropertiesTest`).
- *The testing page* says what happens when `zenbpm.timeout` is over while the module waits for an operation: a warning, and the future succeeds (`EngineAtRestTest`). *The quickstart* names tests under "What newcomers run into".
- *The snapshot job that waits could be dropped,* because GitHub keeps one waiting run for each group and takes the last that came, which need not be the newest commit. `queue: max` keeps all, and `ReleaseWorkflowTest` asks for it. actionlint 1.7.12 does not know the key yet, so the job `lint` ignores that one message.
- *`bin/check-published.py`* let any artifact of `dev.bpm-crafters` into the BOM, and any version of `process-engine-api-testing-jgiven`. It asks for exactly those the artifacts name, and for jgiven in the version of `process-engine-api-testing-core`.
- *`PagesConventionTest`* compares the defaults of `zenbpm.test-mode` and `zenbpm.user-task-job-types`, and the first column of the table in the README with the version of the quickstart. *`ReleaseWorkflowTest`* follows the action that makes the engine's image, whose script starts a dry run now.
- *Documents:* the README and `AGENTS.md` name the programs the tests of the scripts need. "Every test" of a release is every test of the published modules; the examples are not among them.

*Not changed.* The dry run is a check of its own beside `build`, "release dry run". That a change of the root POM alone does not start it stays: `bin/run-quickstart.sh` stages the artifacts and checks their POMs in `build`, for every pull request, and the releasing page says so now. `documents` may still refuse or not in a dry run, because its result changes with the pull request that names a release; `ReleaseScriptTest` tests what it refuses in every build. The quickstart does not
offer the snapshots: GitHub asks for a token to read them, and whoever follows the page needs the clone for the engine's image anyway.

**Build** with the fixes: `./mvnw clean verify` green, 1267 unit tests and 445 engine tests, of which one is skipped, the scenario about signals. `bin/run-example.sh` and `bin/run-quickstart.sh` end with 0, actionlint and shellcheck report nothing. 14 mutants of the guards that are new here, all killed.
