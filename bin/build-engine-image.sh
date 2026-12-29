#!/usr/bin/env bash
#
# Copyright (c) 2026 Process Builders Initiative
# SPDX-License-Identifier: Apache-2.0
#
# Builds the image of the pinned engine, for which no image is published, see decision 6 in the repository's DECISIONS.md:
#
#   bin/build-engine-image.sh                  # 'zenbpm.commit' and 'zenbpm.image' of the root pom.xml
#   bin/build-engine-image.sh <commit> <tag>   # another commit, under a tag of its own
#
# The engine's source is fetched from GitHub at exactly that commit, without a login, into a temporary folder, and built with
# the engine's own target 'docker-build-local'. Needs git, make and Docker; Go runs inside the image build.
#
# When the tag exists, nothing is done. The script trusts the tag; the engine test that compares the commit a running engine
# reports with the pin is what holds it.
set -euo pipefail

repository="https://github.com/pbinitiative/zenbpm.git"
root="$(cd "$(dirname "$0")/.." && pwd)"

if [ $# -ne 0 ] && [ $# -ne 2 ]; then
  echo "usage: bin/build-engine-image.sh [<commit> <tag>]" >&2
  exit 2
fi

# The value of a property of the root pom.xml.
property() {
  sed -nE "s|^ *<$1>([^<]+)</$1> *$|\1|p" "$root/pom.xml"
}

if [ $# -eq 2 ]; then
  commit="$1"
  image="$2"
  branch="unknown"
else
  commit="$(property 'zenbpm\.commit')"
  image="$(property 'zenbpm\.image')"
  branch="$(property 'zenbpm\.branch')"
fi

if ! [[ "$commit" =~ ^[0-9a-f]{40}$ ]]; then
  echo "'$commit' is not a full commit of 40 hexadecimal characters." >&2
  exit 1
fi
if [ -z "$image" ] || [[ "$image" == */* ]] || [[ "$image" == *@* ]] || [[ "$image" != *:* ]]; then
  echo "'$image' is not a local tag of the form 'name:tag'. An image of a registry is pulled, not built." >&2
  exit 1
fi

if docker image inspect "$image" >/dev/null 2>&1; then
  echo "The image $image exists, nothing to do."
  exit 0
fi

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

echo "Fetching the engine at $commit."
git -C "$work" init --quiet
git -C "$work" fetch --quiet --depth 1 "$repository" "$commit"
git -C "$work" checkout --quiet --detach FETCH_HEAD

echo "Building $image."
# a detached checkout knows no branch, and the engine reports what it is told here
make -C "$work" docker-build-local BUILD_COMMIT="$commit" BUILD_BRANCH="$branch" LOCAL_DOCKER_IMAGE="$image"
echo "Built $image from commit $commit."
