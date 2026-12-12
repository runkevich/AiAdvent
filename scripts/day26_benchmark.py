#!/usr/bin/env python3
"""Reproducible Day 26 benchmark for a local Ollama model.

The script talks only to the local Ollama HTTP API. It writes one CSV row per
probe and a JSON report with the machine/model metadata.
"""

from __future__ import annotations

import argparse
import csv
import json
import os
import platform
import re
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path


DEFAULT_PROMPTS = [
    ("short", "Объясни в одном предложении, что такое RAG."),
    ("medium", "Сравни vector search и полнотекстовый поиск. Дай три практических отличия и короткий пример."),
    ("long", "Ты проверяешь локальный RAG-пайплайн. Составь подробный план диагностики: retrieval, размер контекста, цитаты, отказ 'не знаю', повторный запрос и метрики. Ответ дай структурированными пунктами на русском языке."),
]


def now_ns() -> int:
    return time.perf_counter_ns()


def post_json(url: str, payload: dict, timeout: int = 300) -> dict:
    body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(url, data=body, headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return json.loads(response.read().decode("utf-8"))


def get_json(url: str, timeout: int = 10) -> dict:
    with urllib.request.urlopen(url, timeout=timeout) as response:
        return json.loads(response.read().decode("utf-8"))


def ollama_list() -> str:
    binary = os.environ.get("OLLAMA_BIN", "ollama")
    try:
        return subprocess.check_output([binary, "list"], text=True, stderr=subprocess.STDOUT, timeout=15)
    except (OSError, subprocess.SubprocessError) as exc:
        return f"ollama list failed: {exc}"


def ollama_stop(model: str) -> None:
    binary = os.environ.get("OLLAMA_BIN", "ollama")
    try:
        subprocess.run([binary, "stop", model], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=20, check=False)
    except (OSError, subprocess.SubprocessError):
        pass


def model_size(model: str, listing: str) -> str | None:
    for line in listing.splitlines():
        if not line.startswith(model + " "):
            continue
        parts = re.split(r"\s+", line.strip())
        if len(parts) >= 3:
            return parts[2]
    return None


def rss_sampler(stop: threading.Event, values: list[int]) -> None:
    while not stop.is_set():
        try:
            output = subprocess.check_output(["ps", "-axo", "rss=,command="], text=True, stderr=subprocess.DEVNULL)
            total = 0
            for line in output.splitlines():
                if "ollama" in line.lower():
                    match = re.match(r"\s*(\d+)\s+", line)
                    if match:
                        total += int(match.group(1)) * 1024
            values.append(total)
        except (OSError, subprocess.SubprocessError):
            pass
        stop.wait(0.10)


def run_probe(base_url: str, model: str, label: str, prompt: str, context: int, num_predict: int) -> dict:
    stop = threading.Event()
    rss_values: list[int] = []
    sampler = threading.Thread(target=rss_sampler, args=(stop, rss_values), daemon=True)
    sampler.start()
    started = now_ns()
    error = None
    result: dict = {}
    try:
        result = post_json(
            f"{base_url.rstrip('/')}/api/generate",
            {
                "model": model,
                "prompt": prompt,
                "stream": False,
                "keep_alive": "5m",
                "options": {"num_ctx": context, "num_predict": num_predict, "temperature": 0},
            },
        )
    except (urllib.error.URLError, TimeoutError, json.JSONDecodeError, OSError) as exc:
        error = str(exc)
    finished = now_ns()
    stop.set()
    sampler.join(timeout=1)

    eval_count = result.get("eval_count")
    eval_duration = result.get("eval_duration")
    prompt_eval_count = result.get("prompt_eval_count")
    prompt_eval_duration = result.get("prompt_eval_duration")
    return {
        "label": label,
        "model": model,
        "context": context,
        "prompt_chars": len(prompt),
        "wall_seconds": (finished - started) / 1e9,
        "load_seconds": (result.get("load_duration") or 0) / 1e9,
        "prompt_eval_tokens": prompt_eval_count,
        "prompt_eval_seconds": (prompt_eval_duration or 0) / 1e9,
        "output_tokens": eval_count,
        "generation_seconds": (eval_duration or 0) / 1e9,
        "tokens_per_second": (eval_count / (eval_duration / 1e9)) if eval_count and eval_duration else None,
        "peak_ollama_rss_mb": (max(rss_values) / 1024 / 1024) if rss_values else None,
        "ok": error is None and bool(result.get("done")),
        "error": error,
        "response_preview": (result.get("response") or "")[:500],
    }


def context_prompt(target_tokens: int) -> str:
    seed = "Факт для проверки контекста: локальная модель отвечает только на основании переданного текста. "
    repetitions = max(1, int(target_tokens * 4 / len(seed)))
    return seed * repetitions + "\n\nВопрос: в одном предложении объясни, что проверяет этот эксперимент."


def machine_info() -> dict:
    info = {"platform": platform.platform(), "python": platform.python_version()}
    try:
        info["memory_bytes"] = int(subprocess.check_output(["sysctl", "-n", "hw.memsize"], text=True).strip())
    except (OSError, subprocess.SubprocessError, ValueError):
        info["memory_bytes"] = None
    try:
        info["disk_free_bytes"] = int(subprocess.check_output(["df", "-k", "."], text=True).splitlines()[-1].split()[3]) * 1024
    except (OSError, subprocess.SubprocessError, ValueError, IndexError):
        info["disk_free_bytes"] = None
    return info


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", default=os.environ.get("OLLAMA_MODEL", "qwen2.5:3b"))
    parser.add_argument("--base-url", default=os.environ.get("OLLAMA_BASE_URL", "http://127.0.0.1:11434"))
    parser.add_argument("--out", default="results/day26")
    parser.add_argument("--contexts", default="2048,4096,8192,16384,32768")
    parser.add_argument("--num-predict", type=int, default=128)
    parser.add_argument("--cold-start", action="store_true", help="выгрузить модель и записать отдельный первый запрос")
    args = parser.parse_args()

    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    try:
        get_json(f"{args.base_url.rstrip('/')}/api/tags", timeout=10)
    except Exception as exc:
        print(f"Ollama is not reachable at {args.base_url}: {exc}", file=sys.stderr)
        return 2

    listing = ollama_list()
    if model_size(args.model, listing) is None:
        print(
            f"Модель {args.model} не найдена в Ollama. Сначала выполните: {os.environ.get('OLLAMA_BIN', 'ollama')} pull {args.model}",
            file=sys.stderr,
        )
        return 3

    def announce(label: str, context: int) -> None:
        print(f"Замер {label} (контекст {context})...", flush=True)

    rows: list[dict] = []
    if args.cold_start:
        ollama_stop(args.model)
        announce("cold-start", 4096)
        rows.append(run_probe(args.base_url, args.model, "cold-start", "Ответь одним словом: готово.", 4096, 8))
    for label, prompt in DEFAULT_PROMPTS:
        announce(label, 4096)
        rows.append(run_probe(args.base_url, args.model, label, prompt, 4096, args.num_predict))
    for context in [int(value) for value in args.contexts.split(",") if value.strip()]:
        announce(f"context-{context}", context)
        rows.append(run_probe(args.base_url, args.model, f"context-{context}", context_prompt(context), context, 64))

    report = {
        "created_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "machine": machine_info(),
        "ollama_model": args.model,
        "model_size_from_ollama_list": model_size(args.model, listing),
        "ollama_list": listing,
        "base_url": args.base_url,
        "rows": rows,
    }
    (out / f"benchmark-{args.model.replace(':', '-')}.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    with (out / f"benchmark-{args.model.replace(':', '-')}.csv").open("w", newline="", encoding="utf-8") as handle:
        fields = list(rows[0].keys()) if rows else []
        writer = csv.DictWriter(handle, fieldnames=fields)
        writer.writeheader()
        writer.writerows(rows)
    print(f"Готово. Отчёты: {out / ('benchmark-' + args.model.replace(':', '-') + '.json')} и CSV", flush=True)
    for row in rows:
        print(json.dumps(row, ensure_ascii=False))
    return 0 if all(row["ok"] for row in rows) else 1


if __name__ == "__main__":
    raise SystemExit(main())
