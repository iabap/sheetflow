#!/bin/bash
set -eu
cd "$(dirname "$0")"
export PATH="/opt/homebrew/opt/node@24/bin:/opt/homebrew/bin:/usr/local/bin:$PATH"
runtime="$HOME/.confirmation-workbench/runtime"
if [[ -z "${XZF_ISOLATED_MYSQLD:-}" && -d "$runtime/mysql@8.4" ]]; then
  export XZF_ISOLATED_MYSQLD="$(find "$runtime/mysql@8.4" -path '*/bin/mysqld' -print -quit)"
  export DYLD_LIBRARY_PATH="$(find "$runtime" -maxdepth 3 -type d -name lib | paste -sd : -)"
elif [[ -z "${XZF_ISOLATED_MYSQLD:-}" ]]; then
  export XZF_ISOLATED_MYSQLD="$(command -v mysqld || true)"
fi
exec node tools/isolated.mjs
