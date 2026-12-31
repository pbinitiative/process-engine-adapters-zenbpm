#!/usr/bin/env bash
#
# Copyright (c) 2026 Process Builders Initiative
# SPDX-License-Identifier: Apache-2.0
#
# Publishes the artifacts as the snapshot the root POM names. The job 'snapshots' of .github/workflows/checks.yml runs it behind the tests of
# the same commit, so it runs none. With a directory it puts the files there instead and checks them, and nothing leaves the machine.
#
#   bin/publish-snapshots.sh                # on GitHub Actions, to the GitHub Packages of this repository
#   bin/publish-snapshots.sh /tmp/snapshots
set -euo pipefail

if [ "$#" -gt 1 ]; then
  echo "usage: $0 [<directory>]" >&2
  exit 2
fi
root="$(cd "$(dirname "$0")/.." && pwd)"
version="$(sed -nE 's|^ *<revision>([^<]+)</revision> *$|\1|p' "$root/pom.xml")"
without_tests=(-DskipTests -DskipITs)

if [[ "$version" != *-SNAPSHOT ]]; then
  echo "The root POM names the version '$version', which is no snapshot. A release has a way of its own, see docs/releasing.md." >&2
  exit 1
fi
if [ "$#" -eq 1 ]; then
  exec "$root/bin/stage-artifacts.sh" "$1" "${without_tests[@]}"
fi
if [ "${GITHUB_ACTIONS:-}" != true ]; then
  echo "Only GitHub Actions publishes snapshots, so that each is a commit of main. Name a directory to see what would be published." >&2
  exit 1
fi
# The run of an older commit may come to this point later than that of a newer one, and would replace the newer snapshot.
newest="$(git ls-remote "https://github.com/$GITHUB_REPOSITORY.git" refs/heads/main | cut -f 1)"
if [ "$newest" != "$GITHUB_SHA" ]; then
  echo "Main has moved on to $newest, whose own run publishes. Nothing was published." | tee -a "$GITHUB_STEP_SUMMARY"
  exit 0
fi
cd "$root"
./mvnw --batch-mode --no-transfer-progress -DskipExamples -Djavadoc "${without_tests[@]}" deploy
echo "Published the snapshot $version." | tee -a "$GITHUB_STEP_SUMMARY"
