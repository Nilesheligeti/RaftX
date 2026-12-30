#!/usr/bin/env bash
# Start the local 3-node cluster through the managing gateway so the console's
# Stop / Restart / Simulate leader failure controls are available.
#
# Gateway: http://localhost:${RAFTX_GATEWAY_PORT:-10000}
# Nodes:   internal localhost:8081, 8082, 8083 (same ports as start-cluster.sh)
# Data:    data/node-<id> (reused; stopping or restarting never deletes it)
# Logs:    logs/node-<id>.log, logs/gateway.log
#
# Stop with: bash scripts/stop-supervised-cluster.sh
set -u

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT" || exit 1

JAR="backend/target/raftdb-0.1.0.jar"
GATEWAY_CLASSES="gateway/classes"
GATEWAY_PORT="${RAFTX_GATEWAY_PORT:-10000}"
LOG_DIR="${RAFT_LOG_DIR:-$ROOT/logs}"
DATA_DIR="${RAFT_DATA_DIR:-$ROOT/data}"
NODE_PORTS="${RAFTX_NODE_PORTS:-8081,8082,8083}"
PEERS=""
IFS=',' read -r -a PORT_ARRAY <<< "$NODE_PORTS"
for index in "${!PORT_ARRAY[@]}"; do
  if [ -n "$PEERS" ]; then
    PEERS="$PEERS,"
  fi
  PEERS="${PEERS}$((index + 1))@localhost:${PORT_ARRAY[$index]}"
done

if ! command -v java >/dev/null 2>&1; then
  echo "java was not found on PATH. Install Java 17 or later."
  exit 1
fi
if ! command -v javac >/dev/null 2>&1; then
  echo "javac was not found on PATH. Install a Java 17 JDK."
  exit 1
fi
if [ ! -f "$JAR" ]; then
  echo "Jar not found. Building it with Maven..."
  (cd backend && mvn -B -q package -DskipTests) || { echo "BUILD FAILED"; exit 1; }
fi

mkdir -p "$LOG_DIR" "$DATA_DIR"

# Rebuild the small JDK-only gateway classes when any source is newer.
if [ ! -f "$GATEWAY_CLASSES/com/raftx/gateway/PublicGateway.class" ] \
  || find gateway/src/main/java -name '*.java' -newer "$GATEWAY_CLASSES/com/raftx/gateway/PublicGateway.class" | grep -q .; then
  mkdir -p "$GATEWAY_CLASSES"
  javac -d "$GATEWAY_CLASSES" gateway/src/main/java/com/raftx/gateway/*.java || exit 1
fi

if curl -s -o /dev/null -m 1 "http://localhost:$GATEWAY_PORT/healthz"; then
  echo "Gateway already answers on port $GATEWAY_PORT. Use stop-supervised-cluster.sh first."
  exit 1
fi

GATEWAY_PID_FILE="$LOG_DIR/gateway.pid"
if [ -f "$GATEWAY_PID_FILE" ]; then
  old_pid="$(cat "$GATEWAY_PID_FILE")"
  if [ -n "$old_pid" ] && kill -0 "$old_pid" 2>/dev/null; then
    echo "Gateway process from $GATEWAY_PID_FILE is still running (pid $old_pid)."
    exit 1
  fi
  rm -f "$GATEWAY_PID_FILE"
fi

RAFTX_MANAGE_NODES=1 \
  RAFT_JAR="$ROOT/$JAR" \
  RAFT_DATA_DIR="$DATA_DIR" \
  RAFT_LOG_DIR="$LOG_DIR" \
  RAFTX_NODE_PORTS="$NODE_PORTS" \
  RAFTX_NODE_PEERS="$PEERS" \
  PORT="$GATEWAY_PORT" \
  java -cp "$GATEWAY_CLASSES" com.raftx.gateway.PublicGateway \
  >> "$LOG_DIR/gateway.log" 2>&1 &
gateway_pid=$!
echo "$gateway_pid" > "$GATEWAY_PID_FILE"
echo "Started supervised gateway (pid $gateway_pid) on port $GATEWAY_PORT"

echo "Waiting for the gateway and all 3 nodes..."
ready=0
for _ in $(seq 1 60); do
  up=0
  for id in 1 2 3; do
    if curl -s -o /dev/null -m 1 "http://localhost:$GATEWAY_PORT/nodes/$id/status"; then
      up=$((up + 1))
    fi
  done
  if curl -s -o /dev/null -m 1 "http://localhost:$GATEWAY_PORT/healthz" && [ "$up" = "3" ]; then
    ready=1
    break
  fi
  sleep 1
done

if [ "$ready" != "1" ]; then
  echo "The managed nodes did not all become ready. Check $LOG_DIR/gateway.log and node logs."
  exit 1
fi

echo "All 3 nodes are up and managed by the gateway."
echo "Gateway: http://localhost:$GATEWAY_PORT (control API: /control/status)"
echo "Node URLs for the console: http://localhost:$GATEWAY_PORT/nodes/1,http://localhost:$GATEWAY_PORT/nodes/2,http://localhost:$GATEWAY_PORT/nodes/3"
echo "Or use direct nodes http://localhost:8081..8083; the dev console talks to control at http://localhost:$GATEWAY_PORT by default."
echo "Logs: $LOG_DIR/node-<id>.log, $LOG_DIR/gateway.log"
echo "Stop with: bash scripts/stop-supervised-cluster.sh"
