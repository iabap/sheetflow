#!/bin/bash
set -eu
cd "$(dirname "$0")"
export PATH="/opt/homebrew/opt/node@24/bin:/opt/homebrew/bin:/usr/local/bin:$PATH"
if [[ -z "${SHEETFLOW_ISOLATED_MYSQLD:-}" && -n "${XZF_ISOLATED_MYSQLD:-}" ]]; then
  export SHEETFLOW_ISOLATED_MYSQLD="$XZF_ISOLATED_MYSQLD"
fi
runtime="$HOME/.sheetflow/runtime"
if [[ ! -d "$runtime/mysql@8.4" && -d "$HOME/.confirmation-workbench/runtime/mysql@8.4" ]]; then
  runtime="$HOME/.confirmation-workbench/runtime"
fi
if [[ -z "${SHEETFLOW_ISOLATED_MYSQLD:-}" && -d "$runtime/mysql@8.4" ]]; then
  export SHEETFLOW_ISOLATED_MYSQLD="$(find "$runtime/mysql@8.4" -path '*/bin/mysqld' -print -quit)"
  export DYLD_LIBRARY_PATH="$(find "$runtime" -maxdepth 3 -type d -name lib | paste -sd : -)"
elif [[ -z "${SHEETFLOW_ISOLATED_MYSQLD:-}" ]]; then
  export SHEETFLOW_ISOLATED_MYSQLD="$(command -v mysqld || true)"
fi
exec node tools/isolated.mjs
