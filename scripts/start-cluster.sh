#!/bin/bash
# Start the 3-node RaftDB cluster on ports 8081, 8082 and 8083.
# Usage (from any folder): bash scripts/start-cluster.sh
# Logs go to logs/node-<id>.log and pid files go to logs/node-<id>.pid.
# The data folder data/node-<id> is reused, so a restarted cluster keeps its data.
set -u

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT" || exit 1

JAR="backend/target/raftdb-0.1.0.jar"
LOG_DIR="logs"
PEERS="1@localhost:8081,2@localhost:8082,3@localhost:8083"

if ! command -v java >/dev/null 2>&1; then
  echo "java was not found on PATH. Install Java 17 or later."
  exit 1
fi

if [ ! -f "$JAR" ]; then
  echo "Jar not found. Building it with Maven..."
  (cd backend && mvn -B -q package -DskipTests) || { echo "BUILD FAILED"; exit 1; }
fi

mkdir -p "$LOG_DIR"

for i in 1 2 3; do
  port=$((8080 + i))
  pid_file="$LOG_DIR/node-$i.pid"
  if curl -s -o /dev/null -m 1 "http://localhost:$port/status"; then
    echo "Node $i is already running on port $port (not started again)."
    continue
  fi
  java -jar "$JAR" \
    --node.id="$i" \
    --node.port="$port" \
    --node.peers="$PEERS" \
    --node.data-dir="data/node-$i" \
    >> "$LOG_DIR/node-$i.log" 2>&1 &
  echo $! > "$pid_file"
  echo "Started node $i (pid $(cat "$pid_file")), port $port"
done

echo "Waiting for all 3 nodes to answer GET /status..."
up=0
for _ in $(seq 1 60); do
  up=0
  for i in 1 2 3; do
    if curl -s -o /dev/null -m 1 "http://localhost:$((8080 + i))/status"; then
      up=$((up + 1))
    fi
  done
  if [ "$up" = "3" ]; then
    break
  fi
  sleep 1
done

if [ "$up" != "3" ]; then
  echo "Only $up of 3 nodes answered. Check the logs in $LOG_DIR/."
  exit 1
fi

echo "All 3 nodes are up."
sleep 1
for i in 1 2 3; do
  port=$((8080 + i))
  status=$(curl -s -m 2 "http://localhost:$port/status")
  role=$(echo "$status" | grep -o '"role":"[^"]*"' | head -1 | cut -d: -f2 | tr -d '"')
  term=$(echo "$status" | grep -o '"currentTerm":[0-9]*' | head -1 | cut -d: -f2)
  echo "  node $i (port $port): role=${role:-unknown} term=${term:-unknown}"
done
echo "Logs: $LOG_DIR/node-<id>.log. Stop the cluster with: bash scripts/stop-cluster.sh"
