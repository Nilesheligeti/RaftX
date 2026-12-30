#!/bin/sh
# Start the public gateway and three managed RaftDB node processes in one
# container. Node HTTP ports stay internal on 8081, 8082 and 8083. Only the
# gateway port (Render sets $PORT) is published to the internet.
#
# The gateway starts and supervises the three node processes itself using the
# JVM's ProcessBuilder (see NodeSupervisor). That lets the console stop,
# restart and simulate a leader failure safely without shell commands or
# touching unrelated processes. Node data under $RAFT_DATA_DIR is never
# deleted by the gateway.
set -eu

APP_DIR="${RAFT_APP_DIR:-/app}"
JAR="${RAFT_JAR:-$APP_DIR/raftdb-0.1.0.jar}"
GATEWAY_CLASSES="${RAFT_GATEWAY_CLASSES:-$APP_DIR/gateway-classes}"
DATA_ROOT="${RAFT_DATA_DIR:-$APP_DIR/data}"
LOG_DIR="${RAFT_LOG_DIR:-$APP_DIR/logs}"
NODE_JAVA_OPTS="${NODE_JAVA_OPTS:--Xms16m -Xmx64m -XX:MaxMetaspaceSize=56m -XX:ReservedCodeCacheSize=20m -Xss512k -XX:+UseSerialGC -XX:TieredStopAtLevel=1}"
GATEWAY_JAVA_OPTS="${GATEWAY_JAVA_OPTS:--Xms16m -Xmx48m -XX:MaxMetaspaceSize=32m -XX:ReservedCodeCacheSize=16m -Xss512k -XX:+UseSerialGC -XX:TieredStopAtLevel=1}"

# Relaxed Raft timings reduce spurious elections on throttled free-tier CPUs
# (for example Render's 0.1 vCPU). Override any value via environment variables.
export NODE_RAFT_HEARTBEAT_MS="${NODE_RAFT_HEARTBEAT_MS:-250}"
export NODE_RAFT_ELECTION_TIMEOUT_MIN_MS="${NODE_RAFT_ELECTION_TIMEOUT_MIN_MS:-1000}"
export NODE_RAFT_ELECTION_TIMEOUT_MAX_MS="${NODE_RAFT_ELECTION_TIMEOUT_MAX_MS:-1800}"
export NODE_RAFT_RPC_TIMEOUT_MS="${NODE_RAFT_RPC_TIMEOUT_MS:-1000}"
export NODE_RAFT_WRITE_TIMEOUT_MS="${NODE_RAFT_WRITE_TIMEOUT_MS:-5000}"

export PORT="${PORT:-10000}"
export RAFTX_MANAGE_NODES=1
export RAFT_JAR="$JAR"
export RAFT_DATA_DIR="$DATA_ROOT"
export RAFT_LOG_DIR="$LOG_DIR"
export RAFTX_NODE_PORTS="${RAFTX_NODE_PORTS:-8081,8082,8083}"
export RAFTX_NODE_START_TIMEOUT_MS="${RAFTX_NODE_START_TIMEOUT_MS:-60000}"
export NODE_JAVA_OPTS

if [ ! -f "$JAR" ]; then
  echo "Missing jar: $JAR" >&2
  exit 1
fi
if [ ! -d "$GATEWAY_CLASSES" ]; then
  echo "Missing gateway classes: $GATEWAY_CLASSES" >&2
  exit 1
fi

mkdir -p "$DATA_ROOT" "$LOG_DIR"

# exec lets the gateway JVM receive TERM/INT directly; its shutdown hook stops
# only the node processes it launched and keeps all persistent data on disk.
# shellcheck disable=SC2086
exec java $GATEWAY_JAVA_OPTS -cp "$GATEWAY_CLASSES" com.raftx.gateway.PublicGateway
