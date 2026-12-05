const day23 = (id) => document.getElementById(`day23-${id}`);

async function day23Request(url, options) {
  const response = await fetch(url, options);
  const text = await response.text();
  let data;
  try { data = text ? JSON.parse(text) : {}; }
  catch (_) { throw new Error(`Сервер вернул некорректный ответ (HTTP ${response.status}). Перезапустите приложение после обновления Дня 23.`); }
  if (!text) throw new Error(`Сервер вернул пустой ответ (HTTP ${response.status}). Перезапустите приложение после обновления Дня 23.`);
  if (!response.ok) throw new Error(data.error || `HTTP ${response.status}`);
  return data;
}

function day23Settings() {
  return { candidateK: Number(day23('candidate-k').value), resultK: Number(day23('result-k').value), threshold: Number(day23('threshold').value) };
}

function renderDay23Search(data) {
  day23('original-query').textContent = data.originalQuery;
  day23('used-query').textContent = data.queryUsed;
  day23('candidate-count').textContent = `${data.candidatesBefore} → ${data.candidatesAfter}`;
  const target = day23('matches'); target.replaceChildren();
  (data.matches || []).forEach((match) => {
    const card = document.createElement('article'); card.className = 'day23-match';
    const title = document.createElement('strong'); title.textContent = `${match.source} · ${match.section}`;
    const meta = document.createElement('span');
    const ranks = [match.vectorRank ? `vector #${match.vectorRank}` : '', match.lexicalRank ? `lexical #${match.lexicalRank}` : ''].filter(Boolean).join(' · ');
    meta.textContent = `score: ${(match.score || 0).toFixed(3)}${ranks ? ` · ${ranks}` : ''}`;
    const text = document.createElement('pre'); text.textContent = match.text;
    card.append(title, meta, text); target.append(card);
  });
  day23('search-result').hidden = false;
}

function renderDay23Evaluations(evaluations) {
  const body = day23('evaluation-body'); body.replaceChildren();
  (evaluations || []).forEach((evaluation) => {
    (evaluation.summaries || []).forEach((summary) => {
      const row = document.createElement('tr');
      [evaluation.strategy, summary.label, `${summary.hits}/10`, summary.noisyChunks].forEach((value) => { const cell = document.createElement('td'); cell.textContent = value; row.append(cell); });
      body.append(row);
    });
  });
  day23('evaluation').hidden = false;
}

async function searchDay23() {
  const question = day23('question').value.trim(); if (!question) return;
  day23('search').disabled = true; day23('notice').textContent = 'Выполняю поиск и объединяю результаты выбранной стратегии…';
  try {
    const data = await day23Request('/api/day23/search', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ question, strategy: day23('strategy').value, mode: day23('mode').value, ...day23Settings() }) });
    renderDay23Search(data);
    day23('notice').textContent = 'Выдача построена. Ранги показывают происхождение результата в hybrid-режиме.';
  } catch (error) { day23('notice').textContent = `Поиск не выполнен: ${error.message}`; }
  finally { day23('search').disabled = false; }
}

async function evaluateDay23() {
  day23('evaluate').disabled = true;
  day23('notice').textContent = 'Сравниваю четыре поисковые стратегии на десяти вопросах для обоих индексов. Query rewrite вызывает модель для каждого вопроса…';
  try {
    const data = await day23Request('/api/day23/evaluation/all', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(day23Settings()) });
    renderDay23Evaluations(data.evaluations);
    day23('notice').textContent = 'Сравнение сохранено локально для fixed и structural индексов.';
  } catch (error) { day23('notice').textContent = `Сравнение не выполнено: ${error.message}`; }
  finally { day23('evaluate').disabled = false; }
}

day23('search').addEventListener('click', searchDay23);
day23('evaluate').addEventListener('click', evaluateDay23);
