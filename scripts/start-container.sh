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
NODE_JAVA_OPTS="${NODE_JAVA_OPTS:--Xms16m -Xmx72m -XX:MaxMetaspaceSize=64m -XX:ReservedCodeCacheSize=24m -Xss512k -XX:+UseSerialGC -XX:TieredStopAtLevel=1}"
GATEWAY_JAVA_OPTS="${GATEWAY_JAVA_OPTS:--Xms16m -Xmx64m -XX:+UseSerialGC -XX:TieredStopAtLevel=1}"

export PORT="${PORT:-10000}"
export RAFTX_MANAGE_NODES=1
export RAFT_JAR="$JAR"
export RAFT_DATA_DIR="$DATA_ROOT"
export RAFT_LOG_DIR="$LOG_DIR"
export RAFTX_NODE_PORTS="${RAFTX_NODE_PORTS:-8081,8082,8083}"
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
