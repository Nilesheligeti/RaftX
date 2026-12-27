#!/bin/bash
# Stop the 3-node RaftDB cluster started by scripts/start-cluster.sh.
# Usage (from any folder): bash scripts/stop-cluster.sh
# This stops the node processes. Data in data/ and logs in logs/ are kept.
set -u

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT" || exit 1

LOG_DIR="logs"

if [ ! -d "$LOG_DIR" ]; then
  echo "No $LOG_DIR folder found. The cluster is not running."
  exit 0
fi

stopped=0
for i in 1 2 3; do
  port=$((8080 + i))
  pid_file="$LOG_DIR/node-$i.pid"
  if [ -f "$pid_file" ]; then
    pid="$(cat "$pid_file")"
    if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
      kill "$pid" 2>/dev/null
      echo "Stopped node $i (pid $pid)"
      stopped=$((stopped + 1))
    else
      echo "Node $i (pid $pid) is not running."
    fi
    rm -f "$pid_file"
  else
    echo "Node $i has no pid file ($pid_file)."
  fi
done

# Wait until the ports are free (up to 15 s).
for _ in $(seq 1 30); do
  any_up=0
  for i in 1 2 3; do
    if curl -s -o /dev/null -m 1 "http://localhost:$((8080 + i))/status"; then
      any_up=1
    fi
  done
  if [ "$any_up" = "0" ]; then
    break
  fi
  sleep 0.5
done

for i in 1 2 3; do
  port=$((8080 + i))
  if curl -s -o /dev/null -m 1 "http://localhost:$port/status"; then
    echo "Warning: port $port still answers. A node process may still be running."
  fi
done

if [ "$stopped" = "0" ]; then
  echo "No running cluster nodes were found."
else
  echo "Cluster stopped. Data and logs were kept."
fi
