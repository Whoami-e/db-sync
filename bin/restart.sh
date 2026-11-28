#!/bin/bash
# 重启：stop -> 短暂等待 -> start
set -u
BIN_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
"${BIN_DIR}/shutdown.sh"
sleep 2
"${BIN_DIR}/startup.sh"
