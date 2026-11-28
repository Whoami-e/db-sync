#!/bin/bash
# ============================================================================
# 停止：先 SIGTERM 优雅停止，最多等 60 秒，超时再 SIGKILL。
# 注意：正在执行的同步任务不会等它跑完——当前批次的事务会回滚，
#       重启后用 /ops/run?date= 补数即可（MERGE 幂等）。
# ============================================================================
set -u
source "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/setenv.sh"

if [ ! -f "${PID_FILE}" ]; then
  echo "[shutdown] 未找到 pid 文件，应用可能未运行"
  exit 0
fi

PID="$(cat "${PID_FILE}" 2>/dev/null || true)"
if [ -z "${PID}" ] || ! kill -0 "${PID}" 2>/dev/null; then
  echo "[shutdown] 进程不存在，清理 pid 文件"
  rm -f "${PID_FILE}"
  exit 0
fi

echo "[shutdown] 发送 SIGTERM 给 pid=${PID}"
kill -TERM "${PID}" 2>/dev/null || true

for _ in $(seq 1 60); do
  sleep 1
  if ! kill -0 "${PID}" 2>/dev/null; then
    rm -f "${PID_FILE}"
    echo "[shutdown] 已停止"
    exit 0
  fi
done

echo "[shutdown] 60 秒未退出，执行 SIGKILL"
kill -KILL "${PID}" 2>/dev/null || true
sleep 1
rm -f "${PID_FILE}"
echo "[shutdown] 已强制停止"
