#!/usr/bin/env bash
# APK 保留策略(2026-12-29 用户定):
#   **全部保留,不再自动删除**。1.8 仍视为"很完美"的存档版,任何情况下都不动。
#
# 用法(在仓库根目录):./tools/keep-apks.sh
set -euo pipefail
cd "$(dirname "$0")/.."

echo "APK 保留策略:全部保留(不自动删除)"
echo
echo "当前 APK:"
ls -1t Serendipity-*.apk
