#!/usr/bin/env bash
#
# Copyright (c) 2026 Process Builders Initiative
# Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
# SPDX-License-Identifier: Apache-2.0
#
# The steps of .github/workflows/release.yml, one per command, so that a dry run, a person and the tests run exactly what a release runs. For the
# version and the way of a release see decision 52 in the repository's DECISIONS.md, and for the engine it names see decision 6 in the repository's DECISIONS.md.
#
#   bin/release.sh version [<tag>]          prints the version a tag releases; without a tag the next one
#   bin/release.sh documents <version>      refuses a version the quickstart does not name, and one older than the snapshots
#   bin/release.sh source                   refuses a commit that is not on main
#   bin/release.sh approval                 refuses an environment 'release' that lets a release through without a reviewer
#   bin/release.sh engine                   refuses an engine pin that is no engine release
#   bin/release.sh notes <tag> <file>       writes the message of the annotated tag on GitHub into the file
#   bin/release.sh refusals <version> [<check>...]   runs these five checks for a dry run: the named ones have to refuse, and no other
#                                           but 'documents', which refuses until the documents name the next release
#   bin/release.sh stage <version> <dir>    builds, tests and stages that version into <dir>/repository
#   bin/release.sh bundle <dir>             signs the staged files and packs them with their checksums into <dir>/bundle.zip
#   bin/release.sh rehearse <dir>           bundles with a throw-away key, compares the bundle with what was staged, uploads nothing
#   bin/release.sh upload <dir>             uploads <dir>/bundle.zip to Maven Central and waits until it is published
#
# A command that refuses says why on standard error, and on GitHub Actions in the summary of the job as well, and ends with status 3. Where it
# got no answer it can rely on it ends with 1. 'source', 'approval' and 'notes' need the GitHub CLI and a token in GH_TOKEN. 'bundle' needs the
# signing key in MAVEN_GPG_PRIVATE_KEY and its passphrase in MAVEN_GPG_PASSPHRASE, and 'upload' a user token of the portal of Maven Central in
# MAVEN_CENTRAL_USERNAME and MAVEN_CENTRAL_TOKEN.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
repository="${GITHUB_REPOSITORY:-pbinitiative/process-engine-adapters-zenbpm}"
engine_repository="https://github.com/pbinitiative/zenbpm.git"
engine_image="ghcr.io/pbinitiative/zenbpm"
group="org.pbinitiative.zenbpm"
group_path="org/pbinitiative/zenbpm"
bom="process-engine-adapter-zenbpm-bom"
central="https://central.sonatype.com/api/v1/publisher"
deployments="https://central.sonatype.com/publishing/deployments"
# Two digits for the month and no zero in front of the number, so that a version has one name.
version_form='^20[0-9]{2}\.(0[1-9]|1[0-2])\.[1-9][0-9]*$'
how="See docs/releasing.md."

say() {
  echo "$1" >&2
  if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
    printf '%s\n\n' "$1" >>"$GITHUB_STEP_SUMMARY"
  fi
}

refuse() {
  say "$1"
  exit 3
}

# For what says nothing about the release: the same command may succeed the next time.
give_up() {
  say "$1"
  exit 1
}

usage() {
  sed -n '/^#   bin\/release.sh version/,/^#   bin\/release.sh upload/p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//' >&2
  exit 2
}

# The value of a property in a POM, or nothing where it has none.
property() {
  local name="${1//./\\.}"
  sed -nE "s|^ *<${name}>([^<]*)</${name}> *$|\\1|p" "$root/${2:-pom.xml}" | head -n 1
}

# Every file below the group of a Maven repository, as <artifactId>/<file name>, without what Maven adds to an upload itself.
published_files() {
  local files="$1/$group_path"
  [ -d "$files" ] || return 0
  find "$files" -type f \
    ! -name 'maven-metadata*' ! -name '*.md5' ! -name '*.sha1' ! -name '*.sha256' ! -name '*.sha512' \
    -printf '%P\n' |
    sed -E 's#^([^/]+)/[^/]+/#\1/#' |
    LC_ALL=C sort
}

# The version an application is told to take.
named_version() { property zenbpm-adapter.version examples/quickstart/pom.xml; }

# The version the snapshots lead to, which is the lowest the next release can have.
next_version() {
  local revision
  revision="$(property revision)"
  echo "${revision%-SNAPSHOT}"
}

older() { [ "$1" != "$2" ] && [ "$(printf '%s\n' "$1" "$2" | sort --version-sort | head -n 1)" = "$1" ]; }

version() {
  local tag="${1:-}"
  if [ -z "$tag" ]; then
    tag="$(named_version)"
    if ! [[ "$tag" =~ $version_form ]] || older "$tag" "$(next_version)"; then
      tag="$(next_version)"
    fi
  fi
  if ! [[ "$tag" =~ $version_form ]]; then
    refuse "A release and its tag are named YYYY.MM.N, for example 2027.01.1, with two digits for the month and no zero in front of the last number. This one is '$tag'. Delete the tag and push one of that form."
  fi
  echo "$tag"
}

documents() {
  local version="$1" named next
  named="$(named_version)"
  if [ "$version" != "$named" ]; then
    refuse "The quickstart tells an application to take the version '$named', and this release would be '$version'. Name $version there first, merge that, and tag the commit that says so. $how"
  fi
  next="$(next_version)"
  if older "$version" "$next"; then
    refuse "The snapshots of main lead to $next already, and $version is older. Take $next or a later version. $how"
  fi
  echo "The quickstart names $version."
}

# Reads GitHub's API: prints what the second argument selects of the answer. Ends with status 4 where GitHub does not know the thing, and with
# 1, after its message, where it gave no answer to rely on.
ask_github() {
  local answer
  if answer="$(gh api "$1" --jq "$2" 2>&1)"; then
    echo "$answer"
  elif [[ "$answer" == *"HTTP 404"* ]]; then
    return 4
  else
    echo "$answer" >&2
    return 1
  fi
}

source_of_the_release() {
  local commit status result=0
  commit="$(git -C "$root" rev-parse HEAD)"
  # The commit as main sees it: 'identical' is its newest one, and 'behind' an older one of main.
  status="$(ask_github "repos/$repository/compare/main...$commit" '.status')" || result=$?
  if [ "$result" = 1 ]; then
    give_up "GitHub did not say whether the commit $commit is on main; the log has its answer. Nothing is wrong with the tag: run the job again."
  fi
  case "$status" in
    identical | behind) ;;
    *) refuse "The commit $commit is not on main, where every change is checked before it can be released. Merge it, and tag the commit it has on main." ;;
  esac
  echo "The commit $commit is on main."
}

approval() {
  local rules result=0 reviewers bypass restricted open_to
  rules="$(ask_github "repos/$repository/environments/release" \
    '[([.protection_rules[] | select(.type == "required_reviewers") | .reviewers[]] | length), .can_admins_bypass, (.deployment_branch_policy.custom_branch_policies // false)] | join(" ")')" || result=$?
  case "$result" in
    0) ;;
    4) refuse "This repository has no environment 'release'. GitHub would create it without any rule, and the release would be published without an approval. $how" ;;
    *) give_up "GitHub did not say who approves a release; the log has its answer. Nothing is wrong with the tag: run the job again." ;;
  esac
  read -r reviewers bypass restricted <<<"$rules"
  open_to="every branch and tag"
  if [ "$restricted" = "true" ]; then
    open_to="$(ask_github "repos/$repository/environments/release/deployment-branch-policies?per_page=100" \
      '([.branch_policies[] | .type + " " + .name] | sort | join(", ")) + (if .total_count > (.branch_policies | length) then " and more" else "" end)')" ||
      give_up "GitHub did not say what the environment 'release' is open to; the log has its answer. Nothing is wrong with the tag: run the job again."
  fi
  if [ "$reviewers" = 0 ]; then
    refuse "The environment 'release' names no required reviewer, so the release would be published without an approval. $how"
  fi
  if [ "$bypass" != "false" ]; then
    refuse "The environment 'release' lets an administrator publish a release past its reviewers. Switch off 'Allow administrators to bypass configured protection rules' in its settings. $how"
  fi
  if [ "$open_to" != "tag 20*" ]; then
    refuse "The environment 'release' has to be open to the tags '20*' and to nothing else, because only such a tag releases. It is open to: ${open_to:-nothing}. $how"
  fi
  echo "A release waits for the approval of a reviewer of the environment 'release'."
}

engine() {
  local version commit image listed tagged digest token
  version="$(property zenbpm.version)"
  commit="$(property zenbpm.commit)"
  image="$(property zenbpm.image)"
  local fix="Pin an engine release first, in the root pom.xml: 'zenbpm.version' is its tag, 'zenbpm.commit' the commit that tag points at, and 'zenbpm.image' is $engine_image@sha256:<digest>, with the digest of $engine_image:<tag>. 'Moving the pin' in the README has all steps."
  if ! [[ "$version" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    refuse "'zenbpm.version' of the root pom.xml is '$version', which names no engine release. $fix"
  fi
  # An annotated tag is listed twice, the second time as the commit it points at.
  if ! listed="$(git ls-remote "$engine_repository" "refs/tags/$version" "refs/tags/$version^{}")"; then
    give_up "The tags of the engine could not be read from $engine_repository. Run the job again."
  fi
  tagged="$(awk '{ commit = $1 } END { print commit }' <<<"$listed")"
  if [ -z "$tagged" ]; then
    refuse "The engine has no tag '$version', which 'zenbpm.version' of the root pom.xml names. $fix"
  fi
  if [ "$tagged" != "$commit" ]; then
    refuse "The engine pin is no engine release: the engine's tag $version points at the commit $tagged, and 'zenbpm.commit' of the root pom.xml is '$commit'. $fix"
  fi
  # The digest the registry names for the tag is the one 'docker pull' records. Without an answer it stays empty.
  token="$(curl --silent --fail "https://ghcr.io/token?scope=repository:${engine_image#ghcr.io/}:pull" |
    sed -nE 's/.*"token":"([^"]+)".*/\1/p' || true)"
  digest="$(curl --silent --fail --head --header "Authorization: Bearer $token" \
    --header "Accept: application/vnd.oci.image.index.v1+json, application/vnd.docker.distribution.manifest.list.v2+json, application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json" \
    "https://ghcr.io/v2/${engine_image#ghcr.io/}/manifests/$version" |
    tr -d '\r' | sed -nE 's/^docker-content-digest: *(sha256:[0-9a-f]{64})$/\1/Ip' || true)"
  if [ -z "$digest" ]; then
    give_up "The registry named no image $engine_image:$version. Run the job again. If it stays that way, that engine release has no image and cannot be pinned."
  fi
  if [ "$image" != "$engine_image@$digest" ]; then
    refuse "The engine's image $engine_image:$version is $engine_image@$digest, and 'zenbpm.image' of the root pom.xml is '$image'. $fix"
  fi
  echo "The engine pin is the engine release $version: commit $commit, image $image."
}

notes() {
  local tag="$1" file="$2" reference object message result=0
  reference="$(ask_github "repos/$repository/git/ref/tags/$tag" '.object.type + " " + .object.sha')" || result=$?
  if [ "$result" = 1 ]; then
    give_up "GitHub did not hand out the tag '$tag'; the log has its answer. Nothing is wrong with the tag: run the job again."
  fi
  if [ "$result" != 0 ]; then
    refuse "This repository has no tag '$tag' on GitHub, so there is no message to publish as the notes of the release. $how"
  fi
  object="${reference#* }"
  if [ "${reference%% *}" != "tag" ]; then
    refuse "The tag '$tag' is a lightweight one, which has no message for the notes of the release. Delete it and push an annotated one. $how"
  fi
  message="$(ask_github "repos/$repository/git/tags/$object" '.message')" ||
    give_up "GitHub did not hand out the message of the tag '$tag'; the log has its answer. Nothing is wrong with the tag: run the job again."
  # A signed tag has its signature at the end of its message.
  sed '/^-----BEGIN [A-Z ]*SIGNATURE-----$/,$d' <<<"$message" >"$file"
  if [ -z "$(tr -d '[:space:]' <"$file")" ]; then
    refuse "The message of the tag '$tag' is empty, and it is what the release publishes as its notes. Delete the tag and push it again with its notes. $how"
  fi
  echo "The notes of the release, from the message of the tag $tag:"
  cat "$file"
}

# A refusal nobody expects would stop the release that is rehearsed. One that is expected and does not come is as bad: either its reason is gone
# and the list is out of date, or the check does not work any more, and a release would show that too late.
refusals() {
  local version="$1" expected check status file wrong=""
  shift
  expected=" $* "
  for check in "$@"; do
    case "$check" in
      source | approval | engine | notes) ;;
      *) usage ;;
    esac
  done
  file="$(mktemp)"
  for check in documents source approval engine notes; do
    status=0
    case "$check" in
      documents) "${BASH_SOURCE[0]}" documents "$version" || status=$? ;;
      notes) "${BASH_SOURCE[0]}" notes "$version" "$file" || status=$? ;;
      *) "${BASH_SOURCE[0]}" "$check" || status=$? ;;
    esac
    if [ "$check $status" = "documents 3" ]; then
      say "\`documents\` refuses, as it does until a change names the release."
      continue
    fi
    case "$status $expected" in
      "3 "*" $check "*) say "\`$check\` refuses, as expected." ;;
      "3 "*) wrong="$wrong $check"; say "**\`$check\` refuses, and nobody expects it.**" ;;
      "0 "*" $check "*) wrong="$wrong $check"; say "**\`$check\` does not refuse any more.** If its reason is gone, take it off the list in .github/workflows/release.yml." ;;
      "0 "*) say "\`$check\` has nothing against the release." ;;
      *) wrong="$wrong $check"; say "**\`$check\` came to no answer.**" ;;
    esac
  done
  rm "$file"
  if [ -n "$wrong" ]; then
    give_up "Not as expected:$wrong."
  fi
}

# Refuses a directory that does not have exactly the files a release of the version publishes.
have_every_file() {
  local expected staged
  expected="$("$root/bin/published-artifacts.sh" "$2")"
  staged="$(published_files "$1/repository")"
  if [ "$staged" != "$expected" ]; then
    refuse "$1 does not have exactly the files a release of $2 publishes:
$(diff <(echo "$expected") <(echo "$staged") | sed -n 's/^< /    missing:    /p; s/^> /    unexpected: /p')"
  fi
}

stage() {
  local version
  version="$(version "$1")"
  mkdir -p "$2"
  # With every test of the published modules. The script checks what arrived, and that a release names no snapshot.
  "$root/bin/stage-artifacts.sh" "$2/repository" --update-snapshots "-Drevision=$version"
}

# The version of a staged release, or a refusal where none is staged.
staged_version() {
  local version
  version="$(find "$1/repository/$group_path/$bom" -mindepth 1 -maxdepth 1 -type d -printf '%f\n' 2>/dev/null || true)"
  if ! [[ "$version" =~ $version_form ]]; then
    refuse "$1 has no staged release. Run 'bin/release.sh stage' first."
  fi
  echo "$version"
}

# Every variable named has to have a value. Only the names are ever printed.
require() {
  local name missing=""
  for name in "$@"; do
    [ -n "${!name:-}" ] || missing="$missing $name"
  done
  if [ -n "$missing" ]; then
    refuse "These variables are empty:$missing. On GitHub they are secrets. $how"
  fi
}

# Where 'bundle' and 'rehearse' work, the key in it included. It is gone when the script ends.
scratch=""
clean_up() {
  if [ -n "$scratch" ]; then
    gpgconf --homedir "$scratch/keys" --kill all 2>/dev/null || true
    rm -rf "$scratch"
  fi
}
trap clean_up EXIT

# The checksum alone, without a line break behind it, as the files on Maven Central have it.
checksum() {
  local sum
  sum="$("$1" <"$2")"
  printf '%s' "${sum%% *}"
}

bundle() {
  local version keys layout file
  version="$(staged_version "$1")"
  have_every_file "$1" "$version"
  require MAVEN_GPG_PRIVATE_KEY MAVEN_GPG_PASSPHRASE
  scratch="$(mktemp -d)"
  keys="$scratch/keys"
  layout="$scratch/layout"
  mkdir -m 700 "$keys"
  mkdir "$layout"
  if ! gpg --homedir "$keys" --batch --quiet --import <<<"$MAVEN_GPG_PRIVATE_KEY"; then
    refuse "MAVEN_GPG_PRIVATE_KEY is no key gpg can import. It is what 'gpg --armor --export-secret-keys <key>' prints."
  fi
  while read -r file; do
    file="$group_path/${file%%/*}/$version/${file#*/}"
    mkdir -p "$layout/$(dirname "$file")"
    cp "$1/repository/$file" "$layout/$file"
    if ! gpg --homedir "$keys" --batch --quiet --pinentry-mode loopback --passphrase-fd 3 \
      --armor --detach-sign --output "$layout/$file.asc" "$layout/$file" 3<<<"$MAVEN_GPG_PASSPHRASE"; then
      refuse "gpg could not sign $file. MAVEN_GPG_PASSPHRASE has to be the passphrase of the key in MAVEN_GPG_PRIVATE_KEY, and the key must not have expired."
    fi
    checksum md5sum "$layout/$file" >"$layout/$file.md5"
    checksum sha1sum "$layout/$file" >"$layout/$file.sha1"
  done < <(published_files "$1/repository")
  (cd "$layout" && zip --quiet --recurse-paths - org) >"$1/bundle.zip"
  echo "Signed the files of $version and packed them into $1/bundle.zip."
}

rehearse() {
  local keys unpacked version expected bundled file path error
  version="$(staged_version "$1")"
  scratch="$(mktemp -d)"
  keys="$scratch/keys"
  unpacked="$scratch/unpacked"
  mkdir -m 700 "$keys"
  mkdir "$unpacked"
  if ! error="$(gpg --homedir "$keys" --batch --quiet --pinentry-mode loopback --passphrase rehearsal \
    --quick-generate-key "A rehearsal that releases nothing" default default 1d 2>&1)"; then
    give_up "gpg could not make the throw-away key of the rehearsal: $error"
  fi
  # In a process of its own, as a release does it. This one keeps the key to check the signatures.
  MAVEN_GPG_PRIVATE_KEY="$(gpg --homedir "$keys" --batch --quiet --pinentry-mode loopback \
    --passphrase rehearsal --armor --export-secret-keys)" \
    MAVEN_GPG_PASSPHRASE=rehearsal "${BASH_SOURCE[0]}" bundle "$1"
  unzip -q "$1/bundle.zip" -d "$unpacked"
  # Signed with the throw-away key, it must not be handed on with the staged release.
  rm "$1/bundle.zip"
  expected="$(published_files "$1/repository" | sed 'p; s/$/.asc/p; s/\.asc$/.md5/p; s/\.md5$/.sha1/' | LC_ALL=C sort)"
  bundled="$(cd "$unpacked" && find . -type f -printf '%P\n' |
    sed -E "s#^$group_path/([^/]+)/$version/#\1/#" | LC_ALL=C sort)"
  if [ "$bundled" != "$expected" ]; then
    refuse "The bundle does not have exactly the staged files, each with its signature and its checksums:
$(diff <(echo "$expected") <(echo "$bundled") | sed -n 's/^< /    missing:    /p; s/^> /    unexpected: /p')"
  fi
  while read -r file; do
    path="$group_path/${file%%/*}/$version/${file#*/}"
    if ! cmp --silent "$1/repository/$path" "$unpacked/$path"; then
      refuse "The bundle changed $file."
    fi
    if ! gpg --homedir "$keys" --batch --quiet --verify "$unpacked/$path.asc" "$unpacked/$path" 2>/dev/null; then
      refuse "The signature of $file in the bundle does not fit the file."
    fi
    if ! cmp --silent <(checksum md5sum "$unpacked/$path") "$unpacked/$path.md5" ||
      ! cmp --silent <(checksum sha1sum "$unpacked/$path") "$unpacked/$path.sha1"; then
      refuse "A checksum of $file in the bundle does not fit the file."
    fi
  done < <(published_files "$1/repository")
  echo "The bundle has the $(published_files "$1/repository" | wc -l) staged files unchanged, each signed and with its checksums."
}

# Calls the portal of Maven Central and prints its answer. Ends with status 1 where the portal refused the call, with 3 where it refused the
# token, and with 2 where nobody can tell what it made of the call. curl reads the token from a file descriptor, because every process of a
# machine can read the arguments of another one.
portal() {
  local answer status
  answer="$(curl --silent --show-error --max-time 600 --write-out '\n%{http_code}' \
    --config <(printf 'header = "Authorization: Bearer %s"\n' \
      "$(printf '%s:%s' "$MAVEN_CENTRAL_USERNAME" "$MAVEN_CENTRAL_TOKEN" | base64 --wrap 0)") "$@")" || return 2
  status="${answer##*$'\n'}"
  echo "${answer%$'\n'*}"
  case "$status" in
    2??) ;;
    401 | 403)
      echo "Maven Central answered $status: MAVEN_CENTRAL_USERNAME and MAVEN_CENTRAL_TOKEN are no user token that may publish $group." >&2
      return 3
      ;;
    4??)
      echo "Maven Central answered $status." >&2
      return 1
      ;;
    *)
      echo "Maven Central answered $status." >&2
      return 2
      ;;
  esac
}

upload() {
  local version answer deployment state="" deadline result=0
  version="$(staged_version "$1")"
  require MAVEN_CENTRAL_USERNAME MAVEN_CENTRAL_TOKEN
  if [ ! -s "$1/bundle.zip" ]; then
    refuse "$1 has no bundle.zip. Run 'bin/release.sh bundle' first."
  fi
  # A deployment is published as a whole, so one artifact answers for all. A job that is run again behind an upload that was published goes on
  # with its next step. The portal is asked and not repo1.maven.org, which goes on saying "not found" for many minutes after the publication.
  answer="$(portal --max-time 60 "$central/published?namespace=$group&name=$bom&version=$version")" || result=$?
  case "$result $answer" in
    "0 "*'"published":true'* | "0 "*'"published": true'*)
      echo "Maven Central has $version already. Nothing was uploaded."
      return
      ;;
    "0 "*'"published":false'* | "0 "*'"published": false'*) ;;
    *) give_up "Maven Central did not say whether it has $version already, so nothing was uploaded. The log has its answer. ${answer:-It sent nothing.} Once the reason is gone, run the job again." ;;
  esac
  deployment="$(portal --form "bundle=@$1/bundle.zip;type=application/octet-stream" \
    "$central/upload?name=process-engine-adapters-zenbpm-$version&publishingType=AUTOMATIC")" || result=$?
  if [ "$result" = 2 ]; then
    give_up "Maven Central gave no answer to the upload of $version, and may have taken it all the same. Look at $deployments before you run this job again: where a deployment of $version is on its way, wait until it is published or failed."
  fi
  if [ "$result" != 0 ]; then
    refuse "Maven Central did not take the upload of $version: $deployment"
  fi
  if ! [[ "$deployment" =~ ^[0-9a-f-]{36}$ ]]; then
    give_up "Maven Central answered the upload of $version with no deployment id but: $deployment. Look at $deployments before you run this job again."
  fi
  echo "Uploaded $version as the deployment $deployment."
  # By the clock and not by the number of looks, because a look may take a minute itself. One that gets no answer is made again.
  deadline=$((SECONDS + ${CENTRAL_PATIENCE:-2700}))
  while ((SECONDS < deadline)); do
    result=0
    answer="$(portal --max-time 60 --request POST "$central/status?id=$deployment")" || result=$?
    case "$result" in
      0) state="$(sed -nE 's/.*"deploymentState" *: *"([A-Z]+)".*/\1/p' <<<"$answer")" ;;
      # No later look gets another answer, while any other refusal may pass.
      3) refuse "Maven Central took the upload of $version, but refuses the token now, so nobody here sees how the deployment $deployment ends. Follow it at $deployments, correct the token, and run this job again once the deployment is published or failed." ;;
    esac
    case "$state" in
      PUBLISHED)
        echo "Maven Central published $version."
        return
        ;;
      FAILED)
        refuse "Maven Central refused the deployment $deployment and published nothing of it: $answer"
        ;;
    esac
    sleep "${CENTRAL_PAUSE:-20}"
  done
  give_up "The deployment $deployment of $version is still '${state:-unknown}'. Follow it at $deployments, and run this job again once it is published: it uploads nothing a second time then."
}

command="${1:-}"
shift || true
case "$command" in
  version) [ "$#" -le 1 ] || usage; version "${1:-}" ;;
  documents) [ "$#" -eq 1 ] || usage; documents "$1" ;;
  source) [ "$#" -eq 0 ] || usage; source_of_the_release ;;
  approval) [ "$#" -eq 0 ] || usage; approval ;;
  engine) [ "$#" -eq 0 ] || usage; engine ;;
  notes) [ "$#" -eq 2 ] || usage; notes "$1" "$2" ;;
  refusals) [ "$#" -ge 1 ] || usage; refusals "$@" ;;
  stage) [ "$#" -eq 2 ] || usage; stage "$1" "$2" ;;
  bundle) [ "$#" -eq 1 ] || usage; bundle "$1" ;;
  rehearse) [ "$#" -eq 1 ] || usage; rehearse "$1" ;;
  upload) [ "$#" -eq 1 ] || usage; upload "$1" ;;
  *) usage ;;
esac
