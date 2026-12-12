#!/bin/zsh
set -euo pipefail

PROJECT_ROOT="${0:A:h:h}"
cd "$PROJECT_ROOT"

MODEL="${OLLAMA_MODEL:-qwen2.5:3b}"
if [[ -z "${OLLAMA_BIN:-}" ]]; then
  if (( $+commands[ollama] )); then
    OLLAMA_BIN="$(command -v ollama)"
  elif [[ -x /Applications/Ollama.app/Contents/Resources/ollama ]]; then
    OLLAMA_BIN="/Applications/Ollama.app/Contents/Resources/ollama"
  else
    echo "Не найден Ollama CLI. Установите Ollama и повторите запуск." >&2
    exit 2
  fi
fi
BASE_URL="${OLLAMA_BASE_URL:-http://127.0.0.1:11434}"
LOG_FILE="${TMPDIR:-/tmp}/day26-ollama.log"

api_ready() {
  curl -fsS --connect-timeout 2 --max-time 5 "$BASE_URL/api/tags" >/dev/null 2>&1
}

echo "Модель: $MODEL"
echo "Проверка API Ollama..."
if ! api_ready; then
  echo "API не отвечает. Запускаю локальный Ollama-сервер..."
  "$OLLAMA_BIN" serve >"$LOG_FILE" 2>&1 &!
  ready=false
  for attempt in {1..30}; do
    if api_ready; then
      ready=true
      break
    fi
    printf "."
    sleep 1
  done
  echo
  if [[ "$ready" != true ]]; then
    echo "Не удалось запустить Ollama. Последние строки лога: $LOG_FILE" >&2
    tail -20 "$LOG_FILE" >&2 || true
    exit 1
  fi
fi

echo "API Ollama доступен. Запускаю benchmark..."
OLLAMA_BIN="$OLLAMA_BIN" OLLAMA_BASE_URL="$BASE_URL" python3 scripts/day26_benchmark.py --model "$MODEL" "$@"
