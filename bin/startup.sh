#!/bin/bash
# ============================================================================
# 启动。已在运行则直接退出（幂等）。
#   ./bin/startup.sh
#   SPRING_PROFILES_ACTIVE=dev ./bin/startup.sh
# ============================================================================
set -u
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/setenv.sh"

mkdir -p "${LOG_DIR}" "$(dirname "${PID_FILE}")"

# 1) 已经在跑就不重复启动
if [ -f "${PID_FILE}" ]; then
  OLD_PID="$(cat "${PID_FILE}" 2>/dev/null || true)"
  if [ -n "${OLD_PID}" ] && kill -0 "${OLD_PID}" 2>/dev/null; then
    echo "[startup] 已在运行: pid=${OLD_PID}（要重启请用 restart.sh）"
    exit 1
  fi
  echo "[startup] 发现残留 pid 文件（进程已不存在），清理"
  rm -f "${PID_FILE}"
fi

# 2) 检查必要条件
if [ -z "${JAVA_BIN}" ] || [ ! -x "${JAVA_BIN}" ]; then
  echo "[startup] 找不到 java。请设置 JAVA_HOME，或把 java 放进 PATH" >&2
  exit 1
fi
if [ -z "${APP_JAR:-}" ] || [ ! -f "${APP_JAR}" ]; then
  echo "[startup] 找不到 jar 包。请把 gauss-oracle-sync-*.jar 放到 ${APP_HOME}/" >&2
  exit 1
fi

echo "[startup] APP_HOME = ${APP_HOME}"
echo "[startup] jar      = ${APP_JAR}"
echo "[startup] profile  = ${PROFILE}"
echo "[startup] java     = ${JAVA_BIN}"
echo "[startup] console  = ${CONSOLE_LOG}"

# 3) 记录启动前的日志行数，避免把旧日志里的 "Started" 当成本次成功
BEFORE_LINES=0
if [ -f "${CONSOLE_LOG}" ]; then
  BEFORE_LINES="$(wc -l < "${CONSOLE_LOG}" | tr -d ' ')"
fi

# 4) 后台启动
# shellcheck disable=SC2086
nohup "${JAVA_BIN}" ${JAVA_OPTS} -jar "${APP_JAR}" ${SPRING_ARGS} >> "${CONSOLE_LOG}" 2>&1 &
NEW_PID=$!
echo "${NEW_PID}" > "${PID_FILE}"
echo "[startup] 已拉起进程 pid=${NEW_PID}，等待启动完成..."

# 5) 等待 "Started SyncApplication"（最多 60 秒）
STARTED=0
for _ in $(seq 1 60); do
  sleep 1
  if ! kill -0 "${NEW_PID}" 2>/dev/null; then
    echo "[startup] 进程已退出，启动失败。最近 30 行日志：" >&2
    tail -30 "${CONSOLE_LOG}" >&2
    rm -f "${PID_FILE}"
    exit 1
  fi
  if tail -n +$((BEFORE_LINES + 1)) "${CONSOLE_LOG}" 2>/dev/null | grep -q "Started SyncApplication"; then
    STARTED=1
    break
  fi
done

if [ "${STARTED}" -eq 1 ]; then
  echo "[startup] 启动成功 pid=${NEW_PID}"
  echo "[startup] 状态: curl http://127.0.0.1:${APP_PORT:-18080}/ops/status"
  exit 0
fi

echo "[startup] 60 秒内未看到 Started 日志，请检查 ${CONSOLE_LOG}" >&2
tail -20 "${CONSOLE_LOG}" >&2
exit 1
