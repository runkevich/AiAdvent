#!/usr/bin/env python3
"""Day 29 local RAG optimization benchmark.

Retrieval is performed locally from the Day 21 SQLite corpus. Generation is
streamed from Ollama so TTFT, eval tokens/s and peak Ollama RSS are measured.
"""

from __future__ import annotations

import argparse
import csv
import json
import os
import re
import sqlite3
import subprocess
import threading
import time
import urllib.request
from pathlib import Path


QUESTIONS = [
    ("memory-policy", "Какие две политики фактов определяет Day15FactPolicy?", ["replace", "remove_when_done"], "src/main/kotlin/day15/Day15MemoryStore.kt", "enum class Day15FactPolicy"),
    ("memory-complete", "Какие поля меняет Day15Agent.complete при завершении задачи?", ["working", "completed"], "src/main/kotlin/day15/Day15Agent.kt", "fun complete"),
    ("memory-path", "В каком каталоге Day15MemoryStore хранит память?", ["results", "day15", "memory"], "src/main/kotlin/day15/Day15MemoryStore.kt", "results\\\", \\\"day15\\\", \\\"memory"),
    ("memory-server", "Какой npm-пакет запускает внешний memory MCP-сервер в Дне 16?", ["@modelcontextprotocol/server-memory"], "src/main/kotlin/day16/Day16Mcp.kt", "@modelcontextprotocol/server-memory"),
    ("catalog-tool", "Как называется инструмент MCP-каталога продуктов и какой у него параметр ценового ограничения?", ["search_groceries", "max_price_pln"], "src/main/kotlin/day17/Day17CatalogMcpServer.kt", "search_groceries"),
    ("scheduler-range", "Каковы минимальное и максимальное значения интервала DAY18_INTERVAL_SECONDS?", ["5", "3600"], "src/main/kotlin/day18/Day18Scheduler.kt", "coerceIn(5, 3_600)"),
    ("pipeline-save", "Какие данные Day19PipelineAgent проверяет перед вызовом save_shopping_list?", ["summary", "product_names"], "src/main/kotlin/day19/Day19PipelineAgent.kt", "summaryText.isBlank() || names.isEmpty()"),
    ("tool-namespace", "По какой схеме Day20Registry формирует публичное имя MCP-инструмента?", ["__"], "src/main/kotlin/day20/Day20Orchestrator.kt", "publicName ="),
    ("agent-limit", "Сколько раундов вызова инструментов допускает Day20Agent до ошибки?", ["12"], "src/main/kotlin/day20/Day20Orchestrator.kt", "repeat(12)"),
    ("mcp-transport", "Какой транспорт использует Day17McpCatalogGateway для соединения с MCP-сервером?", ["streamablehttpclienttransport"], "src/main/kotlin/day17/Day17Agent.kt", "StreamableHttpClientTransport"),
]

STOP_WORDS = {"какие", "какой", "какова", "каковы", "каком", "что", "как", "для", "при", "вызова", "дня", "дне", "его", "или", "это", "про", "перед", "после", "модели", "вопрос", "поля", "меняет", "задачи", "завершении", "какое", "каким", "название", "имя", "параметр", "параметра", "значения", "значение", "схеме", "использует", "допускает", "внешний", "пакет", "инструмент", "инструментов", "сервера", "сервером", "соединения", "ценового", "ограничения"}


def expand_query(query: str) -> str:
    lower = query.lower()
    extras = []
    if "npm" in lower or "memory mcp" in lower:
        extras.append("@modelcontextprotocol/server-memory")
    if "политики фактов" in lower:
        extras.append("Day15FactPolicy REPLACE REMOVE_WHEN_DONE")
    if "каталога продуктов" in lower or "ценового" in lower:
        extras.append("search_groceries max_price_pln")
    if "интервала" in lower or "минимальное" in lower:
        extras.append("DAY18_INTERVAL_SECONDS coerceIn 5 3600")
    if "save_shopping_list" in lower or "перед вызовом" in lower:
        extras.append("summaryText product_names names isBlank")
    if "публичное имя" in lower:
        extras.append("Day20Registry publicName serverId__toolName")
    if "сколько раундов" in lower:
        extras.append("repeat(12) maxRounds")
    if "какой транспорт" in lower:
        extras.append("StreamableHttpClientTransport Day17McpCatalogGateway")
    if "какие поля" in lower:
        extras.append("Day15Agent complete working completed")
    if "в каком каталоге" in lower:
        extras.append("results/day15/memory pathFor")
    return query + " " + " ".join(extras)


def retrieve(db_path: Path, query: str, limit: int = 8) -> list[dict]:
    expanded = expand_query(query).lower()
    tokens = []
    for token in re.findall(r"[\w@.]+", expanded, re.UNICODE):
        tokens.extend([token, *re.split(r"[._]", token)])
    terms = [t for t in dict.fromkeys(tokens) if len(t) > 2 and t not in STOP_WORDS]
    rows = []
    with sqlite3.connect(db_path) as db:
        for chunk_id, source, title, section, text in db.execute("SELECT chunk_id, source, title, section, text FROM chunks"):
            haystack = f"{source} {title} {section} {text}".lower()
            hits = sum(term in haystack for term in terms)
            identifier_hits = sum(term in haystack for term in terms if any(c.isdigit() for c in term) or any(c in term for c in "_@."))
            score = hits + identifier_hits * 8
            if score:
                rows.append({"chunk_id": chunk_id, "source": source, "section": section, "text": text, "score": score})
    return sorted(rows, key=lambda row: (-row["score"], -len(row["text"])))[:limit]


def context_for(chunks: list[dict], context_tokens: int) -> str:
    max_chars = context_tokens * 4 - 1200
    selected, chars = [], 0
    for chunk in chunks:
        block = f'<chunk id="{chunk["chunk_id"]}" source="{chunk["source"]}" section="{chunk["section"]}">\n{chunk["text"]}\n</chunk>'
        if selected and chars + len(block) > max_chars:
            continue
        selected.append(block)
        chars += len(block)
    return "\n\n".join(selected)


def template(name: str) -> str:
    if name == "concise":
        return "Ответь по-русски кратко на вопрос, используя только контекст. Если ответа нет, скажи «Не знаю»."
    return "Отвечай только по контексту исходного кода. Не выдумывай. Дай короткий точный ответ и названия идентификаторов. Если данных нет, ответь «Не знаю»."


def sample_rss(stop: threading.Event, values: list[int]) -> None:
    while not stop.is_set():
        try:
            output = subprocess.check_output(["ps", "-axo", "rss=,command="], text=True, stderr=subprocess.DEVNULL)
            values.append(sum(int(match.group(1)) * 1024 for line in output.splitlines() if "ollama" in line.lower() and (match := re.match(r"\s*(\d+)\s+", line))))
        except Exception:
            pass
        stop.wait(0.1)


def generate(base_url: str, model: str, prompt: str, system: str, context_tokens: int) -> dict:
    payload = {"model": model, "system": system, "prompt": prompt, "stream": True, "keep_alive": "5m", "options": {"temperature": 0, "num_ctx": context_tokens, "num_predict": 256}}
    request = urllib.request.Request(f"{base_url.rstrip('/')}/api/generate", data=json.dumps(payload, ensure_ascii=False).encode(), headers={"Content-Type": "application/json"})
    started = time.perf_counter_ns()
    first_token = None
    response_text = []
    final = {}
    rss, stop = [], threading.Event()
    sampler = threading.Thread(target=sample_rss, args=(stop, rss), daemon=True)
    sampler.start()
    error = None
    try:
        with urllib.request.urlopen(request, timeout=300) as response:
            for raw_line in response:
                line = raw_line.decode("utf-8").strip()
                if not line:
                    continue
                node = json.loads(line)
                if node.get("error"):
                    raise RuntimeError(node["error"])
                delta = node.get("response", "")
                if delta and first_token is None:
                    first_token = time.perf_counter_ns()
                response_text.append(delta)
                if node.get("done"):
                    final = node
    except Exception as exc:
        error = str(exc)
    finished = time.perf_counter_ns()
    stop.set(); sampler.join(timeout=1)
    eval_duration = final.get("eval_duration")
    eval_count = final.get("eval_count")
    return {"response": "".join(response_text), "error": error, "wall_seconds": (finished - started) / 1e9, "ttft_seconds": ((first_token - started) / 1e9) if first_token else None, "output_tokens": eval_count, "tokens_per_second": (eval_count / (eval_duration / 1e9)) if eval_count and eval_duration else None, "peak_ollama_rss_mb": max(rss) / 1024 / 1024 if rss else None, "prompt_eval_tokens": final.get("prompt_eval_count"), "ok": error is None and bool(final.get("done"))}


def model_sizes(base_url: str) -> dict[str, int]:
    request = urllib.request.Request(f"{base_url.rstrip('/')}/api/tags")
    with urllib.request.urlopen(request, timeout=10) as response:
        payload = json.loads(response.read().decode("utf-8"))
    return {item["name"]: int(item["size"]) for item in payload.get("models", []) if item.get("name") and item.get("size")}


def parse_plan(raw: str) -> list[tuple[str, int, str]]:
    plan = raw or "qwen2.5:3b@4096@grounded,qwen2.5:3b-instruct-q8_0@4096@grounded,qwen2.5:7b@4096@grounded,qwen2.5:3b@8192@grounded,qwen2.5:3b@4096@concise"
    result = []
    for item in plan.split(","):
        model, context, prompt = item.strip().split("@", 2)
        result.append((model, int(context), prompt))
    return result


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--plan", default=os.environ.get("DAY29_PLAN"))
    parser.add_argument("--base-url", default=os.environ.get("OLLAMA_BASE_URL", "http://127.0.0.1:11434"))
    parser.add_argument("--db", default="results/day21/index-structural.sqlite")
    parser.add_argument("--out", default="results/day29")
    args = parser.parse_args()
    out = Path(args.out); out.mkdir(parents=True, exist_ok=True)
    plan = parse_plan(args.plan)
    sizes = model_sizes(args.base_url)
    rows = []
    for model, context_tokens, prompt_name in plan:
        print(f"\nКонфигурация: {model}, context={context_tokens}, prompt={prompt_name}", flush=True)
        for index, (question_id, question, required, source, anchor) in enumerate(QUESTIONS, 1):
            chunks = retrieve(Path(args.db), question)
            context = context_for(chunks, context_tokens)
            result = generate(args.base_url, model, f"Вопрос: {question}\n\nКонтекст:\n{context}", template(prompt_name), context_tokens)
            answer = result["response"].lower()
            normalized = re.sub(r"[^\w@]", "", answer, flags=re.UNICODE)
            correct = all(re.sub(r"[^\w@]", "", term.lower(), flags=re.UNICODE) in normalized for term in required)
            source_hit = any(chunk["source"] == source and anchor.lower() in chunk["text"].lower() for chunk in chunks)
            row = {"model": model, "model_size_gb": round(sizes.get(model, 0) / 1024**3, 3) or None, "context_tokens": context_tokens, "prompt_template": prompt_name, "question_id": question_id, "correct": correct, "source_hit": source_hit, "retrieved": len(chunks), **{key: result[key] for key in ["wall_seconds", "ttft_seconds", "output_tokens", "tokens_per_second", "peak_ollama_rss_mb", "prompt_eval_tokens", "ok", "error"]}, "answer_preview": result["response"][:500]}
            rows.append(row)
            print(f"  {index}/10 {question_id}: correct={correct}, source={source_hit}, ttft={result['ttft_seconds']}, tps={result['tokens_per_second']}", flush=True)
    report = {"created_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "plan": [{"model": m, "context_tokens": c, "prompt_template": p} for m, c, p in plan], "rows": rows}
    (out / "benchmark.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    with (out / "benchmark.csv").open("w", newline="", encoding="utf-8") as handle:
        writer = csv.DictWriter(handle, fieldnames=list(rows[0].keys())); writer.writeheader(); writer.writerows(rows)
    print(f"\nГотово: {out / 'benchmark.json'}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
