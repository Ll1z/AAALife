#!/usr/bin/env bash
# 兼容别名：restore.sh 等价于 import-migration.sh（所有参数原样透传）。
# 用法：sudo ./deploy/restore.sh --archive /path/aaalife-migration-<UTC>.tar.gz
set -Eeuo pipefail
SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
exec bash "$SCRIPT_DIR/import-migration.sh" "$@"
