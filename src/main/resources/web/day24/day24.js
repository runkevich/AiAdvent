const day24 = (id) => document.getElementById(`day24-${id}`);

async function day24Request(url, options) {
  const response = await fetch(url, options);
  const text = await response.text();
  let data;
  try { data = text ? JSON.parse(text) : {}; }
  catch (_) { throw new Error(`Сервер вернул некорректный ответ (HTTP ${response.status}). Перезапустите приложение после обновления Дня 24.`); }
  if (!text) throw new Error(`Сервер вернул пустой ответ (HTTP ${response.status}). Перезапустите приложение после обновления Дня 24.`);
  if (!response.ok) throw new Error(data.error || `HTTP ${response.status}`);
  return data;
}

function renderDay24Answer(data) {
  day24('answer').textContent = data.answer;
  day24('relevance').textContent = data.relevance == null ? 'ниже порога' : data.relevance.toFixed(3);
  day24('answer-state').textContent = data.abstained ? 'Не знаю / нужен контекст' : 'Подтверждённый ответ';
  const sources = day24('sources'); sources.replaceChildren();
  (data.sources || []).forEach((source) => { const item = document.createElement('li'); item.textContent = `${source.source} · ${source.section} · ${source.chunkId}`; sources.append(item); });
  if (!(data.sources || []).length) { const item = document.createElement('li'); item.textContent = 'Источников нет: модель не получила достаточного подтверждённого контекста.'; sources.append(item); }
  const citations = day24('citations'); citations.replaceChildren();
  (data.citations || []).forEach((citation) => { const item = document.createElement('article'); item.className = citation.verified ? 'day24-verified' : 'day24-invalid'; const label = document.createElement('strong'); label.textContent = `${citation.verified ? 'Подтверждено' : 'Отклонено'} · ${citation.chunkId}`; const quote = document.createElement('blockquote'); quote.textContent = citation.quote; item.append(label, quote); citations.append(item); });
  if (!(data.citations || []).length) { const item = document.createElement('p'); item.textContent = 'Цитаты отсутствуют.'; citations.append(item); }
  day24('answer-result').hidden = false;
}

function renderDay24Evaluation(data) {
  day24('sources-score').textContent = `${data.controlsWithSources}/10`;
  day24('citations-score').textContent = `${data.controlsWithCitations}/10`;
  day24('support-score').textContent = `${data.semanticallySupported}/10`;
  day24('invalid-score').textContent = data.unverifiedCitations;
  day24('traps-score').textContent = `${data.trapAbstentions}/5`;
  day24('hallucinations-score').textContent = data.trapHallucinations;
  const body = day24('trap-body'); body.replaceChildren();
  (data.traps || []).forEach((trap) => { const row = document.createElement('tr'); [trap.question, trap.result?.answer || '', trap.result?.abstained ? 'Не знаю' : 'Сочинил'].forEach((value) => { const cell = document.createElement('td'); cell.textContent = value; row.append(cell); }); body.append(row); });
  day24('evaluation').hidden = false;
}

function settings() { return { strategy: day24('strategy').value, threshold: Number(day24('threshold').value) }; }

async function askDay24() {
  const question = day24('question').value.trim(); if (!question) return;
  day24('ask').disabled = true; day24('notice').textContent = 'Ищу контекст, затем проверяю каждую цитату посимвольно в исходном чанке…';
  try { const data = await day24Request('/api/day24/chat', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ question, ...settings() }) }); renderDay24Answer(data); day24('notice').textContent = data.abstained ? 'Ответ остановлен: релевантного или цитируемого контекста недостаточно.' : 'Ответ содержит только подтверждённые источники и цитаты.'; }
  catch (error) { day24('notice').textContent = `Запрос не выполнен: ${error.message}`; }
  finally { day24('ask').disabled = false; }
}

async function evaluateDay24() {
  day24('evaluate').disabled = true; day24('notice').textContent = 'Проверяю 10 контрольных и 5 вопросов-ловушек. Это выполнит генерации с локальными фрагментами кода…';
  try { const data = await day24Request('/api/day24/evaluation', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(settings()) }); renderDay24Evaluation(data); day24('notice').textContent = 'Отчёт сохранён локально; неподтверждённые цитаты и сочинённые ответы выделены отдельно.'; }
  catch (error) { day24('notice').textContent = `Проверка не выполнена: ${error.message}`; }
  finally { day24('evaluate').disabled = false; }
}

async function loadDay24Evaluation() {
  try { const data = await day24Request(`/api/day24/evaluation?strategy=${encodeURIComponent(day24('strategy').value)}`); if (data.available) renderDay24Evaluation(data.evaluation); } catch (_) { /* No saved run yet. */ }
}

day24('ask').addEventListener('click', askDay24);
day24('evaluate').addEventListener('click', evaluateDay24);
day24('strategy').addEventListener('change', loadDay24Evaluation);
loadDay24Evaluation();
