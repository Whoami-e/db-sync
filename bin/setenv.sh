#!/bin/bash
# ============================================================================
# 公共变量（被 startup/shutdown/restart/status 引用，不要直接执行）
# 需要覆盖时，改这里或启动前 export 同名变量
# ============================================================================

# 应用根目录 = bin/ 的上一级
APP_HOME="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_NAME="gauss-oracle-sync"

# jar 位置：优先根目录，其次 target/（本地开发）
if [ -z "${APP_JAR:-}" ]; then
  for candidate in "${APP_HOME}"/gauss-oracle-sync*.jar "${APP_HOME}"/target/gauss-oracle-sync*.jar; do
    if [ -f "$candidate" ]; then
      APP_JAR="$candidate"
      break
    fi
  done
fi

PID_FILE="${APP_HOME}/run/${APP_NAME}.pid"
LOG_DIR="${APP_HOME}/logs"
CONSOLE_LOG="${LOG_DIR}/console.log"

# 环境：生产用 prod；本地想跑 dev 就 export SPRING_PROFILES_ACTIVE=dev
PROFILE="${SPRING_PROFILES_ACTIVE:-prod}"

# 端口：不设置则用 application.yml 里的 server.port
APP_PORT="${APP_PORT:-}"

# java：优先 JAVA_HOME
if [ -n "${JAVA_HOME:-}" ] && [ -x "${JAVA_HOME}/bin/java" ]; then
  JAVA_BIN="${JAVA_HOME}/bin/java"
else
  JAVA_BIN="$(command -v java || true)"
fi

# JVM 参数：同步是流式分页处理，堆不用太大；重点是时区与 OOM 现场
JAVA_OPTS="${JAVA_OPTS:--server -Xms1g -Xmx1g \
 -XX:+UseG1GC -XX:MaxGCPauseMillis=200 \
 -XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=${LOG_DIR} \
 -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8 \
 -Djava.security.egd=file:/dev/./urandom}"

# Spring 参数：允许用 conf/ 下的文件覆盖 jar 内配置
SPRING_ARGS="--spring.profiles.active=${PROFILE} --spring.config.additional-location=optional:file:${APP_HOME}/conf/"
if [ -n "${APP_PORT}" ]; then
  SPRING_ARGS="${SPRING_ARGS} --server.port=${APP_PORT}"
fi
