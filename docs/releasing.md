# Releasing

`.github/workflows/release.yml` is the only way a version of the adapter is released, and it goes to Maven Central ([decision 52](../DECISIONS.md)). Nothing Maven Central has published can be changed, replaced or taken back.

**Nothing is released yet.** [Before the first release](#before-the-first-release) lists what has to be there first, and who can do it.

## The version

A version is `YYYY.MM.N`, for example `2027.01.1`: the year, the month with two digits, and the number of the release in that month, which begins with 1. The tag is the version and nothing else, without a `v`.

`revision` in the root `pom.xml` is the version of `main`, for example `2027.01.2-SNAPSHOT`. It is the lowest version the next release can have. Whoever released sets it to the number that follows. It does not have to follow the calendar: from `2027.01.2-SNAPSHOT` the next release can be `2027.03.1`.

## The steps of a release

1. **A pull request names the release.** It sets `zenbpm-adapter.version` in `examples/quickstart/pom.xml` and on [the quickstart](quickstart-zenbpm.md), and the first column of the table in the README. The tag has to point to a commit that says so.
2. **The dry run on `main`.** Start the workflow `Release` on `main` in the Actions tab. It builds and tests that version. Of the checks, only `notes` may refuse, because the tag does not exist.
3. **The tag.** It is an annotated one on that commit of `main`, and its message becomes the notes of the release, in Markdown. Without `--cleanup=verbatim` Git drops the headings, which begin with a `#`.

   ```bash
   git fetch origin
   git tag --annotate 2027.01.1 --cleanup=verbatim --file notes.md <commit on main>
   git push origin 2027.01.1
   ```

4. **The approval.** When the job `stage the release` is green, a reviewer approves the job `publish` on the page of the run, within seven days. This is the last moment to stop: reject the job, and delete the tag.
5. **The next snapshot.** A pull request sets `revision` to the next number.

## What the workflow does

A pushed tag that begins with `20` starts the job `stage the release`. It refuses

| Check | Refuses |
|---|---|
| `version` | a tag of another form |
| `documents` | a version the quickstart does not name, or one that is older than `revision` |
| `source` | a commit that is not on `main` |
| `approval` | an environment `release` that does not exist, has no reviewer, lets an administrator pass, or is open to more than the tags `20*` |
| `engine` | an engine pin that is no release of the engine: its commit has to be that of the tag, and its image the one of that tag, by digest |
| `notes` | a tag without a message |

Then it builds the version with every test of the published modules and puts what would be published into a folder. `bin/check-published.py` holds that to `bin/published-artifacts.sh`, to what Maven Central asks of a POM, and to releases of all dependencies. At last it signs everything with a key it throws away and compares the result with what was staged.

The job `publish` signs exactly these files, uploads them as one bundle, waits until Maven Central has published it, and creates the release on GitHub. It runs no Maven, so no plugin and no dependency runs where the signing key is.

**The dry run** has the same steps and publishes nothing. It runs for a pull request that changes the workflow, a script it runs, or the BOM, and when somebody starts it. A pull request that changes only the root POM does not start it, but `build` stages the artifacts of every pull request for the project of the quickstart, and so checks their POMs. Its checks write each refusal into the summary and stop nothing. It fails when a check refuses that is not on the list in the workflow, and also when one on the list does *not* refuse: that check has stopped working, or its reason is gone and it has to be taken off the list. Only `documents` may do either, since it refuses until a pull request names the release. The dry run rehearses the snapshots as well.

`bin/release.sh` has the steps, one command for each, and a person can run them the same way, for example `bin/release.sh engine`. `ReleaseScriptTest` runs each command against programs that stand in for GitHub, the registry and Maven Central. `ReleaseWorkflowTest` holds the workflow to this page.

## Snapshots

Each commit of `main` is published to the GitHub Packages of this repository, by the job `snapshots` of the workflow `Checks`, once `build` is green. The jobs of several commits run one after another. When `main` has moved on meanwhile it publishes nothing and leaves that to the newer commit. `bin/publish-snapshots.sh <folder>` shows what it would publish.

GitHub asks for a token to read them, also of a public repository. So they are for whoever works on the adapter, and [the quickstart](quickstart-zenbpm.md) does not use them.

## Where a release fails

When `stage the release` fails, nothing was published. After a test that failed by chance, or where GitHub gave no answer, run the failed job again. After any other refusal delete the tag, correct the reason on `main`, and tag again.

When `publish` fails, its log and its summary say why. Maven Central publishes a bundle as a whole or not at all.

- **A secret was refused.** Correct it, and run the failed job again.
- **Maven Central refused the bundle.** The reason is in the log. The correction needs a new commit, so delete the tag, and tag again.
- **No answer, or not done in time.** Look at [the deployments](https://central.sonatype.com/publishing/deployments) first. Run the failed job again once the deployment is published or failed. A version that is there already is not uploaded a second time.
- **After seven days** the staged files are gone. Run all jobs of the run again.

## Before the first release

In this order. Only people can do these steps.

- [ ] **An engine release that contains the pinned commit,** with an image in the registry of the engine. For the maintainers of ZenBPM.
- [ ] **Move the pin** to it, as "Moving the pin" in the [README](../README.md#supported-engine) says. `ReleaseWorkflowTest` then asks to take `engine` off the list `BEFORE_THE_FIRST_RELEASE` in the workflow. The nightly run against the newest engine can be built from then on (story S1.1.3).
- [ ] **The environment `release`** in the settings of this repository: at least one required reviewer, open to the tags `20*` only, and "Allow administrators to bypass configured protection rules" switched off, which is on by default. Take `approval` off the list. `bin/release.sh approval` says whether it is right.
- [ ] **The secrets,** best in that environment: `MAVEN_GPG_PRIVATE_KEY`, what `gpg --armor --export-secret-keys` prints, with `MAVEN_GPG_PASSPHRASE`; its public key has to be on a key server Maven Central asks. `MAVEN_CENTRAL_USERNAME` and `MAVEN_CENTRAL_TOKEN`, a user token of the portal that may publish `org.pbinitiative.zenbpm`. The VanillaBP adapter uses the same names.
- [ ] **A ruleset for the tags `20*`,** so that only administrators create, move or delete one.
- [ ] **The pull request that names the release** (step 1). This time it also takes out what speaks of the time before: the section "Until the first release" of the quickstart; the last sentence under "Dependencies" of the testing page; "Nothing is released yet" in the README and on this page; and "Nothing is published yet" in [the example](../examples/README.md#running-it).
- [ ] **The dry run on `main`, the tag and the approval** (steps 2 to 4). What Maven Central makes of the bundle is seen for the first time here. Its [requirements](https://central.sonatype.org/publish/requirements/) were checked without it.
- [ ] **Raise the limit of Dependabot** in `.github/dependabot.yml`.
