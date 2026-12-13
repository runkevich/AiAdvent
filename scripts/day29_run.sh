#!/bin/zsh
set -euo pipefail

PROJECT_ROOT="${0:A:h:h}"
cd "$PROJECT_ROOT"

if ! curl -fsS --connect-timeout 2 --max-time 5 "${OLLAMA_BASE_URL:-http://127.0.0.1:11434}/api/tags" >/dev/null 2>&1; then
  echo "Ollama API не отвечает. Запустите Ollama и повторите команду." >&2
  exit 2
fi

exec python3 scripts/day29_benchmark.py "$@"
