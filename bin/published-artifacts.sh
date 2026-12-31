#!/usr/bin/env bash
#
# Copyright (c) 2026 Process Builders Initiative
# Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
# SPDX-License-Identifier: Apache-2.0
#
# Prints the files this repository publishes in the given version, one per line, as <artifactId>/<file name>. Nothing else is
# published: no root POM, no fixtures of the tests, no example. bin/stage-artifacts.sh holds the build to it.
#
#   bin/published-artifacts.sh 2027.01.1
set -euo pipefail

if [ "$#" -ne 1 ] || [ -z "$1" ]; then
  echo "usage: $0 <version>" >&2
  exit 2
fi
version="$1"

{
  for module in client core spring-boot-starter testing test-container; do
    artifact="process-engine-adapter-zenbpm-$module"
    echo "$artifact/$artifact-$version.jar"
    echo "$artifact/$artifact-$version-sources.jar"
    echo "$artifact/$artifact-$version-javadoc.jar"
    echo "$artifact/$artifact-$version.pom"
  done
  echo "process-engine-adapter-zenbpm-bom/process-engine-adapter-zenbpm-bom-$version.pom"
} | LC_ALL=C sort
