#!/usr/bin/env bash
# Stop the supervised cluster started by scripts/start-supervised-cluster.sh.
# Sends TERM to the gateway pid recorded in logs/gateway.pid. The gateway's
# shutdown hook stops only the node processes it launched; persistent data in
# data/node-<id> and logs are kept.
set -u

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT" || exit 1

LOG_DIR="${RAFT_LOG_DIR:-$ROOT/logs}"
GATEWAY_PID_FILE="$LOG_DIR/gateway.pid"
GATEWAY_PORT="${RAFTX_GATEWAY_PORT:-10000}"

if [ ! -f "$GATEWAY_PID_FILE" ]; then
  echo "No gateway pid file ($GATEWAY_PID_FILE). The supervised cluster is not running."
  exit 0
fi

pid="$(cat "$GATEWAY_PID_FILE")"
if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
  kill "$pid" 2>/dev/null
  echo "Asked supervised gateway (pid $pid) to stop. It will stop its managed nodes."
  for _ in $(seq 1 40); do
    if ! kill -0 "$pid" 2>/dev/null; then
      break
    fi
    sleep 0.5
  done
  if kill -0 "$pid" 2>/dev/null; then
    echo "Gateway is still running. Check $LOG_DIR/gateway.log; no unrelated process was touched."
    exit 1
  fi
else
  echo "Gateway pid $pid is not running."
fi
rm -f "$GATEWAY_PID_FILE"

for _ in $(seq 1 20); do
  if ! curl -s -o /dev/null -m 1 "http://localhost:$GATEWAY_PORT/healthz"; then
    break
  fi
  sleep 0.5
done

if curl -s -o /dev/null -m 1 "http://localhost:$GATEWAY_PORT/healthz"; then
  echo "Warning: gateway port $GATEWAY_PORT still answers. Another process may be using it."
else
  echo "Supervised cluster stopped. Data and logs were kept."
fi
