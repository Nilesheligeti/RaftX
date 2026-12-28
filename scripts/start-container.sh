#!/bin/sh
# Start three internal RaftDB nodes and the public gateway in one container.
# Node HTTP ports stay internal on 8081, 8082 and 8083. Only the gateway port
# (Render sets $PORT) is published to the internet.
set -eu

APP_DIR="${RAFT_APP_DIR:-/app}"
JAR="${RAFT_JAR:-$APP_DIR/raftdb-0.1.0.jar}"
GATEWAY_CLASSES="${RAFT_GATEWAY_CLASSES:-$APP_DIR/gateway-classes}"
DATA_ROOT="${RAFT_DATA_DIR:-$APP_DIR/data}"
LOG_DIR="${RAFT_LOG_DIR:-$APP_DIR/logs}"
PEERS="1@localhost:8081,2@localhost:8082,3@localhost:8083"

# Small heaps keep three Spring Boot nodes plus the gateway under a 512 MB
# container limit. All values can be overridden with environment variables.
NODE_JAVA_OPTS="${NODE_JAVA_OPTS:--Xms16m -Xmx72m -XX:MaxMetaspaceSize=64m -XX:ReservedCodeCacheSize=24m -Xss512k -XX:+UseSerialGC -XX:TieredStopAtLevel=1}"
GATEWAY_JAVA_OPTS="${GATEWAY_JAVA_OPTS:--Xms16m -Xmx64m -XX:+UseSerialGC -XX:TieredStopAtLevel=1}"

export PORT="${PORT:-10000}"

if [ ! -f "$JAR" ]; then
  echo "Missing jar: $JAR" >&2
  exit 1
fi
if [ ! -d "$GATEWAY_CLASSES" ]; then
  echo "Missing gateway classes: $GATEWAY_CLASSES" >&2
  exit 1
fi

mkdir -p "$DATA_ROOT" "$LOG_DIR"

pids=""
gateway_pid=""
cleanup() {
  trap - TERM INT EXIT
  if [ -n "$gateway_pid" ]; then
    kill "$gateway_pid" 2>/dev/null || true
  fi
  for pid in $pids; do
    kill "$pid" 2>/dev/null || true
  done
  wait 2>/dev/null || true
}
trap cleanup TERM INT EXIT

for id in 1 2 3; do
  node_port=$((8080 + id))
  mkdir -p "$DATA_ROOT/node-$id"
  # shellcheck disable=SC2086
  java $NODE_JAVA_OPTS -jar "$JAR" \
    --node.id="$id" \
    --node.port="$node_port" \
    --node.peers="$PEERS" \
    --node.data-dir="$DATA_ROOT/node-$id" \
    >> "$LOG_DIR/node-$id.log" 2>&1 &
  pids="$pids $!"
  echo "Started node $id on internal port $node_port (pid $!)"
done

# shellcheck disable=SC2086
java $GATEWAY_JAVA_OPTS -cp "$GATEWAY_CLASSES" com.raftx.gateway.PublicGateway &
gateway_pid=$!
echo "Started public gateway on port $PORT (pid $gateway_pid)"

set +e
wait "$gateway_pid"
status=$?
set -e
exit "$status"
