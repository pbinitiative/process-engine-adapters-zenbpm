#!/usr/bin/env bash
#
# Copyright (c) 2026 Process Builders Initiative
# SPDX-License-Identifier: Apache-2.0
#
# Builds and runs the project of docs/quickstart-zenbpm.md as an application outside this repository does: from the artifacts as they would be
# published, with the versions its own Spring Boot has. It ends with 0 when the tests of the project passed and the process of the running
# application has ended.
#
#   bin/build-engine-image.sh        # once
#   bin/run-quickstart.sh
#
# What it builds and starts is gone afterwards, also after a failure, and the local Maven repository gets nothing of it. Needs Docker, curl and
# python3. The engine gets ports nobody uses.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
image="$(sed -nE 's|^ *<zenbpm\.image>([^<]+)</zenbpm\.image> *$|\1|p' "$root/pom.xml")"
version="$(sed -nE 's|^ *<revision>([^<]+)</revision> *$|\1|p' "$root/pom.xml")"
adapter="dev.bpm-crafters.process-api.adapter.zenbpm"
work="$(mktemp -d)"
engine="zenbpm-quickstart-run-$$"
application=""

stop() {
  local status=$?
  trap - EXIT
  if [ -n "$application" ]; then
    kill "$application" 2>/dev/null || true
    wait "$application" 2>/dev/null || true
  fi
  if [ "$status" -ne 0 ] && [ -f "$work/application.log" ]; then
    echo "--- The log of the application:" >&2
    cat "$work/application.log" >&2
  fi
  docker rm --force "$engine" >/dev/null 2>&1 || true
  rm -rf "$work"
  exit "$status"
}
trap stop EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# The address the engine has on this machine for one of its ports.
address() { docker port "$engine" "$1/tcp" | head -n 1; }

# Now and then a new engine gives up its own start ("failed to bootstrap cluster: boot timeout"). The next one starts.
start_engine() {
  local attempt
  for attempt in 1 2 3; do
    echo "Starting the engine, attempt $attempt."
    docker run --detach --name "$engine" --publish 127.0.0.1::8080 --publish 127.0.0.1::9090 "$image" >/dev/null
    if curl --silent --fail --output /dev/null --retry 60 --retry-delay 1 --retry-max-time 60 --retry-all-errors "http://$(address 8080)/system/health/ready"; then
      return 0
    fi
    docker logs --tail 20 "$engine" >&2
    docker rm --force "$engine" >/dev/null
  done
  echo "The engine did not start." >&2
  return 1
}

echo "Building the artifacts of $version."
"$root/bin/stage-artifacts.sh" "$work/staged" --quiet -DskipTests -DskipITs

# A copy, because the project must not find the one around it. The version is given, since the project may name a release already.
cp -r "$root/examples/quickstart" "$work/project"
rm -rf "$work/project/target"
cat >"$work/settings.xml" <<XML
<settings>
  <profiles>
    <profile>
      <id>staged</id>
      <repositories>
        <repository>
          <id>staged</id>
          <url>file://$work/staged</url>
        </repository>
      </repositories>
    </profile>
  </profiles>
  <activeProfiles>
    <activeProfile>staged</activeProfile>
  </activeProfiles>
</settings>
XML
echo "Building the project from them, with its tests."
# The local repository is read and not written. What is missing in it goes to a place of this run.
"$root/mvnw" --batch-mode --no-transfer-progress --file "$work/project/pom.xml" --settings "$work/settings.xml" \
  "-Dmaven.repo.local=$work/repository" "-Dmaven.repo.local.tail=$HOME/.m2/repository" "-Dzenbpm-adapter.version=$version" verify
if [ ! -d "$work/repository/org/pbinitiative/zenbpm/process-engine-adapter-zenbpm-spring-boot-starter/$version" ]; then
  echo "The project was not built from the artifacts of this build, but from some the local Maven repository has." >&2
  exit 1
fi

start_engine
echo "Running the application."
touch "$work/application.log"
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -jar "$work"/project/target/greeting-*.jar \
  "--$adapter.engine.rest-address=http://$(address 8080)" "--$adapter.engine.grpc-address=$(address 9090)" >>"$work/application.log" 2>&1 &
application=$!
# Two minutes at most, and no longer than the application lives.
instance="$(timeout 120 tail --pid="$application" --lines=+1 --follow "$work/application.log" |
  sed -nE '/Started the process instance/{s/.*Started the process instance ([0-9]+).*/\1/p;q}' || true)"
if [ -z "$instance" ]; then
  echo "The application started no process instance." >&2
  exit 1
fi
python3 - "http://$(address 8080)/v1/process-instances/$instance" <<'PYTHON'
import json, sys, time, urllib.request

for _ in range(60):
    instance = json.load(urllib.request.urlopen(sys.argv[1], timeout=10))
    if instance["state"] == "completed" and instance["variables"].get("greeting") == "Hello Kermit":
        sys.exit(print("The process has ended:", json.dumps(instance)))
    time.sleep(0.5)
sys.exit(f"The process did not end with its greeting: {json.dumps(instance)}")
PYTHON
