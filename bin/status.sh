#!/bin/bash
# ============================================================================
# 状态：进程是否在、/ops/health 是否 200、最近一次各任务执行结果。
# 退出码：0 运行中且健康；1 未运行；2 运行中但不健康
# ============================================================================
set -u
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/setenv.sh"

PID=""
if [ -f "${PID_FILE}" ]; then
  PID="$(cat "${PID_FILE}" 2>/dev/null || true)"
fi

if [ -z "${PID}" ] || ! kill -0 "${PID}" 2>/dev/null; then
  echo "[status] 未运行"
  exit 1
fi

echo "[status] 运行中 pid=${PID}，启动于 $(ps -o lstart= -p "${PID}" 2>/dev/null || echo '?')"

if ! command -v curl >/dev/null 2>&1; then
  echo "[status] 未安装 curl，跳过接口检查"
  exit 0
fi

BASE_URL="http://127.0.0.1:${APP_PORT:-18080}"
CODE="$(curl -s -o /tmp/${APP_NAME}-health.json -w '%{http_code}' --max-time 5 "${BASE_URL}/ops/health" || echo 000)"
echo "[status] /ops/health -> HTTP ${CODE}"
cat "/tmp/${APP_NAME}-health.json" 2>/dev/null | sed 's/^/         /'
echo

echo "[status] /ops/status:"
curl -s --max-time 5 "${BASE_URL}/ops/status" | sed 's/^/         /'
echo

if [ "${CODE}" = "200" ]; then
  exit 0
fi
exit 2
