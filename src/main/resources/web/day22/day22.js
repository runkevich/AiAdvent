const day22 = (id) => document.getElementById(`day22-${id}`);

async function day22Request(url, options) {
  const response = await fetch(url, options);
  const text = await response.text();
  let data;
  try { data = text ? JSON.parse(text) : {}; }
  catch (_) {
    throw new Error(`Сервер вернул некорректный ответ (HTTP ${response.status}). Перезапустите приложение после обновления Дня 22.`);
  }
  if (!text) throw new Error(`Сервер вернул пустой ответ (HTTP ${response.status}). Перезапустите приложение после обновления Дня 22.`);
  if (!response.ok) throw new Error(data.error || `HTTP ${response.status}`);
  return data;
}

function day22Strategy() { return day22('strategy').value; }
function day22Format(value) { return new Intl.NumberFormat('ru-RU').format(value ?? 0); }

function renderDay22Chunks(chunks) {
  const target = day22('chunks'); target.replaceChildren();
  (chunks || []).forEach((chunk) => {
    const card = document.createElement('article'); card.className = 'day22-chunk';
    const title = document.createElement('strong'); title.textContent = `${chunk.source} · ${chunk.section}`;
    const score = document.createElement('span'); score.textContent = `similarity: ${(chunk.score || 0).toFixed(3)} · ${chunk.chunkId}`;
    const text = document.createElement('pre'); text.textContent = chunk.text;
    card.append(title, score, text); target.append(card);
  });
  day22('chunks-panel').hidden = !(chunks || []).length;
}

function renderDay22Answer(data, label) {
  day22('answer-label').textContent = label;
  day22('answer').textContent = data.answer;
  renderDay22Chunks(data.retrieved);
  day22('answer-panel').hidden = false;
}

function renderDay22Evaluation(evaluation) {
  day22('rag-correct').textContent = `${day22Format(evaluation.ragCorrect)}/10`;
  day22('search-misses').textContent = day22Format(evaluation.sourceMisses);
  day22('generation-misses').textContent = day22Format(evaluation.generationMisses);
  const body = day22('evaluation-body'); body.replaceChildren();
  (evaluation.rows || []).forEach((row) => {
    const tr = document.createElement('tr');
    const values = [
      row.question,
      row.expectation,
      row.source,
      row.sourceHit ? 'Да' : 'Нет',
      row.withoutRag?.answer || '',
      row.withRag?.answer || '',
      row.withRagCorrect ? 'Верно' : (row.errorGroup || 'Неверно'),
    ];
    values.forEach((value) => { const td = document.createElement('td'); td.textContent = value; tr.append(td); });
    body.append(tr);
  });
  day22('evaluation').hidden = false;
}

async function askDay22(useRag) {
  const question = day22('question').value.trim(); if (!question) return;
  day22('without').disabled = true; day22('with').disabled = true;
  day22('notice').textContent = useRag ? 'Ищу релевантные чанки и формирую ответ по контексту…' : 'Отправляю вопрос модели без локального контекста…';
  try {
    const data = await day22Request('/api/day22/chat', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ question, strategy: day22Strategy(), useRag }) });
    renderDay22Answer(data, useRag ? 'Ответ с RAG' : 'Ответ без RAG');
    day22('notice').textContent = useRag ? `В контекст попали ${data.retrieved?.length || 0} чанка.` : 'Ответ получен без обращения к индексу.';
  } catch (error) { day22('notice').textContent = `Запрос не выполнен: ${error.message}`; }
  finally { day22('without').disabled = false; day22('with').disabled = false; }
}

async function evaluateDay22() {
  day22('evaluate').disabled = true;
  day22('notice').textContent = 'Прогоняю 10 вопросов в двух режимах. Это выполнит 20 ответов модели и 10 поисковых запросов…';
  try {
    const data = await day22Request('/api/day22/evaluation', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ strategy: day22Strategy() }) });
    renderDay22Evaluation(data);
    day22('notice').textContent = 'Контрольный прогон сохранён локально; ошибки разделены на поиск и генерацию.';
  } catch (error) { day22('notice').textContent = `Контрольный прогон не выполнен: ${error.message}`; }
  finally { day22('evaluate').disabled = false; }
}

async function loadDay22Evaluation() {
  try {
    const data = await day22Request(`/api/day22/evaluation?strategy=${encodeURIComponent(day22Strategy())}`);
    if (data.available) renderDay22Evaluation(data.evaluation);
  } catch (_) { /* The index may not have been created yet. */ }
}

day22('without').addEventListener('click', () => askDay22(false));
day22('with').addEventListener('click', () => askDay22(true));
day22('evaluate').addEventListener('click', evaluateDay22);
day22('strategy').addEventListener('change', loadDay22Evaluation);
loadDay22Evaluation();
