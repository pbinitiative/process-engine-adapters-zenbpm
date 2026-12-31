#!/usr/bin/env bash
#
# Copyright (c) 2026 Process Builders Initiative
# Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
# SPDX-License-Identifier: Apache-2.0
#
# Builds the artifacts and puts what would be published into <directory>, laid out as a Maven repository. Then it checks that exactly the
# published files are there and that their POMs can be used without this build. Nothing leaves the machine, and nothing reaches the local
# Maven repository, where it could stand in for what a registry holds.
#
#   bin/stage-artifacts.sh <directory> [<option of Maven>...]
#   bin/stage-artifacts.sh /tmp/staged -DskipTests -DskipITs
#   bin/stage-artifacts.sh /tmp/staged -Drevision=2027.01.1        # as that version
set -euo pipefail

if [ "$#" -lt 1 ] || [ -z "$1" ]; then
  echo "usage: $0 <directory> [<option of Maven>...]" >&2
  exit 2
fi
root="$(cd "$(dirname "$0")/.." && pwd)"
mkdir -p "$1"
staged="$(cd "$1" && pwd)"
shift

if [ -n "$(ls -A "$staged")" ]; then
  echo "$staged is not empty. What is in it already would be taken for a result of this build." >&2
  exit 1
fi

# Also an upload is noted in the local repository. So that one is read only, and what Maven writes goes to a place of this run.
written="$(mktemp -d)"
trap 'rm -rf "$written"' EXIT

(cd "$root" && ./mvnw --batch-mode --no-transfer-progress "-Dmaven.repo.local=$written" "-Dmaven.repo.local.tail=$HOME/.m2/repository" \
  -DskipExamples -Djavadoc -Dmaven.install.skip=true "$@" "-DaltDeploymentRepository=staged::file://$staged" deploy)

"$root/bin/check-published.py" "$staged"
