#!/usr/bin/env bash
#
# Copyright (c) 2026 Process Builders Initiative
# SPDX-License-Identifier: Apache-2.0
#
# Runs the example application as its README says, and ends with 0 when every request was answered as expected and every process ended:
#
#   bin/build-engine-image.sh        # once
#   ./mvnw package -DskipTests
#   bin/run-example.sh
#
# It starts the engine of the compose file and the application, sends the requests of simple-process-demo.http with the HTTP client of
# JetBrains, and stops what it started, also after a failure. Needs Docker with compose, and Java. The HTTP client uses the network of
# the host, as Docker has it on Linux.
#
# Other ports: EXAMPLE_PORT, ZENBPM_REST_PORT and ZENBPM_GRPC_PORT.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
example="$root/examples/java-zenbpm"
client="jetbrains/intellij-http-client:2026.3.2"

export EXAMPLE_PORT="${EXAMPLE_PORT:-18082}"
export ZENBPM_REST_PORT="${ZENBPM_REST_PORT:-8080}"
export ZENBPM_GRPC_PORT="${ZENBPM_GRPC_PORT:-9090}"

jars=("$example"/target/*-exec.jar)
if [ ! -f "${jars[0]}" ] || [ ${#jars[@]} -ne 1 ]; then
  echo "There has to be one runnable jar in examples/java-zenbpm/target. Build it with './mvnw package -DskipTests'." >&2
  exit 2
fi

# A project of its own, so that an engine a person started with the same file stays.
compose=(docker compose --project-name "zenbpm-example-run-$$" --file "$example/docker-compose.yaml")
client_name="zenbpm-example-client-$$"
work="$(mktemp -d)"
application=""
running=""

# Runs a command that takes long. The shell obeys a signal only between two commands, but at once while it waits for one in the background.
interruptibly() {
  local status=0
  "$@" &
  running=$!
  wait "$running" || status=$?
  running=""
  return "$status"
}

stop() {
  local status=$?
  trap - EXIT
  if [ -n "$running" ]; then
    kill "$running" 2>/dev/null || true
    wait "$running" 2>/dev/null || true
  fi
  # Ending the command line of Docker does not surely end its container.
  docker rm --force "$client_name" >/dev/null 2>&1 || true
  if [ "$status" -ne 0 ]; then
    if [ -f "$work/application.log" ]; then
      echo "--- The log of the application:" >&2
      cat "$work/application.log" >&2
    fi
    echo "--- The end of the log of the engine:" >&2
    "${compose[@]}" logs --tail 50 zenbpm >&2 || true
  fi
  if [ -n "$application" ]; then
    kill "$application" 2>/dev/null || true
    wait "$application" 2>/dev/null || true
  fi
  "${compose[@]}" down --volumes || status=1
  rm -rf "$work"
  exit "$status"
}
trap stop EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Now and then a new engine gives up its own start ("failed to bootstrap cluster: boot timeout"). The next one starts.
start_engine() {
  local attempt
  for attempt in 1 2 3; do
    echo "Starting the engine, attempt $attempt."
    if interruptibly "${compose[@]}" up --detach --wait zenbpm; then return 0; fi
    "${compose[@]}" logs --tail 20 zenbpm >&2 || true
    "${compose[@]}" down --volumes
  done
  echo "The engine did not start." >&2
  return 1
}

# Two minutes at most. The application itself waits for the engine for one. Spring says "Started" before that, so the end of the start is read from
# the lifecycle of the Process Engine API.
await_application() {
  for _ in {1..120}; do
    if grep -q "Lifecycle phase RUNNING .* reached" "$work/application.log"; then return 0; fi
    if ! kill -0 "$application" 2>/dev/null; then
      echo "The application ended before it was ready." >&2
      return 1
    fi
    sleep 1
  done
  echo "The application was not ready within two minutes." >&2
  return 1
}

start_engine

echo "Starting the application."
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -jar "${jars[0]}" >"$work/application.log" 2>&1 &
application=$!
await_application

echo "Sending the requests."
# A variable in the file wins over one on the command line of the client, so the ports go into a copy.
sed -e "s|^@application = .*|@application = http://localhost:$EXAMPLE_PORT|" -e "s|^@engine = .*|@engine = http://localhost:$ZENBPM_REST_PORT|" \
  "$example/simple-process-demo.http" >"$work/simple-process-demo.http"
interruptibly docker run --rm --name "$client_name" --network host --volume "$work/simple-process-demo.http:/workdir/simple-process-demo.http:ro" "$client" --no-progress simple-process-demo.http
echo "Every process ended."
